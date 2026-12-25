package com.omnix.assistant.agent.tools.accessibility

import com.omnix.assistant.agent.capability.DangerLevel
import com.omnix.assistant.agent.capability.DeviceCapability
import com.omnix.assistant.agent.capability.OmniCapability
import com.omnix.assistant.agent.capability.ToolCapabilityContract
import com.omnix.assistant.agent.core.CapabilityAwareTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenHands
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStep
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/** Одно нажатие на экране: «нажми на войти», «листай вниз», «назад». */
@Singleton
class UiClickTool @Inject constructor(private val hands: ScreenHands) : CapabilityAwareTool {

    override val toolId: String = TOOL_ID
    override val description: String =
        "Одно действие на текущем экране: нажать кнопку по надписи, пролистать, вернуться назад, выйти на главный экран"
    override val category: ToolCategory = ToolCategory.DEVICE
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = true
    override val requiresForeground: Boolean = true
    override val executionTimeoutMs: Long = 10_000L

    override val capabilityContract = ToolCapabilityContract(
        capabilities = setOf(DeviceCapability.USE_ACCESSIBILITY_SERVICE),
        dangerLevel = DangerLevel.LOW
    )
    override val capability: OmniCapability = OmniCapability.Accessibility

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") {
                put("type", "string")
                put("description", "click, scroll_down, scroll_up, back, home или recents")
            }
            putJsonObject("target_text") {
                put("type", "string")
                put("description", "Для click — надпись на кнопке, например «Далее»")
            }
        }
        put("required", buildJsonArray { add("action") })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val step = stepOf(arguments) ?: return ToolExecutionResult.failure("Не понял, что нажать.", "MISSING_TARGET_TEXT")
        return hands.run(listOf(step))
    }

    companion object {
        const val TOOL_ID = "accessibility.ui_click"

        /** null — действие неизвестно или не сказано, на что нажать. */
        fun stepOf(arguments: JsonObject): ScreenStep? {
            fun text(name: String) = (arguments[name] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            return when (text("action").lowercase()) {
                "", "click" -> text("target_text").takeIf { it.isNotEmpty() }?.let { ScreenStep.Tap(listOf(it)) }
                "scroll_down" -> ScreenStep.Scroll(down = true)
                "scroll_up" -> ScreenStep.Scroll(down = false)
                "back" -> ScreenStep.Back
                "home" -> ScreenStep.Home
                "recents" -> ScreenStep.Recents
                else -> null
            }
        }
    }
}
