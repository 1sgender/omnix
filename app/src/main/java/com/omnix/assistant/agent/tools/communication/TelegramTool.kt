package com.omnix.assistant.agent.tools.communication

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.omnix.assistant.agent.capability.DangerLevel
import com.omnix.assistant.agent.capability.OmniCapability
import com.omnix.assistant.agent.capability.ToolCapabilityContract
import com.omnix.assistant.agent.core.CapabilityAwareTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.messages.IncomingMessageStore
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.tools.accessibility.AccessibilityActionResult
import com.omnix.assistant.agent.tools.accessibility.OmnixAccessibilityService
import com.omnix.assistant.agent.tools.device.BackgroundLaunchExecutor
import com.omnix.assistant.agent.tools.device.BackgroundLaunchPolicy
import com.omnix.assistant.agent.tools.device.ScreenLauncher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Telegram: открыть приложение или отправить сообщение человеку.
 *
 * Отправка, от самого надёжного пути к запасному:
 *  1. Человек недавно писал — ответ уходит через его уведомление, без открытия Telegram.
 *  2. Человек есть в контактах — открываем чат с ним ссылкой `tg://resolve?phone=…&text=…`
 *     (текст уже в поле ввода) и, если включена служба специальных возможностей
 *     OMNIX, нажимаем «Отправить». Без неё — честно просим нажать самому.
 *  3. Получатель не найден — окно «Поделиться» Telegram с готовым текстом.
 *
 * «Отправил» говорим только когда отправка действительно выполнена (1 или нажатие в 2).
 * Подтверждение до отправки спрашивает ActionPolicyEngine (категория MESSAGE).
 */
@Singleton
class TelegramTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val contacts: ContactResolver,
    private val incoming: IncomingMessageStore
) : CapabilityAwareTool {

    private val launcher = ScreenLauncher(context)

    override val toolId: String = "communication.telegram"
    override val description: String =
        "Отправляет сообщение человеку в Telegram (action=send, text, recipient — имя контакта, номер или @username) " +
            "или открывает Telegram (action=open). Подтверждение у пользователя спросит приложение"
    override val category: ToolCategory = ToolCategory.COMMUNICATION
    override val riskLevel: ToolRisk = ToolRisk.CONFIRMATION_REQUIRED
    override val isOffline: Boolean = true
    override val mayDiscloseUserContentExternally: Boolean = true
    override val requiresForeground: Boolean = true

    // Поиск контакта + запуск Telegram + ожидание кнопки «Отправить» (SEND_WAIT_MS) не влезали
    // в общие 4 с: вместо «Открыл чат, нажмите Отправить» звучал технический таймаут (аудит 13.12).
    override val executionTimeoutMs: Long = BackgroundLaunchPolicy.BUDGET_MS + SEND_WAIT_MS

    override val capabilityContract = ToolCapabilityContract(
        capabilities = emptySet(),
        dangerLevel = DangerLevel.LOW
    )
    override val capability: OmniCapability = OmniCapability.Apps

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") {
                put("type", "string")
                put("description", "'send' — отправить сообщение, 'open' — открыть Telegram")
            }
            putJsonObject("text") {
                put("type", "string")
                put("description", "Готовый текст сообщения, без заглушек (для action=send)")
            }
            putJsonObject("recipient") {
                put("type", "string")
                put("description", "Кому: имя контакта, номер телефона или @username")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive("action")) })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val text = MessageArgs.message(arguments)
        val action = arguments["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()
            ?: if (text.isNotEmpty()) "send" else "open"

        return when (action) {
            "open" -> openTelegram()
            "send" -> {
                if (text.isEmpty()) {
                    return ToolExecutionResult.failure(
                        summary = "Не понял, что написать в Telegram",
                        error = "MISSING_TEXT"
                    )
                }
                send(text, MessageArgs.recipient(arguments).trim())
            }
            else -> ToolExecutionResult.failure(
                summary = "Неизвестное действие: $action",
                error = "UNKNOWN_ACTION"
            )
        }
    }

    private suspend fun send(text: String, recipient: String): ToolExecutionResult {
        val telegram = installedTelegram() ?: return ToolExecutionResult.failure(
            summary = "Telegram не установлен на этом телефоне.",
            error = "TELEGRAM_NOT_INSTALLED"
        )
        if (recipient.isEmpty()) return shareText(text, telegram)

        if (recipient.startsWith("@") && USERNAME.matches(recipient.drop(1))) {
            return openChatAndSend(telegram, "domain=${recipient.drop(1)}", recipient, text)
        }

        // 1. Свежее уведомление от этого человека: отвечаем прямо через него.
        incoming.findTarget(recipient, MessengerApp.TELEGRAM)?.let { target ->
            val channel = incoming.channelFor(target)
            if (channel != null && channel.send(text)) {
                incoming.markChatHeard(target.notificationKey)
                return ToolExecutionResult.success(
                    summary = "Отправил в Telegram: ${target.label}.",
                    data = buildJsonObject {
                        put("action", "send")
                        put("chat", target.label)
                        put("via", "notification")
                    }
                )
            }
        }

        // 2. Контакт в телефонной книге: чат по номеру.
        return when (val contact = contacts.resolve(recipient)) {
            is ContactResolution.Resolved -> {
                val digits = contact.phoneNumber.filter { it.isDigit() }
                openChatAndSend(telegram, "phone=$digits", contact.displayName ?: recipient, text)
            }
            is ContactResolution.Ambiguous -> ToolExecutionResult.failure(
                summary = "Нашёл несколько контактов: " +
                    contact.candidates.take(MAX_CANDIDATES).joinToString(", ") { it.first } + ". Кому именно?",
                error = "AMBIGUOUS_RECIPIENT"
            )
            is ContactResolution.PermissionRequired,
            is ContactResolution.NotFound ->
                // Имени нет в контактах, но латиницей одним словом — это ник: открываем его чат.
                if (recipient.length >= MIN_USERNAME && USERNAME.matches(recipient)) {
                    openChatAndSend(telegram, "domain=$recipient", "@$recipient", text)
                } else {
                    shareText(text, telegram)
                }
        }
    }

    /** Открывает чат с текстом в поле ввода и, если можем, нажимает «Отправить». */
    private suspend fun openChatAndSend(
        telegram: String,
        peer: String,
        label: String,
        text: String
    ): ToolExecutionResult {
        val uri = Uri.parse("tg://resolve?$peer&text=${Uri.encode(text.take(MAX_TEXT_CHARS))}")
        val chat = Intent(Intent.ACTION_VIEW, uri).setPackage(telegram).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Из фона (протокол, погашенный экран) прямой запуск Android отбрасывал, а ответ был
        // «Открыл чат». Теперь законный путь, иначе уведомление: тап откроет чат с готовым текстом.
        when (launcher.executor.launch(chat, "Telegram")) {
            BackgroundLaunchExecutor.Result.Started -> Unit
            BackgroundLaunchExecutor.Result.Blocked -> return launcher.blocked("Telegram", chat)
            BackgroundLaunchExecutor.Result.NotFound -> return shareText(text, telegram)
            BackgroundLaunchExecutor.Result.Denied ->
                return ToolExecutionResult.failure("Система запретила открыть Telegram.", "LAUNCH_DENIED")
        }

        if (OmnixAccessibilityService.isServiceRunning()) {
            // Нажимаем, как только чат открылся и наш текст встал в поле: ждать по таймеру незачем.
            val click = OmnixAccessibilityService.awaitOnScreen(SEND_WAIT_MS) {
                OmnixAccessibilityService.clickExactDescription(
                    packages = MessengerApp.TELEGRAM.packages,
                    descriptions = SEND_BUTTON_LABELS,
                    typed = text.take(MAX_TEXT_CHARS)
                ).takeIf { it is AccessibilityActionResult.Performed || it is AccessibilityActionResult.PrivacyBlocked }
            }
            if (click is AccessibilityActionResult.Performed) {
                return ToolExecutionResult.success(
                    summary = "Отправил в Telegram: $label.",
                    data = buildJsonObject {
                        put("action", "send")
                        put("chat", label)
                        put("via", "chat")
                    }
                )
            }
        }
        return ToolExecutionResult.userActionRequired(
            summary = "Открыл чат с $label в Telegram, текст уже в поле. Нажмите «Отправить».",
            reason = "TELEGRAM_SEND_REQUIRES_USER",
            data = buildJsonObject {
                put("action", "send")
                put("chat", label)
                put("via", "draft")
            }
        )
    }

    private suspend fun openTelegram(): ToolExecutionResult {
        val telegram = installedTelegram() ?: return ToolExecutionResult.failure(
            summary = "Telegram не установлен на этом телефоне.",
            error = "TELEGRAM_NOT_INSTALLED"
        )
        val intent = context.packageManager.getLaunchIntentForPackage(telegram)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return ToolExecutionResult.failure("Не удалось открыть Telegram.", "TELEGRAM_OPEN_ERROR")
        return launcher.open(intent, "Telegram") {
            ToolExecutionResult.success(
                summary = "Открываю Telegram.",
                data = buildJsonObject { put("action", "open") }
            )
        }
    }

    /** Кому — не знаем: окно «Поделиться» Telegram, чат выбирает пользователь. */
    private suspend fun shareText(text: String, telegram: String): ToolExecutionResult {
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            `package` = telegram
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return launcher.open(share, "Telegram") {
            ToolExecutionResult.userActionRequired(
                summary = "Открыл Telegram с готовым текстом. Выберите чат и отправьте.",
                reason = "TELEGRAM_SEND_REQUIRES_USER",
                data = buildJsonObject {
                    put("action", "send")
                    put("via", "share")
                }
            )
        }
    }

    private fun installedTelegram(): String? = MessengerApp.TELEGRAM.packages.firstOrNull { pkg ->
        context.packageManager.getLaunchIntentForPackage(pkg) != null
    }

    private companion object {
        const val MAX_CANDIDATES = 3
        /** Ники Telegram короче пяти символов бывают только купленными. */
        const val MIN_USERNAME = 5
        const val MAX_TEXT_CHARS = 4_000
        const val SEND_WAIT_MS = 4_000L
        val USERNAME = Regex("[A-Za-z][A-Za-z0-9_]{3,31}")

        /** Подпись кнопки отправки в Telegram на языках интерфейса владельцев. */
        val SEND_BUTTON_LABELS = setOf("отправить", "send", "gönder", "yuborish", "жіберу", "ugrat")
    }
}
