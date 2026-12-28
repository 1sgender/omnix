package com.omnix.assistant.agent.messages

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Читает уведомления мессенджеров ([MessengerApp]) — только их, остальные приложения
 * пропускаются сразу. Текст хранится в памяти ([IncomingMessageStore]) и никуда не
 * отправляется; ответ уходит через кнопку «Ответить» самого уведомления.
 *
 * Доступ включает пользователь: Настройки → Уведомления → Доступ к уведомлениям.
 */
@AndroidEntryPoint
class OmnixNotificationListener : NotificationListenerService() {

    @Inject lateinit var store: IncomingMessageStore
    @Inject lateinit var announcer: IncomingMessageAnnouncer

    override fun onListenerConnected() {
        super.onListenerConnected()
        AndroidNotificationShade.attach(this)
        store.listening = true
        // Уже висящие уведомления: можно спросить «что пишут», но озвучки не будет.
        runCatching { activeNotifications }.getOrNull()?.forEach { handle(it, announce = false) }
    }

    override fun onListenerDisconnected() {
        store.listening = false
        AndroidNotificationShade.attach(null)
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        handle(sbn, announce = true)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (MessengerApp.fromPackage(sbn.packageName) != null) store.onRemoved(sbn.key)
    }

    private fun handle(sbn: StatusBarNotification, announce: Boolean) {
        val app = MessengerApp.fromPackage(sbn.packageName) ?: return
        try {
            val notification = sbn.notification ?: return
            if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            if (sbn.isOngoing || notification.category == Notification.CATEGORY_CALL ||
                notification.category == Notification.CATEGORY_PROGRESS
            ) return

            val parsed = NotificationParsing.parse(app, notification) ?: return
            val channel = NotificationParsing.replyAction(notification)?.let { AndroidReplyChannel(applicationContext, it) }
            val added = store.onPosted(sbn.key, app, parsed.conversation, parsed.messages, channel)
            if (announce && added.isNotEmpty() && isAudible(sbn)) announcer.onNewMessages(added)
        } catch (e: Exception) {
            // Чужое уведомление не должно ронять сервис.
            Log.w(TAG, "notification skipped: ${e.javaClass.simpleName}")
        }
    }

    /** Беззвучный чат, «Не беспокоить» — вслух не читаем. */
    private fun isAudible(sbn: StatusBarNotification): Boolean {
        if (currentInterruptionFilter > NotificationListenerService.INTERRUPTION_FILTER_ALL) return false
        val ranking = Ranking()
        if (!currentRanking.getRanking(sbn.key, ranking)) return true
        return ranking.importance >= NotificationManager.IMPORTANCE_DEFAULT
    }

    companion object {
        private const val TAG = "OmnixNotifListener"

        fun isEnabled(context: Context): Boolean =
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

        /** Экран, где включают доступ к уведомлениям (на Android 11+ — сразу OMNIX). */
        fun settingsIntent(context: Context): Intent {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    ComponentName(context, OmnixNotificationListener::class.java).flattenToString()
                )
            } else {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            }
            return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        fun openSettings(context: Context): Boolean {
            val primary = settingsIntent(context)
            return runCatching { context.startActivity(primary) }.isSuccess ||
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess
        }
    }
}

/** Разбор уведомления мессенджера в сообщения. */
internal object NotificationParsing {

    data class Parsed(val conversation: String?, val messages: List<ParsedMessage>)

    fun parse(app: MessengerApp, notification: Notification): Parsed? {
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        if (style != null && style.messages.isNotEmpty()) {
            val selfKey = style.user.key
            val selfName = style.user.name?.toString()
            val items = style.messages.mapNotNull { m ->
                val person = m.person ?: return@mapNotNull null // null — сообщение самого пользователя
                if (selfKey != null && person.key == selfKey) return@mapNotNull null
                val name = person.name?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                if (selfName != null && name == selfName && person.key == null) return@mapNotNull null
                val text = m.text?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                ParsedMessage(name, text, m.timestamp)
            }
            val group = if (style.isGroupConversation) style.conversationTitle?.toString() else null
            return Parsed(group, items).takeIf { items.isNotEmpty() }
        }

        val extras: Bundle = notification.extras ?: return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty()) return null
        val body = when {
            app == MessengerApp.GMAIL && big.isNotEmpty() -> big
            text.isNotEmpty() -> text
            else -> big
        }
        if (body.isEmpty() || MessageNoise.isServiceText(title, body, app)) return null
        return Parsed(null, listOf(ParsedMessage(title, body, 0L)))
    }

    /** Кнопка «Ответить» со свободным вводом (RemoteInput). */
    fun replyAction(notification: Notification): NotificationCompat.Action? {
        var fallback: NotificationCompat.Action? = null
        for (i in 0 until NotificationCompat.getActionCount(notification)) {
            val action = NotificationCompat.getAction(notification, i) ?: continue
            if (!hasFreeFormInput(action)) continue
            if (action.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_REPLY) return action
            if (fallback == null) fallback = action
        }
        if (fallback != null) return fallback
        return NotificationCompat.WearableExtender(notification).actions.firstOrNull { hasFreeFormInput(it) }
    }

    private fun hasFreeFormInput(action: NotificationCompat.Action): Boolean =
        action.actionIntent != null && action.remoteInputs?.any { it.allowFreeFormInput } == true
}

/** Ответ через PendingIntent кнопки «Ответить» — так же, как ответ из шторки. */
internal class AndroidReplyChannel(
    private val context: Context,
    private val action: NotificationCompat.Action
) : ReplyChannel {
    override fun send(text: String): Boolean {
        val inputs = action.remoteInputs ?: return false
        val pending = action.actionIntent ?: return false
        return try {
            val intent = Intent()
            val results = Bundle()
            inputs.forEach { results.putCharSequence(it.resultKey, text) }
            RemoteInput.addResultsToIntent(inputs, intent, results)
            RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
            pending.send(context, 0, intent)
            true
        } catch (e: PendingIntent.CanceledException) {
            false
        } catch (e: RuntimeException) {
            Log.w("OmnixReply", "reply failed: ${e.javaClass.simpleName}")
            false
        }
    }
}
