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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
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

    /**
     * Ожидающие подтверждения лежат на диске, а не в памяти: протокол срабатывает в фоне, процесс
     * после этого часто выгружается, и нажатие «Подтвердить» через пару минут поднимало новый
     * процесс с пустой памятью — вместо звонка приходило «срок истёк» (аудит 13.12).
     */
    private val store by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    fun askConfirmation(ruleName: String, call: ToolCall, prompt: String) {
        val now = System.currentTimeMillis()
        synchronized(this) {
            val editor = store.edit()
            store.all.forEach { (key, value) ->
                val createdAt = (value as? String)?.let { decode(key, it)?.createdAt } ?: 0L
                if (now - createdAt > CONFIRM_TTL_MS) editor.remove(key)
            }
            editor.putString(call.callId, encode(Pending(call, ruleName, now))).commit()
        }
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
        val found = synchronized(this) {
            val raw = store.getString(callId, null) ?: return null
            // Синхронно: повторное нажатие из другого процесса не должно забрать вызов второй раз.
            // Не удалось записать — не выполняем: лучше переспросить, чем выполнить дважды.
            if (!store.edit().remove(callId).commit()) return null
            decode(callId, raw)
        } ?: return null
        return found.takeIf { System.currentTimeMillis() - it.createdAt <= CONFIRM_TTL_MS }
    }

    private fun encode(p: Pending): String = buildJsonObject {
        put(KEY_TOOL, p.call.toolId)
        put(KEY_ARGS, p.call.arguments)
        put(KEY_RULE, p.ruleName)
        put(KEY_CREATED, p.createdAt)
    }.toString()

    private fun decode(callId: String, raw: String): Pending? = runCatching {
        val o = Json.parseToJsonElement(raw).jsonObject
        Pending(
            call = ToolCall(
                toolId = o.getValue(KEY_TOOL).jsonPrimitive.content,
                arguments = o[KEY_ARGS]?.jsonObject ?: JsonObject(emptyMap()),
                callId = callId
            ),
            ruleName = o[KEY_RULE]?.jsonPrimitive?.content.orEmpty(),
            createdAt = o.getValue(KEY_CREATED).jsonPrimitive.long
        )
    }.getOrNull()

    /** Уведомления OMNIX разрешены: без них протокол не сможет спросить «Подтвердить». */
    fun canNotify(): Boolean =
        context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true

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
        const val PREFS = "omnix_protocol_confirmations"
        const val KEY_TOOL = "tool"
        const val KEY_ARGS = "args"
        const val KEY_RULE = "rule"
        const val KEY_CREATED = "created"
        const val CONFIRM_TTL_MS = 10L * 60 * 1000
        const val NOTIFICATION_BASE = 0x4A0000
        const val NOTIFICATION_MASK = 0xFFFE
        const val OPEN_REQUEST = 7431
    }
}
