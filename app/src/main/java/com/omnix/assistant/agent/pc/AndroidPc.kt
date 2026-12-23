package com.omnix.assistant.agent.pc

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.omnix.assistant.R
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.core.notification.OmnixNotificationStyle.omnix
import com.omnix.assistant.data.files.ChatImageStore
import com.omnix.assistant.domain.chat.ChatConversationStore
import com.omnix.assistant.domain.files.ChatImageCodec
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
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
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Итоги работы на компьютере: сообщения в чате и уведомление о Claude Code. */
@Singleton
class AndroidPcView @Inject constructor(
    @ApplicationContext private val context: Context,
    private val messages: Lazy<MessageRepository>,
    private val images: ChatImageStore
) : PcClaudeView {

    private val manager: NotificationManager? get() = context.getSystemService(NotificationManager::class.java)

    override fun onRunning(job: PcJob) {
        val stop = PendingIntent.getBroadcast(
            context, ID, Intent(context, PcReceiver::class.java).setAction(PcReceiver.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = builder(job)
            .setContentText(stepLabel(context, job.step))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(0, context.getString(R.string.omnix_chat_stop), stop)
            .build()
        manager?.notify(ID, notification)
    }

    override suspend fun onFinished(job: PcJob, conversationId: Long) {
        manager?.cancel(ID)
        val header = context.getString(
            when (job.state) {
                PcJob.State.DONE, PcJob.State.RUNNING -> R.string.omnix_pc_claude_done
                PcJob.State.FAILED -> R.string.omnix_pc_claude_failed
                PcJob.State.STOPPED -> R.string.omnix_pc_claude_stopped
            },
            job.project
        )
        val text = if (job.needsLogin) context.getString(R.string.omnix_pc_claude_login) else job.text
        insert(if (text.isBlank()) header else "**$header**\n\n$text", conversationId)
        if (job.state == PcJob.State.STOPPED) return
        val done = builder(job).setContentTitle(header).setContentText(text.take(PREVIEW)).setAutoCancel(true).build()
        manager?.notify(DONE_ID, done)
    }

    override fun onLost() {
        manager?.cancel(ID)
    }

    /** Снимок экрана — отдельным сообщением: в озвучку и в историю для ИИ картинка не идёт. */
    suspend fun showScreenshot(jpegBase64: String, conversationId: Long): Boolean {
        val id = withContext(Dispatchers.IO) {
            try {
                images.save(PcCrypto.decode(jpegBase64))
            } catch (_: IOException) {
                null
            }
        } ?: return false
        insert(ChatImageCodec.encode(id, ""), conversationId)
        return true
    }

    private suspend fun insert(text: String, conversationId: Long) {
        messages.get().insertMessage(
            Message(role = MessageRole.ASSISTANT, text = text, timestamp = System.currentTimeMillis(), conversationId = conversationId)
        )
    }

    private fun builder(job: PcJob): NotificationCompat.Builder {
        manager?.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.omnix_pc_title), NotificationManager.IMPORTANCE_DEFAULT)
        )
        val open = PendingIntent.getActivity(
            context, ID,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, CHANNEL).omnix()
            .setContentTitle(context.getString(R.string.omnix_pc_claude_running, job.project))
            .setContentIntent(open)
    }

    companion object {
        private const val CHANNEL = "omnix_pc"
        private const val ID = 7_420
        private const val DONE_ID = 7_421
        private const val PREVIEW = 160

        /** «Правит app.js» — на языке приложения; имена файлов и команд как есть. */
        fun stepLabel(context: Context, step: String): String {
            val label = when (step.substringBefore(':')) {
                "edit" -> R.string.omnix_pc_step_edit
                "read" -> R.string.omnix_pc_step_read
                "run" -> R.string.omnix_pc_step_run
                "search" -> R.string.omnix_pc_step_search
                else -> return context.getString(R.string.omnix_pc_step_think)
            }
            return context.getString(label, step.substringAfter(':', "")).trimEnd(' ', ':')
        }
    }
}

/** Кнопка «Стоп» в уведомлении о работе Claude Code. */
@AndroidEntryPoint
class PcReceiver : BroadcastReceiver() {

    @Inject lateinit var claude: PcClaude
    @Inject lateinit var view: AndroidPcView

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_STOP) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                // Компьютер не ответил — уведомление всё равно убираем: следить больше не за чем.
                if (claude.stop() !is PcReply.Ok) view.onLost()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_STOP = "com.omnix.assistant.action.PC_CLAUDE_STOP"
    }
}

/**
 * Выключение и перезагрузка компьютера. Единственное действие с ПК, доступное как инструмент:
 * оно всегда идёт через подтверждение, потому что закрывает несохранённую работу.
 */
@Singleton
class PcPowerTool @Inject constructor(private val link: PcLink) : OmniTool {
    override val toolId: String = TOOL_ID
    override val description: String = "Выключает или перезагружает подключённый компьютер"
    override val category: ToolCategory = ToolCategory.DEVICE
    override val riskLevel: ToolRisk = ToolRisk.CONFIRMATION_REQUIRED
    override val isOffline: Boolean = true
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(ARG_ACTION) {
                put("type", "string")
                put("enum", buildJsonArray { ACTIONS.forEach { add(JsonPrimitive(it)) } })
            }
        }
        putJsonArray("required") { add(JsonPrimitive(ARG_ACTION)) }
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val action = arguments.text(ARG_ACTION)?.takeIf { it in ACTIONS }
            ?: return ToolExecutionResult.failure("Не понял, что сделать с компьютером", "BAD_ACTION")
        return ToolExecutionResult.success(PcAssistant.power(link, action))
    }

    companion object {
        const val TOOL_ID = "device.pc_power"
        const val ARG_ACTION = "action"
        private val ACTIONS = listOf(PcCommand.SHUTDOWN, PcCommand.RESTART)

        fun prompt(arguments: JsonObject): String =
            if (arguments.text(ARG_ACTION) == PcCommand.RESTART) "Перезагрузить компьютер? Подтвердите." else "Выключить компьютер? Подтвердите."
    }
}

@Module
@InstallIn(SingletonComponent::class)
object PcModule {
    @Provides
    @Singleton
    fun provideStore(store: SecurePcStore): PcStore = store

    @Provides
    @Singleton
    fun provideLink(store: PcStore, network: AndroidPcNetwork): PcLink = PcLink(store, network)

    @Provides
    @Singleton
    fun provideClaude(link: PcLink, store: PcStore, view: AndroidPcView): PcClaude = PcClaude(link, store, view)

    @Provides
    @Singleton
    fun provideCommands(link: PcLink, claude: PcClaude, conversations: ChatConversationStore, view: AndroidPcView): PcCommands =
        PcAssistant(link, claude, { conversations.currentId.value }, view::showScreenshot)
}
