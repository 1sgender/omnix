package com.omnix.assistant.agent.tools.communication

import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.messages.IncomingMessageStore
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.messages.MessengerVoiceCommand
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
    private val conversations: ChatConversationStore
) : OmniTool {

    override val toolId: String = AutoChatCommand.START_TOOL_ID
    override val description: String =
        "Переписывается с человеком в мессенджере вместо пользователя, пока тот не скажет «стоп»: " +
            "«пообщайся с …», «отвечай … за меня». Одно сообщение отправляют другие инструменты"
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
            putJsonObject(AutoChatCommand.ARG_TOPIC) {
                put("type", "string")
                put("description", "Тема разговора, если пользователь её назвал")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive(MessengerVoiceCommand.ARG_RECIPIENT)) })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        if (!access.isGranted()) return MessengerToolText.accessNeeded(access)
        val contact = MessageArgs.recipient(arguments)
        if (contact.isEmpty()) return ToolExecutionResult.failure("Не понял, с кем переписываться", "MISSING_RECIPIENT")
        val named = MessengerToolText.app(arguments)?.takeIf { it in AutoChatCommand.APPS }
        val request = AutoChatRequest(contact, named, MessengerToolText.string(arguments, AutoChatCommand.ARG_TOPIC))

        val target = store.findTarget(contact.removePrefix("@"), named)?.takeIf { it.app in AutoChatCommand.APPS }
        if (target != null) {
            runner.start(request, target, conversations.currentId.value, introduced = false)
            return started("Переписываюсь с «${target.label}» в ${target.app.label}.")
        }
        if (named == null) {
            state.askWhere(request)
            return ToolExecutionResult.failure(whereQuestion(contact), "MISSING_APP")
        }
        if (named != MessengerApp.TELEGRAM) {
            runner.start(request, null, conversations.currentId.value, introduced = false)
            return started("Как только «$contact» напишет в ${named.label}, начну отвечать.")
        }
        return greetInTelegram(request)
    }

    /** Чата в уведомлениях нет — открываем его с готовым приветствием, дальше ждём ответа. */
    private suspend fun greetInTelegram(request: AutoChatRequest): ToolExecutionResult {
        val opened = telegram.execute(
            buildJsonObject {
                put("action", "send")
                put("recipient", request.contact)
                put("text", AutoChatRules.opening(AppLanguage.current()))
            }
        )
        if (opened.status != ToolExecutionStatus.SUCCESS && opened.status != ToolExecutionStatus.USER_ACTION_REQUIRED) return opened
        runner.start(request, null, conversations.currentId.value, introduced = true)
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
