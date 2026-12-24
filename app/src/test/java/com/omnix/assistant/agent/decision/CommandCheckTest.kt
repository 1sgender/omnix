package com.omnix.assistant.agent.decision

import com.omnix.assistant.agent.model.ToolCall
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Разбор ответа ИИ на вопрос «об этом ли действии просит человек?». */
class CommandCheckTest {

    private val alarm = ToolCall("productivity.alarm", buildJsonObject { put("hour", 7); put("label", "работа") })
    private val guess = CommandGuess.of(alarm)

    private fun parse(raw: String, guess: CommandGuess = this.guess, required: Set<String> = emptySet()) =
        CommandVerdict.parse(raw, guess, required)

    @Test
    fun `yes and no are read even inside a code fence`() {
        assertEquals(CommandVerdict.Confirmed, parse("{\"ok\":true}"))
        assertEquals(CommandVerdict.NotACommand, parse("```json\n{\"ok\": false}\n```"))
    }

    @Test
    fun `corrected arguments replace the guessed ones`() {
        val verdict = parse("""{"tool_calls":[{"tool":"productivity.alarm","arguments":{"hour":8,"label":"работа"}}]}""")

        assertEquals(
            buildJsonObject { put("hour", 8); put("label", "работа") },
            (verdict as CommandVerdict.Corrected).call.arguments
        )
    }

    @Test
    fun `a required argument the model forgot stays from the rules`() {
        val raw = """{"tool_calls":[{"tool":"productivity.alarm","arguments":{"label":"спорт"}}]}"""

        val call = (parse(raw, required = setOf("hour")) as CommandVerdict.Corrected).call

        assertEquals(buildJsonObject { put("hour", 7); put("label", "спорт") }, call.arguments)
    }

    @Test
    fun `the same call is a confirmation`() {
        assertEquals(
            CommandVerdict.Confirmed,
            parse("""{"tool_calls":[{"tool":"productivity.alarm","arguments":{"hour":7,"label":"работа"}}]}""")
        )
        assertEquals(CommandVerdict.Confirmed, parse("""{"tool_calls":[{"tool":"productivity.alarm","arguments":{}}]}"""))
    }

    @Test
    fun `another tool or several actions mean the rules misunderstood`() {
        assertEquals(CommandVerdict.NotACommand, parse("""{"tool_calls":[{"tool":"device.flashlight","arguments":{}}]}"""))
        val two = """{"tool":"productivity.alarm","arguments":{"hour":7}}"""
        assertEquals(CommandVerdict.NotACommand, parse("""{"tool_calls":[$two,$two]}"""))
    }

    @Test
    fun `unclear answers leave the command to the rules`() {
        for (raw in listOf("", "Да, конечно", "{", "{\"answer\":1}", "{\"tool_calls\":[]}")) {
            assertEquals(raw, CommandVerdict.NoAnswer, parse(raw))
        }
    }

    /** Команду компьютеру ИИ может только отклонить: подменить её он не вправе. */
    @Test
    fun `a guess without a call cannot be rewritten`() {
        val raw = """{"tool_calls":[{"tool":"pc.power","arguments":{"action":"shutdown"}}]}"""
        assertEquals(CommandVerdict.NoAnswer, parse(raw, CommandGuess("заблокировать компьютер")))
    }

    @Test
    fun `two silent checks pause the gate for five minutes`() {
        var now = 1_000L
        val gate = CommandCheckGate { now }

        gate.onSilence()
        assertTrue(gate.isOpen())
        gate.onAnswer()
        gate.onSilence()
        assertTrue("после ответа счёт начинается заново", gate.isOpen())
        gate.onSilence()
        assertFalse(gate.isOpen())
        now += 5 * 60_000L
        assertTrue(gate.isOpen())
    }
}
