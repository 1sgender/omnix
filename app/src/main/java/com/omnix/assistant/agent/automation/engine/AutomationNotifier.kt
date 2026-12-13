package com.omnix.assistant.agent.automation.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.omnix.assistant.R
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.core.notification.OmnixNotificationStyle.omnix
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Уведомления протоколов (владелец 13.12): раньше протокол, которому нужно
 * подтверждение (звонок, сообщение) или который упал, молчал. Теперь звонок из
 * протокола ждёт кнопки «Подтвердить» в уведомлении, а сбой — виден с причиной.
 *
 * Ожидающие вызовы живут здесь, а не в общей очереди ToolExecutor: её разбирают
 * чат и голос, и там вдруг всплыло бы «Автоматизация пытается позвонить».
 */
@Singleton
class AutomationNotifier @Inject constructor(
    @ApplicationContext private val context: Context
) {

    data class Pending(val call: ToolCall, val ruleName: String, val createdAt: Long)

    private val pending = ConcurrentHashMap<String, Pending>()

    fun askConfirmation(ruleName: String, call: ToolCall, prompt: String) {
        val now = System.currentTimeMillis()
        pending.entries.removeIf { now - it.value.createdAt > CONFIRM_TTL_MS }
        pending[call.callId] = Pending(call, ruleName, now)
        val id = notificationId(call.callId)
        val builder = base(
            title = context.getString(R.string.omnix_protocol_notif_confirm_title, ruleName),
            text = prompt
        )
            .addAction(0, context.getString(R.string.omnix_protocol_notif_confirm), action(AutomationConfirmReceiver.ACTION_CONFIRM, call.callId, id))
            .addAction(0, context.getString(R.string.omnix_cancel), action(AutomationConfirmReceiver.ACTION_CANCEL, call.callId, id + 1))
            .setTimeoutAfter(CONFIRM_TTL_MS)
        notify(id, builder)
    }

    /** Ожидающий вызов по callId; забирается один раз (повторное нажатие — null). */
    fun take(callId: String): Pending? {
        val found = pending.remove(callId) ?: return null
        return found.takeIf { System.currentTimeMillis() - it.createdAt <= CONFIRM_TTL_MS }
    }

    fun reportFailure(ruleName: String, reason: String) {
        notify(
            notificationId("fail:$ruleName"),
            base(
                title = if (ruleName.isBlank()) {
                    context.getString(R.string.omnix_protocol_notif_failed_generic)
                } else {
                    context.getString(R.string.omnix_protocol_notif_failed_title, ruleName)
                },
                text = reason.ifBlank { context.getString(R.string.omnix_protocol_notif_failed_unknown) }
            )
        )
    }

    fun cancel(callId: String) {
        context.getSystemService(NotificationManager::class.java)?.cancel(notificationId(callId))
    }

    private fun base(title: String, text: String): NotificationCompat.Builder {
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .omnix()
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
        if (open != null) {
            builder.setContentIntent(
                PendingIntent.getActivity(context, OPEN_REQUEST, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            )
        }
        return builder
    }

    private fun action(action: String, callId: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, AutomationConfirmReceiver::class.java)
                .setAction(action)
                .putExtra(AutomationConfirmReceiver.EXTRA_CALL_ID, callId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun notify(id: Int, builder: NotificationCompat.Builder) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.omnix_protocol_notif_channel), NotificationManager.IMPORTANCE_HIGH)
        )
        if (!manager.areNotificationsEnabled()) return
        manager.notify(id, builder.build())
    }

    private fun notificationId(key: String): Int = NOTIFICATION_BASE + (key.hashCode() and NOTIFICATION_MASK)

    private companion object {
        const val CHANNEL_ID = "omnix_protocols"
        const val CONFIRM_TTL_MS = 10L * 60 * 1000
        const val NOTIFICATION_BASE = 0x4A0000
        const val NOTIFICATION_MASK = 0xFFFE
        const val OPEN_REQUEST = 7431
    }
}
