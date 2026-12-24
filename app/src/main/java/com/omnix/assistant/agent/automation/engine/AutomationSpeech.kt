package com.omnix.assistant.agent.automation.engine

import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.model.ToolExecutionResult

/**
 * Выполнен ли протокол и что сказать после него.
 *
 * @param isInfo действие только сообщает (погода, время, брифинг) и ничего не меняет: его сбой
 *        не отменяет остальное — 23.12 утренний протокол молчал целиком из-за одной погоды.
 */
class AutomationSpeech(val isInfo: (ToolCall) -> Boolean) {

    fun completed(calls: List<ToolCall>, results: List<ToolExecutionResult>): Boolean =
        results.size == calls.size && results.any { it.isSuccess } &&
            calls.zip(results).all { (call, result) -> result.isSuccess || isInfo(call) }

    /**
     * Ответы-сведения звучат всегда: раньше фраза «Автоматизация выполнена» заменяла саму погоду.
     * Сведение, которого узнать не вышло, тоже звучит — своей причиной.
     */
    fun text(custom: String, calls: List<ToolCall>, results: List<ToolExecutionResult>): String {
        val steps = calls.zip(results)
        val info = steps.filter { isInfo(it.first) }
        val heard = when {
            custom.isNotBlank() -> info
            // «Открываю Календарь» рядом с брифингом лишнее: экран и так открылся.
            info.isNotEmpty() -> steps.filter { it.first.toolId != OPEN_APP }
            else -> steps
        }
        return (listOf(custom) + heard.map { it.second.summary })
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ") { if (it.last() in SENTENCE_END) it else "$it." }
    }

    private companion object {
        const val OPEN_APP = "device.open_app"
        const val SENTENCE_END = ".!?…"
    }
}
