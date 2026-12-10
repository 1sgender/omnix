package com.omnix.assistant.agent.tools.productivity

import com.omnix.assistant.agent.automation.engine.AutomationLimitReachedException
import com.omnix.assistant.agent.automation.engine.PersonalAutomationEngine
import com.omnix.assistant.agent.automation.model.AutomationTriggerType
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.core.license.ClientPlanGate
import kotlinx.serialization.json.*
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
class CreateAutomationTool @Inject constructor(
    private val automationEngineProvider: Provider<PersonalAutomationEngine>
) : OmniTool {

    override val toolId: String = "productivity.create_automation"
    override val description: String = "Создаёт правило автоматизации при системных событиях (подключение наушников, Wi-Fi, низкий заряд батареи)"
    override val category: ToolCategory = ToolCategory.PRODUCTIVITY
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = true

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("name") {
                put("type", "string")
                put("description", "Название автоматизации (например: Режим наушников)")
            }
            putJsonObject("trigger_type") {
                put("type", "string")
                put("description", "Тип триггера: HEADPHONES_CONNECTED, HEADPHONES_DISCONNECTED, BATTERY_LOW, WIFI_CONNECTED, TIME_SCHEDULE")
            }
            putJsonObject("trigger_param") {
                put("type", "string")
                put("description", "Параметр триггера: для TIME_SCHEDULE — время '07:00'")
            }
            putJsonObject("tool_action") {
                put("type", "string")
                put("description", "Идентификатор инструмента (например: media.control, device.flashlight, device.volume, device.open_app)")
            }
            putJsonObject("action_params") {
                put("type", "object")
                put("description", "Параметры для вызываемого инструмента")
            }
            putJsonObject("voice_announcement") {
                put("type", "string")
                put("description", "Голосовое подтверждение при срабатывании")
            }
        }
        put("required", buildJsonArray {
            add("trigger_type")
            add("tool_action")
        })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val triggerType = parseTrigger(arguments["trigger_type"]?.jsonPrimitive?.contentOrNull ?: "HEADPHONES_CONNECTED")

        val rawTriggerParam = arguments["trigger_param"]?.jsonPrimitive?.contentOrNull ?: ""
        // Расписание сработает только при каноническом «HH:MM»: «7:00» от ИИ
        // раньше сохранялось как есть и правило молча не срабатывало никогда.
        val triggerParam = if (triggerType == AutomationTriggerType.TIME_SCHEDULE) {
            normalizeTime(rawTriggerParam) ?: return ToolExecutionResult.failure(
                "Не понял время. Скажите, например, «в 07:30».",
                "MISSING_PARAM"
            )
        } else {
            rawTriggerParam
        }

        val toolAction = arguments["tool_action"]?.jsonPrimitive?.contentOrNull ?: "media.control"
        val actionParams = arguments["action_params"]?.jsonObject ?: buildJsonObject { put("action", "next") }
        val name = arguments["name"]?.jsonPrimitive?.contentOrNull ?: "Автоматизация для ${triggerType.name}"
        val announcement = arguments["voice_announcement"]?.jsonPrimitive?.contentOrNull ?: "Автоматизация '$name' выполнена."

        return try {
            val call = ToolCall(toolId = toolAction, arguments = actionParams)
            val engine = automationEngineProvider.get()
            engine.createAutomationRule(
                name = name,
                triggerType = triggerType,
                triggerParam = triggerParam,
                actions = listOf(call),
                voiceAnnouncement = announcement
            )

            ToolExecutionResult.success(
                summary = "Автоматизация '$name' успешно создана",
                data = buildJsonObject {
                    put("name", name)
                    put("trigger", triggerType.name)
                    put("action", toolAction)
                }
            )
        } catch (e: AutomationLimitReachedException) {
            ToolExecutionResult.failure(
                "Лимит автоматизаций тарифа исчерпан (максимум ${e.max}). " +
                    "Удалите лишние или обновите план.",
                ClientPlanGate.ERROR_PLAN_LIMIT
            )
        } catch (e: Exception) {
            ToolExecutionResult.failure("Не удалось создать автоматизацию: ${e.localizedMessage}", "AUTOMATION_ERROR")
        }
    }

    companion object {
        private val CLOCK = Regex("^(\\d{1,2})(?:[:.\\s](\\d{2}))?$")
        private const val MAX_HOUR = 23
        private const val MAX_MINUTE = 59

        /**
         * Тип триггера из ответа ИИ или роутера. «Отключение» проверяется раньше
         * «наушников»: строка HEADPHONES_DISCONNECTED содержит и то и другое, и раньше
         * правило «сняли наушники — пауза» записывалось как «надели — играть».
         */
        internal fun parseTrigger(raw: String): AutomationTriggerType {
            val trigger = raw.uppercase()
            return when {
                trigger.contains("TIME") || trigger.contains("ВРЕМ") || trigger.contains("РАСПИСАН") ->
                    AutomationTriggerType.TIME_SCHEDULE
                trigger.contains("DISCONNECT") || trigger.contains("ОТКЛЮЧ") || trigger.contains("СНЯ") ->
                    AutomationTriggerType.HEADPHONES_DISCONNECTED
                trigger.contains("HEADPHONE") || trigger.contains("НАУШНИК") -> AutomationTriggerType.HEADPHONES_CONNECTED
                trigger.contains("BATTERY") || trigger.contains("БАТАРЕ") -> AutomationTriggerType.BATTERY_LOW
                trigger.contains("WIFI") || trigger.contains("ВАЙФАЙ") -> AutomationTriggerType.WIFI_CONNECTED
                else -> AutomationTriggerType.HEADPHONES_CONNECTED
            }
        }

        /** «7:00», «7.00», «7», «07 30» → «07:00» / «07:30»; непонятное время → null. */
        internal fun normalizeTime(raw: String): String? {
            val match = CLOCK.matchEntire(raw.trim()) ?: return null
            val hour = match.groupValues[1].toInt()
            val minute = match.groupValues[2].ifEmpty { "0" }.toInt()
            if (hour > MAX_HOUR || minute > MAX_MINUTE) return null
            return hour.toString().padStart(2, '0') + ":" + minute.toString().padStart(2, '0')
        }
    }
}
