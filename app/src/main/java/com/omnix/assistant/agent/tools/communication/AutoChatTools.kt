package com.omnix.assistant.agent.tools.communication

import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.messages.IncomingMessageStore
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.messages.MessengerVoiceCommand
import com.omnix.assistant.agent.messages.ReplyTarget
import com.omnix.assistant.agent.messages.autochat.AutoChatCommand
import com.omnix.assistant.agent.messages.autochat.AutoChatRequest
import com.omnix.assistant.agent.messages.autochat.AutoChatRules
import com.omnix.assistant.agent.messages.autochat.AutoChatRunner
import com.omnix.assistant.agent.messages.autochat.AutoChatState
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolExecutionStatus
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.core.locale.AppLanguage
import com.omnix.assistant.domain.chat.ChatConversationStore
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/** «Пообщайся с … в Telegram, пока не скажу стоп»: OMNIX сам отвечает человеку на его сообщения. */
@Singleton
class AutoChatTool @Inject constructor(
    private val runner: AutoChatRunner,
    private val state: AutoChatState,
    private val store: IncomingMessageStore,
    private val access: NotificationAccess,
    private val telegram: TelegramTool,
    private val whatsApp: WhatsAppTool,
    private val conversations: ChatConversationStore
) : OmniTool {

    override val toolId: String = AutoChatCommand.START_TOOL_ID
    override val description: String =
        "Ведёт переписку вместо пользователя, пока тот не скажет «стоп»: «пообщайся с …», «напиши … и, если ответит, " +
            "веди диалог сам» (message — первое сообщение). Просто одно сообщение отправляют другие инструменты"
    override val category: ToolCategory = ToolCategory.COMMUNICATION
    override val riskLevel: ToolRisk = ToolRisk.CONFIRMATION_REQUIRED
    override val isOffline: Boolean = false
    override val mayDiscloseUserContentExternally: Boolean = true

    // Открыть чат Telegram с приветствием и дождаться кнопки «Отправить» — до 5 секунд.
    override val executionTimeoutMs: Long = 14_000L

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(MessengerVoiceCommand.ARG_RECIPIENT) {
                put("type", "string")
                put("description", "С кем переписываться: имя, как в мессенджере, или @username")
            }
            putJsonObject(MessengerVoiceCommand.ARG_APP) {
                put("type", "string")
                put("description", "Мессенджер: telegram, whatsapp, imo, instagram, viber")
            }
            putJsonObject(MessengerVoiceCommand.ARG_MESSAGE) {
                put("type", "string")
                put("description", "Первое сообщение, если пользователь сказал, что написать")
            }
            putJsonObject(AutoChatCommand.ARG_TOPIC) {
                put("type", "string")
                put("description", "Тема разговора, если пользователь её назвал")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive(MessengerVoiceCommand.ARG_RECIPIENT)) })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        if (!access.isGranted()) return MessengerToolText.accessNeeded(access)
        val address = MessageArgs.recipient(arguments)
        if (address.isEmpty()) return ToolExecutionResult.failure("Не понял, с кем переписываться", "MISSING_RECIPIENT")
        // Номер нашёл телефон — в мессенджере человек подписан именем.
        val contact = MessengerToolText.string(arguments, MessageArgs.PHONE_NAME) ?: address
        val named = MessengerToolText.app(arguments)?.takeIf { it in AutoChatCommand.APPS }
        val request = AutoChatRequest(
            contact, named, MessengerToolText.string(arguments, AutoChatCommand.ARG_TOPIC),
            firstText = MessageArgs.message(arguments).ifEmpty { null }
        )

        val target = store.findTarget(contact.removePrefix("@"), named)?.takeIf { it.app in AutoChatCommand.APPS }
        if (target != null) continueChat(request, target)?.let { return it }
        if (named == null) {
            state.askWhere(request)
            return ToolExecutionResult.failure(whereQuestion(contact), "MISSING_APP")
        }
        MessengerToolText.notInstalled(named, access)?.let { return it }
        if (named == MessengerApp.TELEGRAM || named == MessengerApp.WHATSAPP) return writeFirst(request, named, address)
        if (request.firstText != null) return ToolExecutionResult.failure(MessengerToolText.cannotStart(named), "NO_REPLY_TARGET")
        runner.start(request, null, conversations.currentId.value, introduced = false)
        return started("Как только «$contact» напишет в ${named.label}, начну отвечать.")
    }

    /** Человек недавно писал: отвечаем в тот же чат. null — уведомление уже закрыли, нужен другой путь. */
    private suspend fun continueChat(request: AutoChatRequest, target: ReplyTarget): ToolExecutionResult? {
        val first = request.firstText
        if (first != null) {
            if (store.channelFor(target)?.send(first) != true) return null
            store.markChatHeard(target.notificationKey)
        }
        runner.start(request, target, conversations.currentId.value, introduced = false, said = first)
        val done = if (first == null) "Переписываюсь с" else "Написал и дальше отвечаю сам:"
        return started("$done «${target.label}» в ${target.app.label}.")
    }

    /** Чата в уведомлениях нет — открываем его с готовым текстом, дальше ждём ответа. */
    private suspend fun writeFirst(request: AutoChatRequest, app: MessengerApp, address: String): ToolExecutionResult {
        val text = request.firstText ?: AutoChatRules.opening(AppLanguage.current())
        val opened = if (app == MessengerApp.WHATSAPP) {
            whatsApp.send(address, text, request.contact)
        } else {
            telegram.execute(
                buildJsonObject {
                    put("action", "send")
                    put("recipient", address)
                    put("text", text)
                }
            )
        }
        if (opened.status != ToolExecutionStatus.SUCCESS && opened.status != ToolExecutionStatus.USER_ACTION_REQUIRED) return opened
        // Слова пользователя ушли без «я ИИ-ассистент»: это скажет первый ответ самого OMNIX.
        runner.start(request, null, conversations.currentId.value, introduced = request.firstText == null, said = request.firstText)
        return opened.copy(summary = "${opened.summary} Когда «${request.contact}» ответит, дальше буду отвечать сам. $HOW_TO_STOP")
    }

    private fun started(text: String) = ToolExecutionResult.success(
        summary = "$text $HOW_TO_STOP",
        data = buildJsonObject { put("active", true) }
    )

    companion object {
        const val HOW_TO_STOP = "Скажите или напишите «стоп», когда хватит."

        fun whereQuestion(contact: String): String = "Где переписываться с «$contact»: в Telegram или WhatsApp?"
    }
}

/** «Стоп», «хватит общаться»: заканчивает переписку, начатую [AutoChatTool]. */
@Singleton
class AutoChatStopTool @Inject constructor(private val runner: AutoChatRunner) : OmniTool {

    override val toolId: String = AutoChatCommand.STOP_TOOL_ID
    override val description: String = "Останавливает переписку, которую OMNIX ведёт вместо пользователя"
    override val category: ToolCategory = ToolCategory.COMMUNICATION
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = true
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {}
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val session = runner.stop() ?: return ToolExecutionResult.failure("Переписка сейчас не идёт", "NOT_ACTIVE")
        val count = session.replies
        val replies = if (count == 0) "Ответов не было." else "Ответов: $count, все в этом чате."
        return ToolExecutionResult.success("Закончил переписку с «${session.label}». $replies")
    }
}
