package com.omnix.assistant.agent.memory.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Вопросы о себе с опечатками узнаются так же, как без них (17.12). */
class TypoFixTest {

    private fun kind(q: String) = MemoryIntentDetector.detect(q).kind

    @Test
    fun overviewWithTyposOfOwner() {
        assertEquals(MemoryIntentKind.OVERVIEW, kind("Что ты знаеш об о мне"))
        assertEquals(MemoryIntentKind.OVERVIEW, kind("что ты зноешь обо мне"))
        assertEquals(MemoryIntentKind.OVERVIEW, kind("что ты знашеь обо мне"))
        assertEquals(MemoryIntentKind.OVERVIEW, kind("что ты обо мне знаешь"))
        assertEquals(MemoryIntentKind.OVERVIEW, kind("раскажи обо мне"))
    }

    @Test
    fun selfFactWithTypo() {
        assertEquals(MemoryIntentKind.SELF_FACT, kind("как меня зовт"))
        assertEquals(MemoryIntentKind.SELF_FACT, kind("кем я роботаю"))
    }

    @Test
    fun generalQuestionsStayGeneral() {
        assertNotEquals(MemoryIntentKind.OVERVIEW, kind("что ты знаешь о космосе"))
        assertEquals(MemoryIntentKind.NONE, kind("какая погода в Лондоне"))
    }

    @Test
    fun shortWordsUntouched() {
        assertEquals("что мне", TypoFix.apply("что мне"))
        assertEquals("обо мне", TypoFix.apply("об о мне"))
    }
}
