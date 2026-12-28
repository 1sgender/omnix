package com.omnix.assistant.agent.tools.device

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.omnix.assistant.agent.capability.DeviceCapabilityRegistry
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.tools.accessibility.OmnixAccessibilityService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/** «Включи автоповорот», «пусть экран гаснет через 5 минут», «заблокируй телефон». */
@Singleton
class PhoneScreenTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val capabilities: DeviceCapabilityRegistry
) : OmniTool {

    private val launcher = ScreenLauncher(context)

    override val toolId: String = TOOL_ID
    override val description: String =
        "Экран телефона: автоповорот (action=rotate_on или rotate_off), через сколько гаснет (action=sleep, minutes), заблокировать телефон (action=lock)"
    override val category: ToolCategory = ToolCategory.DEVICE
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = true
    override val executionTimeoutMs: Long = BackgroundLaunchPolicy.BUDGET_MS

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(ARG_ACTION) {
                put("type", "string")
                put("description", "rotate_on, rotate_off, sleep или lock")
            }
            putJsonObject(ARG_MINUTES) {
                put("type", "integer")
                put("description", "Для sleep: через сколько минут гаснет экран, от 1 до 30")
            }
        }
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult =
        when ((arguments[ARG_ACTION] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()) {
            ROTATE_ON -> write(Settings.System.ACCELEROMETER_ROTATION, 1, "Включил автоповорот экрана.")
            ROTATE_OFF -> write(Settings.System.ACCELEROMETER_ROTATION, 0, "Выключил автоповорот экрана.")
            SLEEP -> {
                val minutes = (arguments[ARG_MINUTES] as? JsonPrimitive)?.intOrNull?.coerceIn(1, MAX_MINUTES)
                if (minutes == null) ToolExecutionResult.failure("Через сколько минут гасить экран?", "MISSING_PARAM")
                else write(Settings.System.SCREEN_OFF_TIMEOUT, minutes * MINUTE_MS, "Экран будет гаснуть через $minutes мин.")
            }
            LOCK -> lock()
            else -> ToolExecutionResult.failure("Не понял, что сделать с экраном.", "MISSING_PARAM")
        }

    private suspend fun write(setting: String, value: Int, done: String): ToolExecutionResult {
        if (!capabilities.canWriteSystemSettings()) {
            val screen = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return launcher.open(screen, "настройки") {
                ToolExecutionResult.userActionRequired(
                    "Чтобы менять настройки экрана самому, мне нужно разрешение. Открыл этот экран: включите OMNIX и повторите просьбу.",
                    "WRITE_SETTINGS_PERMISSION_REQUIRED"
                )
            }
        }
        val saved = try {
            Settings.System.putInt(context.contentResolver, setting, value) &&
                Settings.System.getInt(context.contentResolver, setting, -1) == value
        } catch (e: SecurityException) {
            false
        } catch (e: IllegalArgumentException) {
            false
        }
        return if (saved) ToolExecutionResult.success(done)
        else ToolExecutionResult.failure("Телефон не дал изменить эту настройку.", "SETTING_REJECTED")
    }

    private fun lock(): ToolExecutionResult = when {
        OmnixAccessibilityService.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) ->
            ToolExecutionResult.success("Заблокировал телефон.")
        OmnixAccessibilityService.isServiceRunning() -> ToolExecutionResult.failure("Телефон не дал себя заблокировать.", "LOCK_REJECTED")
        else -> ToolExecutionResult.userActionRequired(
            "Заблокировать телефон могу, только когда включено управление экраном: Настройки → Специальные возможности → OMNIX.",
            "ACCESSIBILITY_REQUIRED"
        )
    }

    companion object {
        const val TOOL_ID = "device.screen"
        const val ARG_ACTION = "action"
        const val ARG_MINUTES = "minutes"
        const val ROTATE_ON = "rotate_on"
        const val ROTATE_OFF = "rotate_off"
        const val SLEEP = "sleep"
        const val LOCK = "lock"
        private const val MAX_MINUTES = 30
        private const val MINUTE_MS = 60_000
    }
}
