package com.omnix.assistant.agent.memory.extractor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Экран «Приватность» владельца (2026-10-21) показал имя «Как меня зовут»:
 * вопрос записывался как факт. Вопросы — не факты о пользователе.
 */
class AutonomousMemoryExtractorQuestionTest {

    private val extractor = AutonomousMemoryExtractor()

    @Test
    fun `a question is never remembered as a fact`() {
        listOf(
            "как меня зовут?",
            "Как меня зовут",
            "какое моё имя?",
            "скажи, как меня зовут",
            "где я живу?"
        ).forEach { question ->
            assertNull(question, extractor.extractFromTurn(question))
        }
    }

    @Test
    fun `a stated name is still remembered`() {
        val memory = extractor.extractFromTurn("меня зовут Сердар")

        assertTrue(memory?.shouldRemember == true)
        assertEquals("user.name", memory?.key)
        assertEquals("Сердар", memory?.value)
    }

    @Test
    fun `only the name itself is remembered, not the rest of the phrase`() {
        mapOf(
            "Меня зовут Аман, я из Ашхабада" to "Аман",
            "Кстати, меня зовут Аман" to "Аман",
            "меня зовут аман я из Ашхабада" to "Аман",
            "Моё имя Огулгерек." to "Огулгерек",
            "зови меня Сердар" to "Сердар"
        ).forEach { (phrase, expected) ->
            val memory = extractor.extractFromTurn(phrase)
            assertEquals(phrase, "user.name", memory?.key)
            assertEquals(phrase, expected, memory?.value)
        }
    }

    @Test
    fun `family names stop at punctuation`() {
        val memory = extractor.extractFromTurn("Кстати, маму зовут Айна, она врач")

        assertEquals("family.mother", memory?.key)
        assertEquals("Айна", memory?.value)
    }

    @Test
    fun `a bought loaf of bread is not a fact about the user`() {
        assertNull(extractor.extractFromTurn("Я купил хлеб"))
        assertNull(extractor.extractFromTurn("я купил билеты на концерт"))
    }

    @Test
    fun `a car is remembered but not forced into every answer`() {
        val memory = extractor.extractFromTurn("Я хочу купить BMW X5.")

        assertEquals("user.car", memory?.key)
        assertEquals("BMW X5", memory?.value)
        assertTrue(memory!!.importance < 0.85f)
    }

    @Test
    fun `city is cut at the first comma`() {
        val memory = extractor.extractFromTurn("Кстати, я живу в Мары, у меня двое детей")

        assertEquals("user.city", memory?.key)
        assertEquals("Мары", memory?.value)
    }

    @Test
    fun `forget commands still work`() {
        val memory = extractor.extractFromTurn("забудь, что я живу в Ашхабаде")

        assertEquals("DELETE_FORGET", memory?.governanceAction)
    }
}
