package com.omnix.assistant.agent.tools.accessibility.screen

import com.omnix.assistant.agent.capability.DangerLevel
import com.omnix.assistant.agent.capability.DeviceCapability
import com.omnix.assistant.agent.capability.OmniCapability
import com.omnix.assistant.agent.capability.ToolCapabilityContract
import com.omnix.assistant.agent.core.CapabilityAwareTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.tools.accessibility.UiClickTool
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Несколько действий в чужом приложении одной командой: «открой ютуб, найди смешных котов и включи первое».
 *
 * ИИ отдаёт все шаги сразу, экран видит только телефон. Подтверждение на отправку, удаление и деньги
 * требует политика ([com.omnix.assistant.agent.policy.ActionPolicyEngine]) по [ScreenRisk].
 */
@Singleton
class ScreenStepsTool @Inject constructor(private val hands: ScreenHands) : CapabilityAwareTool {

    override val toolId: String = TOOL_ID
    override val description: String =
        "Делает несколько действий подряд в любом приложении: открывает, ищет, нажимает кнопки по надписям, вводит текст, " +
            "листает, открывает пункт списка. Экран ты не видишь, поэтому отдай все шаги сразу: " +
            "{\"steps\":[{\"open\":\"YouTube\",\"search\":\"смешные коты\"},{\"pick\":1}]}. " +
            "Не для сообщений и звонков: для них есть свои инструменты"
    override val category: ToolCategory = ToolCategory.DEVICE
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = true
    override val mayDiscloseUserContentExternally: Boolean = true
    override val requiresForeground: Boolean = true
    override val executionTimeoutMs: Long = TIMEOUT_MS

    override val capabilityContract = ToolCapabilityContract(
        capabilities = setOf(DeviceCapability.USE_ACCESSIBILITY_SERVICE),
        dangerLevel = DangerLevel.MEDIUM
    )
    override val capability: OmniCapability = OmniCapability.Accessibility

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("steps") {
                put("type", "array")
                put(
                    "description",
                    "Шаги по порядку, не больше ${ScreenStep.MAX_STEPS}. Каждый — один из: " +
                        "{\"open\":\"YouTube\",\"search\":\"что найти\"} — search, только если просят искать; {\"tap\":[\"Поиск\",\"Search\"]} — надпись кнопки на нескольких языках; " +
                        "{\"type\":\"смешные коты\",\"into\":[\"Поиск\",\"Search\"]}; {\"enter\":true} — ввод на клавиатуре; " +
                        "{\"pick\":1} — какой по счёту пункт списка открыть; {\"scroll\":\"down\"}; {\"back\":true}; {\"home\":true}"
                )
                putJsonObject("items") { put("type", "object") }
            }
        }
        put("required", buildJsonArray { add("steps") })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val steps = ScreenStep.parse(arguments["steps"])
            ?: return ToolExecutionResult.failure("Не понял, что нажать. Назовите приложение и что в нём найти, например: «открой YouTube и найди рецепт плова».", "INVALID_STEPS")
        return hands.run(steps)
    }

    companion object {
        const val TOOL_ID = "accessibility.screen_steps"

        /** Шаги, которые выполнит вызов [call]; null — это не действие на экране или шаги непонятны. */
        fun stepsOf(call: ToolCall): List<ScreenStep>? = when (call.toolId) {
            TOOL_ID -> ScreenStep.parse(call.arguments["steps"])
            UiClickTool.TOOL_ID -> UiClickTool.stepOf(call.arguments)?.let(::listOf)
            else -> null
        }

        /** Дольше чужое приложение не ждём: человек уже сделал бы сам. */
        private const val TIMEOUT_MS = 30_000L
    }
}
