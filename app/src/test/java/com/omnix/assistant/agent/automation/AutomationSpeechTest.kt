package com.omnix.assistant.agent.automation

import com.omnix.assistant.agent.automation.engine.AutomationSpeech
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.model.ToolExecutionResult
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationSpeechTest {

    private val info = setOf("intelligence.weather", "system.time", "productivity.ear_briefing")
    private val speech = AutomationSpeech { it.toolId in info }

    private fun call(id: String) = ToolCall(id, buildJsonObject { })
    private fun ok(text: String) = ToolExecutionResult.success(text)
    private fun failed(text: String) = ToolExecutionResult.failure(text, "ERROR")

    /** 23.12, 07:00: из-за одной погоды не прозвучало ничего. */
    @Test
    fun `failed weather does not cancel the rest and is named`() {
        val calls = listOf(call("intelligence.weather"), call("system.time"))
        val results = listOf(failed("Погода не загрузилась: нет связи"), ok("Сейчас 07:00"))

        assertTrue(speech.completed(calls, results))
        assertEquals("Доброе утро. Погода не загрузилась: нет связи. Сейчас 07:00.", speech.text("Доброе утро.", calls, results))
    }

    @Test
    fun `a failed action or nothing done is still a failure`() {
        val mixed = listOf(call("device.volume"), call("system.time"))
        assertFalse(speech.completed(mixed, listOf(failed("Нет доступа"), ok("Сейчас 07:00"))))
        assertFalse(speech.completed(mixed, listOf(failed("Нет доступа"))))
        assertFalse(speech.completed(listOf(call("intelligence.weather")), listOf(failed("Нет связи"))))
    }

    @Test
    fun `opening the calendar is not announced next to the briefing`() {
        val calls = listOf(call("device.open_app"), call("productivity.ear_briefing"))
        val results = listOf(ok("Открываю Календарь"), ok("Доброе утро. Я готов к работе."))

        assertEquals("Доброе утро. Я готов к работе.", speech.text("", calls, results))
        assertEquals("Открываю Календарь.", speech.text("", calls.take(1), results.take(1)))
    }
}
