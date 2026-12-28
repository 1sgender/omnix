package com.omnix.assistant.agent.tools.communication

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.tools.accessibility.AccessibilityActionResult
import com.omnix.assistant.agent.tools.accessibility.OmnixAccessibilityService
import com.omnix.assistant.agent.tools.device.BackgroundLaunchExecutor
import com.omnix.assistant.agent.tools.device.ScreenLauncher
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Первое сообщение человеку в мессенджере: открывает чат ссылкой, где текст уже в поле ввода, и, если
 * включено управление экраном, нажимает «Отправить». «Отправил» говорит только после нажатия.
 */
internal class ChatOpener(private val context: Context, private val app: MessengerApp) {

    private val launcher = ScreenLauncher(context)

    fun installedPackage(): String? = app.packages.firstOrNull { pkg ->
        context.packageManager.getLaunchIntentForPackage(pkg) != null
    }

    /** Номер для ссылки: в телефонной книге он бывает записан по-местному («8 65…»), а мессенджеру нужен полный. */
    fun internationalDigits(number: String): String {
        val telephony = context.getSystemService(TelephonyManager::class.java)
        val country = telephony?.simCountryIso?.ifEmpty { null } ?: telephony?.networkCountryIso.orEmpty()
        val full = if (number.startsWith("+") || country.isEmpty()) null
        else PhoneNumberUtils.formatNumberToE164(number, country.uppercase())
        return (full ?: number).filter { it.isDigit() }
    }

    /** @param noChat что делать, если мессенджер такую ссылку не открывает. */
    suspend fun send(link: Uri, label: String, text: String, noChat: suspend () -> ToolExecutionResult): ToolExecutionResult {
        val chat = Intent(Intent.ACTION_VIEW, link).setPackage(installedPackage()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Из фона (протокол, погашенный экран) прямой запуск Android отбрасывал, а ответ был
        // «Открыл чат». Теперь законный путь, иначе уведомление: тап откроет чат с готовым текстом.
        when (launcher.executor.launch(chat, app.label)) {
            BackgroundLaunchExecutor.Result.Started -> Unit
            BackgroundLaunchExecutor.Result.Blocked -> return launcher.blocked(app.label, chat)
            BackgroundLaunchExecutor.Result.NotFound -> return noChat()
            BackgroundLaunchExecutor.Result.Denied ->
                return ToolExecutionResult.failure("Система запретила открыть ${app.label}.", "LAUNCH_DENIED")
        }

        if (OmnixAccessibilityService.isServiceRunning()) {
            // Нажимаем, как только чат открылся и наш текст встал в поле: ждать по таймеру незачем.
            val click = OmnixAccessibilityService.awaitOnScreen(SEND_WAIT_MS) {
                OmnixAccessibilityService.clickExactDescription(
                    packages = app.packages,
                    descriptions = SEND_BUTTON_LABELS,
                    typed = text
                ).takeIf { it is AccessibilityActionResult.Performed || it is AccessibilityActionResult.PrivacyBlocked }
            }
            if (click is AccessibilityActionResult.Performed) {
                return ToolExecutionResult.success(
                    summary = "Отправил в ${app.label}: $label.",
                    data = result(label, "chat")
                )
            }
        }
        return ToolExecutionResult.userActionRequired(
            summary = "Открыл чат с $label в ${app.label}, текст уже в поле. Нажмите «Отправить».",
            reason = "${app.name}_SEND_REQUIRES_USER",
            data = result(label, "draft")
        )
    }

    private fun result(label: String, via: String) = buildJsonObject {
        put("action", "send")
        put("chat", label)
        put("via", via)
    }

    companion object {
        const val SEND_WAIT_MS = 4_000L

        /** Подпись кнопки отправки на языках интерфейса владельцев. */
        private val SEND_BUTTON_LABELS = setOf("отправить", "send", "gönder", "yuborish", "жіберу", "ugrat")
    }
}
