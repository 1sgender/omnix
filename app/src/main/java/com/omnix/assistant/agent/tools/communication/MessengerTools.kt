package com.omnix.assistant.agent.tools.communication

import android.content.Context
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.messages.IncomingMessageStore
import com.omnix.assistant.agent.messages.MessageSpeech
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.messages.MessengerReplyPlanner
import com.omnix.assistant.agent.messages.MessengerVoiceCommand
import com.omnix.assistant.agent.messages.OmnixNotificationListener
import com.omnix.assistant.agent.messages.ReplyTarget
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/** Доступ к уведомлениям: проверка и экран настройки (за интерфейсом — для JVM-тестов). */
interface NotificationAccess {
    fun isGranted(): Boolean
    fun openSettings(): Boolean
}

@Singleton
class AndroidNotificationAccess @Inject constructor(
    @ApplicationContext private val context: Context
) : NotificationAccess {
    override fun isGranted(): Boolean = OmnixNotificationListener.isEnabled(context)
    override fun openSettings(): Boolean = OmnixNotificationListener.openSettings(context)
}

internal object MessengerToolText {
    const val ACCESS_NEEDED =
        "Чтобы я читал сообщения из Telegram, WhatsApp, imo и почты, включите OMNIX доступ к уведомлениям. " +
            "Я открыл этот экран: найдите OMNIX и включите переключатель."
    const val ACCESS_NEEDED_NO_SCREEN =
        "Чтобы я читал сообщения, включите OMNIX доступ к уведомлениям: Настройки → Уведомления → Доступ к уведомлениям."
    const val NO_TARGET =
        "Не знаю, кому ответить: нет новых сообщений, на которые можно ответить. Скажите, например, «прочитай сообщения»."
    const val CHAT_CLOSED =
        "Ответить через уведомление уже нельзя — чат открыли на телефоне. Откройте мессенджер."

    fun accessNeeded(access: NotificationAccess): ToolExecutionResult = ToolExecutionResult.userActionRequired(
        summary = if (access.openSettings()) ACCESS_NEEDED else ACCESS_NEEDED_NO_SCREEN,
        reason = "NOTIFICATION_ACCESS_REQUIRED"
    )

    fun string(arguments: JsonObject, key: String): String? =
        (arguments[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    fun app(arguments: JsonObject): MessengerApp? = string(arguments, MessengerVoiceCommand.ARG_APP)?.let { raw ->
        MessengerApp.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) || it.label.equals(raw, ignoreCase = true) }
            ?: MessengerApp.fromSpoken(raw)
    }
}

/**
 * Читает вслух новые сообщения мессенджеров (из уведомлений). Без облака: текст
 * сообщений не покидает телефон, если инструмент вызван голосовой командой.
 */
@Singleton
class MessengerReadTool @Inject constructor(
    private val store: IncomingMessageStore,
    private val access: NotificationAccess
) : OmniTool {

    override val toolId: String = MessengerVoiceCommand.READ_TOOL_ID
    override val description: String =
        "Читает новые сообщения и письма: Telegram, WhatsApp, imo, Instagram, Viber, SMS и почта Gmail (по уведомлениям)"
    override val category: ToolCategory = ToolCategory.COMMUNICATION
    override val riskLevel: ToolRisk = ToolRisk.SAFE
    override val isOffline: Boolean = true

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(MessengerVoiceCommand.ARG_APP) {
                put("type", "string")
                put("description", "Мессенджер: telegram, whatsapp, imo, instagram, viber, sms, gmail. Пусто — все")
            }
            putJsonObject(MessengerVoiceCommand.ARG_SENDER) {
                put("type", "string")
                put("description", "Имя отправителя или группы, если спросили про конкретного человека")
            }
            putJsonObject(MessengerVoiceCommand.ARG_ALL) {
                put("type", "boolean")
                put("description", "true — повторить и уже прочитанные сообщения")
            }
        }
        put("required", buildJsonArray { })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        if (!access.isGranted()) return MessengerToolText.accessNeeded(access)
        val app = MessengerToolText.app(arguments)
        val sender = MessengerToolText.string(arguments, MessengerVoiceCommand.ARG_SENDER)
        val includeHeard = (arguments[MessengerVoiceCommand.ARG_ALL] as? JsonPrimitive)?.booleanOrNull == true

        var list = store.unheard(app, sender)
        if (list.isEmpty() && (includeHeard || sender != null)) list = store.recent(app, sender, limit = HISTORY_LIMIT)
        if (list.isEmpty()) {
            return ToolExecutionResult.success(
                summary = MessageSpeech.noNew(app, sender),
                data = buildJsonObject { put("count", 0) }
            )
        }
        store.markHeard(list.map { it.id })
        store.rememberTarget(list.last())
        return ToolExecutionResult.success(
            summary = MessageSpeech.describe(list),
            data = buildJsonObject { put("count", list.size) }
        )
    }

    private companion object {
        const val HISTORY_LIMIT = 3
    }
}

/**
 * Отвечает в чат мессенджера через кнопку «Ответить» уведомления — как из шторки.
 * Отправка необратима: подтверждение спрашивает [com.omnix.assistant.agent.policy.ActionPolicyEngine]
 * (категория MESSAGE, как у SMS).
 */
@Singleton
class MessengerReplyTool @Inject constructor(
    private val store: IncomingMessageStore,
    private val access: NotificationAccess
) : OmniTool {

    override val toolId: String = MessengerVoiceCommand.REPLY_TOOL_ID
    override val description: String =
        "Отвечает на сообщение в Telegram, WhatsApp, imo и других мессенджерах через уведомление"
    override val category: ToolCategory = ToolCategory.COMMUNICATION
    override val riskLevel: ToolRisk = ToolRisk.CONFIRMATION_REQUIRED
    // Как у SMS: ответ уходит адресату, которого назвал пользователь, и только после
    // подтверждения; приватный режим (облако) его не блокирует.
    override val isOffline: Boolean = true

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(MessengerVoiceCommand.ARG_MESSAGE) {
                put("type", "string")
                put("description", "Текст ответа")
            }
            putJsonObject(MessengerVoiceCommand.ARG_RECIPIENT) {
                put("type", "string")
                put("description", "Кому ответить (имя отправителя или группы). Пусто — в последний прочитанный чат")
            }
            putJsonObject(MessengerVoiceCommand.ARG_APP) {
                put("type", "string")
                put("description", "Мессенджер, если назван: telegram, whatsapp, imo, instagram, viber, sms, gmail")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive(MessengerVoiceCommand.ARG_MESSAGE)) })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        if (!access.isGranted()) return MessengerToolText.accessNeeded(access)
        val message = MessageArgs.message(arguments)
        if (message.isEmpty()) return ToolExecutionResult.failure("Не понял, что ответить", "MISSING_MESSAGE")
        if (message.length > MAX_CHARS) {
            return ToolExecutionResult.failure("Ответ слишком длинный: максимум $MAX_CHARS символов", "MESSAGE_TOO_LONG")
        }

        val target = resolveTarget(arguments)
            ?: return ToolExecutionResult.failure(MessengerToolText.NO_TARGET, "NO_REPLY_TARGET")
        val channel = store.channelFor(target)
            ?: return ToolExecutionResult.failure(MessengerToolText.CHAT_CLOSED, "REPLY_CHANNEL_GONE")
        if (!channel.send(message)) {
            return ToolExecutionResult.failure(
                "${target.app.label} не принял ответ. Откройте чат «${target.label}» и ответьте вручную",
                "REPLY_REJECTED"
            )
        }
        store.markChatHeard(target.notificationKey)
        return ToolExecutionResult.success(
            summary = "Ответил в чат «${target.label}», ${target.app.label}",
            data = buildJsonObject {
                put("app", target.app.label)
                put("chat", target.label)
            }
        )
    }

    /**
     * Голосовая команда уже выбрала чат ([MessengerVoiceCommand.ARG_TARGET_KEY]) и
     * показала его в подтверждении; вызов облачной модели — ищем по имени.
     */
    private fun resolveTarget(arguments: JsonObject): ReplyTarget? {
        val app = MessengerToolText.app(arguments)
        val key = MessengerToolText.string(arguments, MessengerVoiceCommand.ARG_TARGET_KEY)
        val recipient = MessageArgs.recipient(arguments).ifEmpty { null }
        if (key != null) {
            val label = recipient ?: return null
            val resolvedApp = app ?: return null
            return ReplyTarget(key, resolvedApp, label)
        }
        return when (val plan = MessengerReplyPlanner(store).plan("", app, recipient)) {
            is MessengerReplyPlanner.Plan.AskText -> plan.target
            is MessengerReplyPlanner.Plan.Send -> plan.target
            MessengerReplyPlanner.Plan.NoTarget -> null
        }
    }

    private companion object {
        const val MAX_CHARS = 2_000
    }
}
