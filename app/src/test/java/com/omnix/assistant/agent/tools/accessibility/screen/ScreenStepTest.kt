package com.omnix.assistant.agent.tools.accessibility.screen

import com.omnix.assistant.agent.model.ToolCall
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenStepTest {

    private fun parse(text: String) = ScreenStep.parse(Json.parseToJsonElement(text))

    @Test
    fun `every kind of step is read`() {
        assertEquals(
            listOf(
                ScreenStep.Open("YouTube", "коты"), ScreenStep.Tap(listOf("Поиск", "Search")), ScreenStep.Type("коты", listOf("Поиск")),
                ScreenStep.Submit, ScreenStep.Pick(2), ScreenStep.Scroll(down = true, times = 3), ScreenStep.Back, ScreenStep.Home
            ),
            parse(
                """[{"open":"YouTube","search":"коты"},{"tap":["Поиск","Search"]},{"type":"коты","into":"Поиск"},{"enter":true},
                   {"pick":2},{"scroll":"down","times":3},{"back":true},{"home":true}]"""
            )
        )
    }

    @Test
    fun `list sent as a string is read too`() {
        assertEquals(listOf(ScreenStep.Tap(listOf("Далее"))), ScreenStep.parse(JsonPrimitive("""[{"tap":"Далее"}]""")))
    }

    @Test
    fun `half understood request is not started`() {
        assertNull(parse("""[{"open":"YouTube"},{"dance":true}]"""))
        assertNull(parse("""[{"tap":""}]"""))
        assertNull(parse("""[{"pick":0}]"""))
        assertNull(parse("[]"))
        assertNull(parse((1..ScreenStep.MAX_STEPS + 1).joinToString(",", "[", "]") { """{"back":true}""" }))
        assertNull(ScreenStep.parse(null))
    }

    @Test
    fun `steps of a call for the policy`() {
        val click = ToolCall("accessibility.ui_click", buildJsonObject { put("target_text", JsonPrimitive("Удалить")) })
        assertEquals(listOf(ScreenStep.Tap(listOf("Удалить"))), ScreenStepsTool.stepsOf(click))
        assertNull(ScreenStepsTool.stepsOf(ToolCall("device.flashlight", buildJsonObject { })))
    }

    @Test
    fun `answer is short and never repeats the typed text`() {
        assertEquals("Нажал «Далее».", ScreenWords.done(listOf(ScreenStep.Tap(listOf("Далее", "Next")))))
        assertEquals("Ввёл текст, нажал ввод.", ScreenWords.done(listOf(ScreenStep.Type("секрет"), ScreenStep.Submit)))
        assertEquals("Готово.", ScreenWords.done(List(3) { ScreenStep.Back }))
    }
}
