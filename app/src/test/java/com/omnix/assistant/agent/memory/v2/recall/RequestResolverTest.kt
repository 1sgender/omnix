package com.omnix.assistant.agent.memory.v2.recall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestResolverTest {
    private val said = listOf(
        SaidTurn(1, 1, 1, "Работаю бухгалтером в Hiňlen, зарплата 14 тысяч"),
        SaidTurn(2, 1, 2, "Понял: вы бухгалтер в Hiňlen", byUser = false),
        SaidTurn(3, 1, 3, "Забудь, где я работаю")
    )
    private val lines = said.mapIndexed { i, turn -> RequestResolver.Line(i + 1, turn) }

    private fun parse(reply: String) = RequestResolver.parse(reply, lines, emptyList())

    @Test
    fun `hides the named words in every line even when the number is wrong`() {
        val resolved = parse("""Вот: {"kind":"forget","scope":"parts","lines":[{"n":7,"hide":["Hiňlen"]}]}""")!!
        assertEquals(listOf(1L to "Hiňlen", 2L to "Hiňlen"), resolved.hide)
        assertEquals(listOf("Hiňlen"), resolved.values)
    }

    @Test
    fun `invented words hide nothing`() {
        val resolved = parse("""{"kind":"forget","scope":"parts","lines":[{"n":1,"hide":["Центральный банк"]}]}""")!!
        assertTrue(resolved.hide.isEmpty())
        assertEquals(listOf("Центральный банк"), resolved.missed)
    }

    @Test
    fun `words may come as one string and a broken answer is no answer`() {
        assertEquals(listOf(1L to "14 тысяч"), parse("""{"kind":"hold","scope":"parts","lines":[{"n":1,"hide":"14 тысяч"}]}""")!!.hide)
        listOf("", "не понял", "{", """{"kind":"dance"}""", "[1,2]").forEach { assertNull(it, parse(it)) }
        assertNull(parse("""{"kind":"none"}""")!!.kind)
    }

    @Test
    fun `answer cut in the middle keeps the finished lines`() {
        val whole = """{"kind":"forget","scope":"parts","lines":[{"n":1,"hide":["Hiňlen"]},{"n":1,"hide":["14 тысяч"]}"""
        assertEquals(listOf("Hiňlen", "14 тысяч"), parse("$whole,{\"n\":2,\"hide\":[\"бухга")!!.values)
        assertEquals(listOf("Hiňlen", "14 тысяч"), parse("$whole,{\"n\":2")!!.values)
    }

    @Test
    fun `a line about nothing but the subject is hidden whole`() {
        assertEquals(listOf(1L to ""), parse("""{"kind":"hold","scope":"parts","lines":[{"n":1,"hide":["*"]},{"n":3,"hide":["*"]},{"n":2,"hide":["[…]"]}]}""")!!.hide)
    }

    @Test
    fun `whole messages`() {
        assertEquals(listOf(3L to ""), parse("""{"kind":"do_not_keep","scope":"current_message"}""")!!.hide)
        assertEquals(listOf(1L to ""), parse("""{"kind":"forget","scope":"previous_message"}""")!!.hide)
    }

    @Test
    fun `prompt always fits into one server request`() {
        val long = (1L..80L).map { SaidTurn(it, 1, it, "Строка $it " + "слово ".repeat(200)) }
        val ask = MemoryAsk.of(SaidTurn(99, 1, 99, "Забудь про слово. " + "ещё ".repeat(900)))!!
        val found = SaidIndex(long).search("слово")
        val prompt = RequestResolver.prompt(ask.wording, RequestResolver.lines(ask.turn, long, found), emptyList())
        assertTrue("${prompt.length}", prompt.length <= 8_000)
    }
}
