package com.omnix.assistant.agent.tools.productivity

import android.content.Context
import com.omnix.assistant.R
import com.omnix.assistant.agent.automation.ScenarioVoiceCommand
import com.omnix.assistant.agent.automation.Scenarios
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/** Сценарии из чата и голосом: назвать, включить, выключить. Создаёт их [CreateAutomationTool]. */
@Singleton
class ScenariosTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scenarios: Scenarios
) : OmniTool {

    override val toolId: String = ScenarioVoiceCommand.TOOL_ID
    override val description: String =
        "Сценарии на телефоне («когда подключу наушники — включи музыку», их же зовут протоколами): " +
            "list — какие есть и включены ли; on — включить; off — выключить"
    override val category: ToolCategory = ToolCategory.PRODUCTIVITY
    override val riskLevel: ToolRisk = ToolRisk.LOW

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(ScenarioVoiceCommand.ARG_ACTION) {
                put("type", "string")
                put("description", "list (назвать все), on (включить) или off (выключить)")
            }
            putJsonObject(ScenarioVoiceCommand.ARG_ABOUT) {
                put("type", "string")
                put("description", "Для on и off: какой сценарий, словами человека")
            }
            putJsonObject(ScenarioVoiceCommand.ARG_ALL) {
                put("type", "boolean")
                put("description", "true — выключить все сразу")
            }
        }
        put("required", buildJsonArray { add(ScenarioVoiceCommand.ARG_ACTION) })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val action = arguments.text(ScenarioVoiceCommand.ARG_ACTION)
        val all = scenarios.all()
        return when {
            all.isEmpty() -> reply(context.getString(R.string.omnix_voice_automations_empty))
            action == ScenarioVoiceCommand.ACTION_LIST -> reply(list(all))
            action == ScenarioVoiceCommand.ACTION_OFF && arguments[ScenarioVoiceCommand.ARG_ALL]?.jsonPrimitive?.booleanOrNull == true -> {
                all.filter { it.enabled }.forEach { scenarios.setEnabled(it.ruleId, false) }
                reply(context.getString(R.string.omnix_scenario_all_off))
            }
            action == ScenarioVoiceCommand.ACTION_ON || action == ScenarioVoiceCommand.ACTION_OFF ->
                switch(all, arguments.text(ScenarioVoiceCommand.ARG_ABOUT), on = action == ScenarioVoiceCommand.ACTION_ON)
            else -> ToolExecutionResult.failure("Не указано, что сделать со сценарием", "MISSING_PARAM")
        }
    }

    private suspend fun switch(all: List<Scenarios.Item>, about: String, on: Boolean): ToolExecutionResult {
        val named = all.filter { it.isAbout(ScenarioVoiceCommand.withoutNoun(about)) }
        // Выключают то, что включено: из двух похожих речь о нём.
        val found = named.filter { it.enabled != on }.ifEmpty { named }
        val target = found.singleOrNull() ?: return reply(context.whichScenario(found, all))
        scenarios.setEnabled(target.ruleId, on)
        return reply(context.getString(if (on) R.string.omnix_scenario_on else R.string.omnix_scenario_off, target.text))
    }

    private fun list(all: List<Scenarios.Item>): String {
        val (on, off) = all.partition { it.enabled }
        return listOfNotNull(
            on.takeIf { it.isNotEmpty() }?.let { context.getString(R.string.omnix_scenario_list_on, it.texts()) },
            off.takeIf { it.isNotEmpty() }?.let { context.getString(R.string.omnix_scenario_list_off, it.texts()) }
        ).joinToString(". ")
    }
}

/** Удаляет один сценарий (с подтверждением: категория DELETE). */
@Singleton
class ScenarioDeleteTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scenarios: Scenarios
) : OmniTool {

    override val toolId: String = ScenarioVoiceCommand.DELETE_TOOL_ID
    override val description: String = "Удаляет сценарий (протокол) насовсем"
    override val category: ToolCategory = ToolCategory.PRODUCTIVITY
    override val riskLevel: ToolRisk = ToolRisk.CONFIRMATION_REQUIRED

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(ScenarioVoiceCommand.ARG_TARGET) {
                put("type", "string")
                put("description", "Какой сценарий, словами человека: «сценарий про музыку»")
            }
        }
        put("required", buildJsonArray { add(ScenarioVoiceCommand.ARG_TARGET) })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val all = scenarios.all()
        if (all.isEmpty()) return reply(context.getString(R.string.omnix_voice_automations_empty))
        val about = ScenarioVoiceCommand.withoutNoun(arguments.text(ScenarioVoiceCommand.ARG_TARGET))
        val found = all.filter { it.isAbout(about) }
        val target = found.singleOrNull() ?: return reply(context.whichScenario(found, all))
        scenarios.delete(target.ruleId)
        return reply(context.getString(R.string.omnix_scenario_deleted, target.text))
    }
}

/** Подходит несколько или ни одного — называем, какие есть, и не угадываем. */
private fun Context.whichScenario(found: List<Scenarios.Item>, all: List<Scenarios.Item>): String =
    if (found.isEmpty()) getString(R.string.omnix_scenario_not_found, all.texts()) else getString(R.string.omnix_scenario_which, found.texts())

private fun List<Scenarios.Item>.texts(): String = joinToString("; ") { it.text }

private fun JsonObject.text(key: String): String = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()

/** Итог озвучивается с точкой в конце (ExecutionDecisionEngine): свою убираем. */
private fun reply(text: String) = ToolExecutionResult.success(text.trim().trimEnd('.'))
