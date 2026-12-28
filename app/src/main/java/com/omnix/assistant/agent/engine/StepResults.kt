package com.omnix.assistant.agent.engine

import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.planner.ExecutionPlan
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Что нашли прошлые шаги просьбы. Облако составляет все шаги сразу и ответа телефона не видит, поэтому
 * ссылается на него: «$1.number» — номер, который найдёт первый шаг. Подставляет сам телефон.
 */
internal class StepResults(plan: ExecutionPlan) {

    private val positions = plan.steps.withIndex().associate { (index, step) -> step.toolCall.callId to index + 1 }
    private val found = HashMap<Int, JsonObject>()

    fun keep(call: ToolCall, data: JsonObject?) {
        val position = positions[call.callId] ?: return
        if (data != null) found[position] = data
    }

    /** Вызов с подставленными значениями; null — шаг ссылается на то, чего телефон не нашёл. */
    fun fill(call: ToolCall): ToolCall? {
        if (call.arguments.values.none { it is JsonPrimitive && it.isString && REFERENCE.containsMatchIn(it.content) }) return call
        val filled = call.arguments.mapValues { (_, value) ->
            if (value !is JsonPrimitive || !value.isString) return@mapValues value
            var known = true
            val text = REFERENCE.replace(value.content) { match ->
                val field = found[match.groupValues[1].toInt()]?.get(match.groupValues[2]) as? JsonPrimitive
                field?.contentOrNull?.takeIf { it.isNotBlank() } ?: "".also { known = false }
            }
            if (!known) return null
            JsonPrimitive(text)
        }
        return call.copy(arguments = JsonObject(filled))
    }

    companion object {
        const val NOT_FOUND = "Не нашёл в телефоне то, что нужно для этого шага."
        private val REFERENCE = Regex("\\$(\\d{1,2})\\.([a-z_]+)")
    }
}
