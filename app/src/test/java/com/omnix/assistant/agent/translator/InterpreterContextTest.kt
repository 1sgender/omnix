package com.omnix.assistant.agent.translator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InterpreterContextTest {

    @Test
    fun `utterance context names languages and keeps only recent lines`() {
        val lines = (1..9).map { "[en] line $it → [ru] строка $it" }

        val context = InterpreterContext.utterance("en", "ru", lines)

        assertTrue(context.startsWith("Source language: English. Target language: Russian."))
        assertFalse(context.contains("line 3 "))
        assertTrue(context.contains("- [en] line 4 → [ru] строка 4"))
        assertTrue(context.contains("- [en] line 9 → [ru] строка 9"))
        assertTrue(InterpreterContext.utterance("auto", "tk", emptyList()).contains("(start of conversation)"))
        assertTrue(InterpreterContext.utterance("auto", "tk", emptyList()).contains("Turkmen"))
    }

    @Test
    fun `fragment context asks to continue without repeating`() {
        val context = InterpreterContext.fragment("en", "ru", "We would like to")

        assertTrue(context.contains("«We would like to»"))
        assertTrue(context.contains("ONLY the new piece"))
    }

    @Test
    fun `clean strips wrapping quotes labels and markdown but keeps inner quotes`() {
        assertEquals("Сколько это стоит?", InterpreterContext.clean("  «Сколько это стоит?»  "))
        assertEquals("Добрый день", InterpreterContext.clean("Перевод: \"Добрый день\""))
        assertEquals("Очень важно", InterpreterContext.clean("**Очень важно**"))
        val inner = "\"Да\", — сказал он, — \"конечно\""
        assertEquals(inner, InterpreterContext.clean(inner))
    }
}
