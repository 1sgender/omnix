package com.omnix.assistant.agent.tools.device

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.omnix.assistant.R
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.tools.accessibility.AccessibilityEnablement
import com.omnix.assistant.agent.tools.accessibility.AccessibilityStatusReader
import com.omnix.assistant.agent.tools.accessibility.AccessibilityWizardRequest
import com.omnix.assistant.core.permission.UserActionNotifier
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Открыть экран другого приложения (календарь, карты, звонилку, Telegram, любое приложение)
 * с учётом запрета Android на запуск из фона. Раньше часть инструментов вызывала
 * startActivity напрямую: из протокола или с погашенным экраном Android молча отбрасывал
 * запуск, а OMNIX говорил «Открываю» (аудит 13.12). Теперь у всех один путь:
 * [BackgroundLaunchExecutor], а если законных путей нет — уведомление, тап по которому открывает экран.
 */
internal class ScreenLauncher(private val context: Context) {

    val executor = BackgroundLaunchExecutor(context)

    /** Запускает [intent]; при успехе возвращает [onStarted], иначе честную причину. */
    suspend fun open(
        intent: Intent,
        label: String,
        onStarted: () -> ToolExecutionResult
    ): ToolExecutionResult = when (executor.launch(intent, label)) {
        BackgroundLaunchExecutor.Result.Started -> onStarted()
        BackgroundLaunchExecutor.Result.Blocked -> blocked(label, intent)
        BackgroundLaunchExecutor.Result.NotFound ->
            ToolExecutionResult.failure("Не нашёл приложение, чтобы открыть: $label", "ACTIVITY_NOT_FOUND")
        BackgroundLaunchExecutor.Result.Denied ->
            ToolExecutionResult.failure("Система запретила открыть: $label", "LAUNCH_DENIED")
    }

    /**
     * Экран OMNIX закрыт, и Android молча отбросил бы запуск: раньше инструмент
     * отвечал «Открываю…» и ничего не открывалось. Теперь честно говорим причину
     * и даём законный путь: уведомление (тап по нему запускает приложение) и
     * кнопку выдачи разрешения «Поверх других приложений».
     */
    fun blocked(label: String, intent: Intent): ToolExecutionResult {
        val overlaySettings = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
        // Служба специальных возможностей необязательна: подсказываем её только пока
        // она не включена, без навязывания, и сразу говорим про запасной путь.
        val a11yStatus = runCatching { AccessibilityStatusReader.read(context) }.getOrNull()
        val suggestA11y = a11yStatus != null &&
            AccessibilityEnablement.shouldSuggestInBlockedLaunch(a11yStatus)
        // Слой agent не знает про presentation: берём стартовое намерение своего пакета.
        val wizardIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.putExtra(AccessibilityWizardRequest.EXTRA_OPEN_WIZARD, true)
        UserActionNotifier.show(
            context = context,
            channelId = LAUNCH_CHANNEL_ID,
            channelName = context.getString(R.string.omnix_perm_launch_channel),
            notificationId = LAUNCH_NOTIFICATION_ID,
            title = context.getString(R.string.omnix_perm_launch_title, label),
            text = context.getString(R.string.omnix_perm_launch_text),
            open = intent,
            extra = UserActionNotifier.ExtraAction(
                label = context.getString(R.string.omnix_perm_launch_overlay),
                intent = overlaySettings
            ),
            secondExtra = if (suggestA11y && wizardIntent != null) {
                UserActionNotifier.ExtraAction(
                    label = context.getString(R.string.omnix_a11y_notification_action),
                    intent = wizardIntent
                )
            } else {
                null
            }
        )
        val blockedText = context.getString(R.string.omnix_perm_launch_blocked, label)
        return ToolExecutionResult.userActionRequired(
            summary = if (suggestA11y) {
                blockedText + " " + context.getString(R.string.omnix_a11y_hint_blocked_launch)
            } else {
                blockedText
            },
            reason = "BACKGROUND_LAUNCH_BLOCKED",
            data = buildJsonObject { put("label", label) }
        )
    }

    private companion object {
        const val LAUNCH_CHANNEL_ID = "omnix_app_launch"
        const val LAUNCH_NOTIFICATION_ID = 7411
    }
}
