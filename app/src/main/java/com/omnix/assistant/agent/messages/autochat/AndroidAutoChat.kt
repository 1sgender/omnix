package com.omnix.assistant.agent.messages.autochat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.omnix.assistant.R
import com.omnix.assistant.agent.messages.IncomingMessage
import com.omnix.assistant.agent.messages.IncomingMessageStore
import com.omnix.assistant.core.notification.OmnixNotificationStyle.omnix
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import com.omnix.assistant.domain.repository.AIRepository
import com.omnix.assistant.domain.repository.MessageRepository
import com.omnix.assistant.presentation.MainActivity
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Ответы придумывает облачная модель: без инструментов, памяти и данных пользователя. */
@Singleton
class CloudAutoChatBrain @Inject constructor(private val ai: Lazy<AIRepository>) : AutoChatBrain {
    override suspend fun reply(session: AutoChatSession, history: List<Message>, text: String): String? {
        val result = ai.get().generateResponse(
            prompt = text,
            systemPrompt = AutoChatRules.prompt(session),
            source = SOURCE,
            privacyLevel = PRIVACY,
            requiresWeb = false,
            history = history
        )
        return (result as? Resource.Success)?.data
    }

    private companion object {
        const val SOURCE = "CHAT"
        const val PRIVACY = "NORMAL"
    }
}

@Singleton
class AndroidAutoChatView @Inject constructor(
    @ApplicationContext private val context: Context,
    private val messages: Lazy<MessageRepository>
) : AutoChatView {

    private val manager: NotificationManager? get() = context.getSystemService(NotificationManager::class.java)

    override suspend fun onStarted(session: AutoChatSession) = showOngoing(session)

    override suspend fun onExchange(session: AutoChatSession, theirs: String, ours: String) {
        val text = if (theirs.isBlank()) {
            context.getString(R.string.omnix_auto_chat_log_first, session.label, ours)
        } else {
            context.getString(R.string.omnix_auto_chat_log, session.label, theirs, ours)
        }
        write(session, text)
        showOngoing(session)
    }

    override suspend fun onProblem(session: AutoChatSession, theirs: String) =
        write(session, context.getString(R.string.omnix_auto_chat_log_failed, session.label, theirs))

    override suspend fun onEnded(session: AutoChatSession, end: AutoChatEnd) {
        hideAll()
        // «Стоп» пользователю подтверждает сам инструмент; здесь — только остановка без него.
        if (end != AutoChatEnd.USER) write(session, context.getString(R.string.omnix_auto_chat_ended, session.label, session.replies))
    }

    override fun onAskWho(session: AutoChatSession, message: IncomingMessage) {
        val yes = broadcast(AutoChatReceiver.ACTION_THIS_IS_HIM, WHO_ID, message.notificationKey)
        val notification = builder()
            .setContentTitle(context.getString(R.string.omnix_auto_chat_who, message.sender, session.contact))
            .setContentText(message.text)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(0, context.getString(R.string.omnix_auto_chat_who_yes), yes)
            .build()
        manager?.notify(WHO_ID, notification)
    }

    fun hideWho() {
        manager?.cancel(WHO_ID)
    }

    fun hideAll() {
        manager?.cancel(ONGOING_ID)
        manager?.cancel(WHO_ID)
    }

    private fun showOngoing(session: AutoChatSession) {
        val notification = builder()
            .setContentTitle(context.getString(R.string.omnix_auto_chat_title, session.label, session.app.label))
            .setContentText(context.getString(R.string.omnix_auto_chat_body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(0, context.getString(R.string.omnix_chat_stop), broadcast(AutoChatReceiver.ACTION_STOP, ONGOING_ID, null))
            .build()
        manager?.notify(ONGOING_ID, notification)
    }

    private fun builder(): NotificationCompat.Builder {
        manager?.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.omnix_auto_chat_channel), NotificationManager.IMPORTANCE_DEFAULT)
        )
        val open = PendingIntent.getActivity(
            context, ONGOING_ID,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, CHANNEL_ID).omnix().setContentIntent(open)
    }

    private fun broadcast(action: String, requestCode: Int, key: String?): PendingIntent = PendingIntent.getBroadcast(
        context, requestCode,
        Intent(context, AutoChatReceiver::class.java).setAction(action).putExtra(AutoChatReceiver.EXTRA_KEY, key),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private suspend fun write(session: AutoChatSession, text: String) {
        messages.get().insertMessage(
            Message(role = MessageRole.ASSISTANT, text = text, timestamp = System.currentTimeMillis(), conversationId = session.conversationId)
        )
    }

    private companion object {
        const val CHANNEL_ID = "omnix_auto_chat"
        const val ONGOING_ID = 7_410
        const val WHO_ID = 7_411
    }
}

/** Кнопки уведомления: «Стоп» и «Да, это он». */
@AndroidEntryPoint
class AutoChatReceiver : BroadcastReceiver() {

    @Inject lateinit var runner: AutoChatRunner
    @Inject lateinit var view: AndroidAutoChatView

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_STOP -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.Default).launch {
                    try {
                        // Процесс мог перезапуститься: переписки уже нет, а уведомление осталось.
                        if (runner.stop() == null) view.hideAll()
                    } finally {
                        pending.finish()
                    }
                }
            }
            ACTION_THIS_IS_HIM -> {
                intent.getStringExtra(EXTRA_KEY)?.let(runner::confirmWho)
                view.hideWho()
            }
        }
    }

    companion object {
        const val ACTION_STOP = "com.omnix.assistant.action.AUTO_CHAT_STOP"
        const val ACTION_THIS_IS_HIM = "com.omnix.assistant.action.AUTO_CHAT_WHO"
        const val EXTRA_KEY = "chat_key"
    }
}

@Module
@InstallIn(SingletonComponent::class)
object AutoChatModule {
    @Provides
    @Singleton
    fun provideRunner(
        store: IncomingMessageStore,
        state: AutoChatState,
        brain: CloudAutoChatBrain,
        view: AndroidAutoChatView
    ): AutoChatRunner = AutoChatRunner(store, state, brain, view)
}
