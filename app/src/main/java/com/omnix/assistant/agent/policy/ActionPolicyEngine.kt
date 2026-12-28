package com.omnix.assistant.agent.policy

import com.omnix.assistant.agent.messages.autochat.AutoChatCommand
import com.omnix.assistant.agent.pc.PcPowerTool
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.tools.accessibility.UiClickTool
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenRisk
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStepsTool
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenWords
import com.omnix.assistant.agent.tools.communication.MessageArgs
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Policy Engine безопасности действий.
 *
 * LLM предлагает действие ([ProposedAction]) — решение о риске и подтверждении
 * принимает ТОЛЬКО политика. LLM не имеет канала повлиять на риск-оценку:
 * категория выводится из toolId, риск аргументов — из их содержимого
 * (детектор сумм), происхождение — из источника вызова, статический пол —
 * из объявления автора инструмента.
 *
 * ```
 * AI → Proposed Action → [здесь] → Risk Level → Confirmation?
 *   ├── NO  → Execute (PolicyDecision.Allow)
 *   └── YES → Ask user (PolicyDecision.RequireConfirmation → очередь подтверждений)
 * ```
 *
 * Форсированные правила (нельзя отключить настройками):
 *  - деньги в исходящем сообщении/платёжной операции → подтверждение всегда
 *    («Отправь Ивану 50 000» — обязательное подтверждение);
 *  - PAYMENT-инструменты → подтверждение всегда;
 *  - DELETE-инструменты (delete, wipe, clear) → подтверждение всегда;
 *  - нажатия в чужих приложениях (ui_click, screen_steps): отправка, удаление, деньги, согласия и
 *    доступы → всегда ([ScreenRisk]); открыть, полистать, найти — без вопроса (решение владельца 25.12);
 *    ввод текста в поле под курсором (type_text) → всегда;
 *  - AUTOMATION-происхождение + CALL/MESSAGE → подтверждение всегда
 *    (триггер-событие не имеет права звонить/писать самостоятельно, S-3).
 *
 * Настраиваемые правила ([ActionPolicySettings]): политика звонков
 * (ALWAYS / TRUSTED_ONLY / NEVER), политика сообщений (ALWAYS / MONEY_ONLY /
 * NEVER), доверенные контакты.
 */
@Singleton
class ActionPolicyEngine @Inject constructor(
    private val settingsProvider: ActionPolicySettingsProvider
) {

    fun evaluate(action: ProposedAction, tool: OmniTool): PolicyDecision {
        // ProposedAction нормализуется в ToolCall: детектор сумм и промпты
        // работают с аргументами в едином формате.
        val call = ToolCall(action.toolId, action.arguments)
        val origin = action.origin
        val settings = settingsProvider.current()
        val category = categoryOf(tool.toolId)

        // ---------------------------------------------------------- forced-правила
        when (category) {
            ActionCategory.PAYMENT -> {
                val amount = moneyInArguments(call)
                return PolicyDecision.RequireConfirmation(
                    prompt = paymentPrompt(amount),
                    forced = true,
                    risk = if (amount != null && amount >= MoneyAmountDetector.LARGE_AMOUNT_THRESHOLD) {
                        ActionRiskLevel.CRITICAL
                    } else {
                        ActionRiskLevel.HIGH
                    },
                    rationale = "PAYMENT always requires confirmation (amount=${amount ?: "n/a"})"
                )
            }

            ActionCategory.DELETE -> {
                val target = call.arguments["target"]?.jsonPrimitive?.contentOrNull
                    ?: call.arguments["name"]?.jsonPrimitive?.contentOrNull
                return PolicyDecision.RequireConfirmation(
                    prompt = deletePrompt(target, tool),
                    forced = true,
                    risk = ActionRiskLevel.HIGH,
                    rationale = "DELETE always requires confirmation"
                )
            }

            ActionCategory.ACCESSIBILITY_WRITE -> {
                if (call.toolId in SCREEN_TOOLS && origin == ActionOrigin.USER_REQUEST) return screenDecision(call)
                val preview = call.arguments["text"]?.jsonPrimitive?.contentOrNull?.take(60)
                return PolicyDecision.RequireConfirmation(
                    prompt = if (preview.isNullOrBlank()) {
                        "Выполнить действие в чужом приложении? Подтвердите."
                    } else {
                        "Ввести в активное поле текст «$preview»? Подтвердите."
                    },
                    forced = true,
                    risk = ActionRiskLevel.HIGH,
                    rationale = "ACCESSIBILITY_WRITE always requires confirmation"
                )
            }

            ActionCategory.CALL -> {
                val recipient = MessageArgs.recipient(call.arguments)
                val trusted = TrustedContactMatcher.isTrusted(recipient, settings.trustedContacts)
                val mustConfirm = when (settings.callPolicy) {
                    CallConfirmationPolicy.ALWAYS -> true
                    CallConfirmationPolicy.TRUSTED_ONLY -> !trusted
                    CallConfirmationPolicy.NEVER -> false
                } || origin == ActionOrigin.AUTOMATION
                return if (mustConfirm) {
                    PolicyDecision.RequireConfirmation(
                        prompt = callPrompt(MessageArgs.label(call.arguments), origin),
                        forced = origin == ActionOrigin.AUTOMATION,
                        risk = if (origin == ActionOrigin.AUTOMATION) ActionRiskLevel.HIGH else ActionRiskLevel.ELEVATED,
                        rationale = "CALL policy=${settings.callPolicy} trusted=$trusted origin=$origin"
                    )
                } else {
                    PolicyDecision.Allow(
                        risk = ActionRiskLevel.LOW,
                        rationale = "CALL policy=${settings.callPolicy} trusted contact"
                    )
                }
            }

            ActionCategory.MESSAGE -> {
                val recipient = MessageArgs.recipient(call.arguments)
                val message = MessageArgs.message(call.arguments).ifEmpty { null }
                val amount = MoneyAmountDetector.findAmount(message)
                val trusted = TrustedContactMatcher.isTrusted(recipient, settings.trustedContacts)
                val mustConfirm = when (settings.messagingPolicy) {
                    MessagingConfirmationPolicy.ALWAYS -> true
                    MessagingConfirmationPolicy.MONEY_ONLY -> amount != null
                    MessagingConfirmationPolicy.NEVER -> false
                } || amount != null || origin == ActionOrigin.AUTOMATION
                return if (mustConfirm) {
                    PolicyDecision.RequireConfirmation(
                        prompt = if (call.toolId == AutoChatCommand.START_TOOL_ID) {
                            autoChatPrompt(MessageArgs.label(call.arguments), message)
                        } else if (call.toolId == MESSENGER_REPLY_TOOL_ID && amount == null && origin != ActionOrigin.AUTOMATION) {
                            messengerReplyPrompt(recipient, message, call)
                        } else {
                            messagePrompt(MessageArgs.label(call.arguments), message, amount, origin)
                        },
                        forced = amount != null || origin == ActionOrigin.AUTOMATION,
                        risk = when {
                            amount != null && amount >= MoneyAmountDetector.LARGE_AMOUNT_THRESHOLD ->
                                ActionRiskLevel.CRITICAL
                            amount != null -> ActionRiskLevel.HIGH
                            origin == ActionOrigin.AUTOMATION -> ActionRiskLevel.HIGH
                            else -> ActionRiskLevel.ELEVATED
                        },
                        rationale = "MESSAGE policy=${settings.messagingPolicy} amount=$amount trusted=$trusted origin=$origin"
                    )
                } else {
                    PolicyDecision.Allow(
                        risk = ActionRiskLevel.LOW,
                        rationale = "MESSAGE policy=${settings.messagingPolicy} no money signals"
                    )
                }
            }

            ActionCategory.STATUS_READ,
            ActionCategory.APP_LAUNCH,
            ActionCategory.DEVICE_MUTATION,
            ActionCategory.ACCESSIBILITY_READ,
            ActionCategory.OTHER -> Unit // решает статический пол ниже
        }

        // ------------------------------------------------------- статический пол
        // Политика никогда не понижает риск, объявленный автором инструмента.
        val floor = tool.riskLevel.policyFloor()
        if (floor != null) {
            return PolicyDecision.RequireConfirmation(
                prompt = if (call.toolId == PcPowerTool.TOOL_ID) {
                    PcPowerTool.prompt(call.arguments)
                } else {
                    "Действие «${tool.description}» требует подтверждения. Подтвердить выполнение?"
                },
                forced = tool.riskLevel == ToolRisk.HIGH || tool.riskLevel == ToolRisk.CRITICAL,
                risk = floor,
                rationale = "Static tool risk ${tool.riskLevel} is a policy floor"
            )
        }

        return PolicyDecision.Allow(
            risk = ActionRiskLevel.LOW,
            rationale = "Category ${category.name} does not require confirmation"
        )
    }

    // ------------------------------------------------------------ helpers

    /** Спрашиваем один раз и до начала — и называем именно те кнопки, которые нельзя нажимать молча. */
    private fun screenDecision(call: ToolCall): PolicyDecision {
        val risky = ScreenStepsTool.stepsOf(call)?.let(ScreenRisk::riskySteps).orEmpty()
        if (risky.isEmpty()) {
            return PolicyDecision.Allow(ActionRiskLevel.LOW, "Screen steps without sending, deleting, paying or consent")
        }
        return PolicyDecision.RequireConfirmation(
            prompt = risky.joinToString(", ") { ScreenWords.todo(it) }.replaceFirstChar(Char::uppercase) + "? Подтвердите.",
            forced = true,
            risk = ActionRiskLevel.HIGH,
            rationale = "Screen steps with ${risky.size} risky taps"
        )
    }

    private fun moneyInArguments(call: ToolCall): Long? {
        // Структурная сумма: имя поля amount/sum/total/price/cost — само
        // денежный контекст («15000» в поле amount — деньги, а не «номер 25»).
        // Без этого подтверждение платежа слепое (сумма не показана) и риск
        // занижен до HIGH вместо CRITICAL для крупных переводов.
        for ((key, value) in call.arguments) {
            if (value !is JsonPrimitive || !value.isString) continue
            val text = value.content
            MoneyAmountDetector.findAmount(text)?.let { return it }
            if (key.lowercase() in MONEY_KEYS) {
                text.replace(" ", "").replace("\u00A0", "")
                    .trim().toDoubleOrNull()?.toLong()?.takeIf { it > 0 }?.let { return it }
            }
        }
        return null
    }

    // ------------------------------------------------------------ prompts

    private fun callPrompt(recipient: String, origin: ActionOrigin): String {
        val who = recipient.ifBlank { "контакту" }
        return if (origin == ActionOrigin.AUTOMATION) {
            "Сценарий хочет позвонить $who. Подтвердите звонок."
        } else {
            "Позвонить $who? Подтвердите."
        }
    }

    private fun messagePrompt(
        recipient: String,
        message: String?,
        amount: Long?,
        origin: ActionOrigin
    ): String {
        val who = recipient.ifBlank { "контакту" }
        val prefix = if (origin == ActionOrigin.AUTOMATION) "Сценарий хочет отправить сообщение" else "Отправить"
        return when {
            amount != null && amount >= MoneyAmountDetector.LARGE_AMOUNT_THRESHOLD ->
                "$prefix $who денежный перевод на ${MoneyAmountDetector.formatAmount(amount)}? Это крупная сумма — подтвердите обязательно."
            amount != null ->
                "$prefix $who сумму ${MoneyAmountDetector.formatAmount(amount)}? Подтвердите перевод."
            message.isNullOrBlank() ->
                "$prefix $who сообщение? Подтвердите."
            else -> {
                val preview = message.take(60)
                "$prefix $who сообщение «$preview»? Подтвердите."
            }
        }
    }

    /** [message] — первое сообщение словами человека: его тоже подтверждают до отправки. */
    private fun autoChatPrompt(recipient: String, message: String?): String =
        if (message == null) "Отвечать «$recipient» вместо вас, пока не скажете «стоп»? Подтвердите."
        else "Написать «$recipient»: «${message.take(AUTO_CHAT_PREVIEW)}» — и дальше отвечать вместо вас, пока не скажете «стоп»? Подтвердите."

    /** «Ответить в чат «Мама», Telegram: «Скоро буду»? Подтвердите.» — чат виден до отправки. */
    private fun messengerReplyPrompt(recipient: String, message: String?, call: ToolCall): String {
        val app = (call.arguments["app_label"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
        val chat = when {
            recipient.isBlank() -> "в последний чат"
            app.isNotEmpty() -> "в чат «$recipient», $app"
            else -> "в чат «$recipient»"
        }
        val preview = message?.take(80).orEmpty()
        return if (preview.isBlank()) "Ответить $chat? Подтвердите." else "Ответить $chat: «$preview»? Подтвердите."
    }

    private fun paymentPrompt(amount: Long?): String = if (amount != null) {
        "Платёжная операция на ${MoneyAmountDetector.formatAmount(amount)} требует обязательного подтверждения. Подтвердить?"
    } else {
        "Платёжная операция требует обязательного подтверждения. Подтвердить?"
    }

    private fun deletePrompt(target: String?, tool: OmniTool): String {
        val what = target?.takeIf { it.isNotBlank() } ?: tool.description
        return "Удалить «$what»? Действие необратимо — подтвердите."
    }

    companion object {
        /** Имена полей-сумм: их значение — деньги даже без валютного контекста. */
        private val MONEY_KEYS = setOf("amount", "sum", "total", "price", "cost")

        private val SCREEN_TOOLS = setOf(UiClickTool.TOOL_ID, ScreenStepsTool.TOOL_ID)

        private const val AUTO_CHAT_PREVIEW = 120

        /** Ответ в мессенджер через уведомление (MessengerReplyTool). */
        const val MESSENGER_REPLY_TOOL_ID = "communication.messenger_reply"

        /**
         * Категория по toolId — единственный вход риск-классификации,
         * недоступный для манипуляции со стороны модели (аргументы влияют
         * только на детектор сумм).
         */
        fun categoryOf(toolId: String): ActionCategory = when {
            toolId.startsWith("system.") || toolId.startsWith("health.") ||
                toolId.startsWith("intelligence.weather") || toolId.startsWith("intelligence.vision") ->
                ActionCategory.STATUS_READ

            toolId.startsWith("accessibility.") ->
                if (toolId == "accessibility.screen_reader") ActionCategory.ACCESSIBILITY_READ
                else ActionCategory.ACCESSIBILITY_WRITE

            toolId.contains("pay") || toolId.contains("transfer") -> ActionCategory.PAYMENT

            toolId.contains("forget") || toolId.contains("delete") ||
                toolId.contains("wipe") || toolId.contains("clear") -> ActionCategory.DELETE

            toolId == "communication.call" -> ActionCategory.CALL

            toolId == "communication.sms" || toolId == "communication.telegram" || toolId == "communication.whatsapp" ||
                toolId == MESSENGER_REPLY_TOOL_ID || toolId == AutoChatCommand.START_TOOL_ID -> ActionCategory.MESSAGE

            toolId.startsWith("communication.") -> ActionCategory.OTHER // contacts, share

            toolId == "device.open_app" -> ActionCategory.APP_LAUNCH

            toolId.startsWith("device.") -> ActionCategory.DEVICE_MUTATION

            toolId.startsWith("media.") -> ActionCategory.DEVICE_MUTATION

            toolId.startsWith("productivity.") -> ActionCategory.OTHER

            toolId.startsWith("intelligence.") -> ActionCategory.OTHER

            toolId.startsWith("memory.") -> ActionCategory.OTHER

            toolId.startsWith("location.") -> ActionCategory.OTHER

            else -> ActionCategory.OTHER
        }
    }
}
