package com.omnix.assistant.agent.localai

import org.junit.Assert.assertEquals
import org.junit.Test

/** Сырые токены словаря не должны попадать в чат и в голос. */
class ModelTextCleanerTest {

    @Test
    fun `space mark and emoji bytes become text`() {
        // Ответ со скриншота владельца 22.12.
        assertEquals("Привет, Slide! \uD83D\uDE0A", ModelTextCleaner.clean("Привет, Slide!\u0120\u00F0\u0141\u013A\u012C"))
    }

    @Test
    fun `new line mark becomes a new line`() {
        assertEquals("Раз\nДва", ModelTextCleaner.clean("Раз\u010AДва"))
    }

    @Test
    fun `broken bytes are dropped, the rest stays`() {
        assertEquals("Готово ", ModelTextCleaner.clean("Готово\u0120\u00F0\u0141"))
    }

    @Test
    fun `ordinary words of the app languages are not touched`() {
        listOf(
            "Привет! Как дела?",
            "Salam, ýagdaýlaryň nähili? Bu gün çaý içdik, gözel ýagyş ýagdy.",
            "Günaydın! Bugün hava çok güzel, ağaçlar yeşil, ışık parlıyor.",
            "Сәлем, қалың қалай? «Тамаша» — 25°",
            "Oʻzbekcha: bugʻdoy, choʻl"
        ).forEach { assertEquals(it, ModelTextCleaner.clean(it)) }
    }

    @Test
    fun `turkmen letter right after a mark survives`() {
        assertEquals("Men çaý içdim", ModelTextCleaner.clean("Men\u0120çaý içdim"))
    }
}
