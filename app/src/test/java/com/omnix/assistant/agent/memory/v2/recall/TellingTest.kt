package com.omnix.assistant.agent.memory.v2.recall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TellingTest {
    @Test
    fun `what the person told stands above what they asked for`() {
        val told = listOf("Моя сестра живёт в Мары", "У меня аллергия на орехи.", "I pay 5,000 a month for a small flat", "Meniň doganym Stambulda okaýar", "We live in Seoul.")
        val asked = listOf(
            "Составь письмо о моей зарплате", "Где живёт моя сестра?", "Please draft a note about my flat", "Can you compare the two schools",
            "Then suggest the smallest mix of my visits.", "Омни, включи фонарик", "Doganyma jaň et"
        )
        val lowest = told.minOf { Telling.weight(it) }
        asked.forEach { assertTrue(it, Telling.weight(it) < lowest) }
    }

    @Test
    fun `a fact inside a request is not lost`() {
        assertTrue(Telling.weight("Я живу в Мары. Какая завтра погода?") > 1f)
        assertEquals(1f, Telling.weight("Поставь будильник на 7:30"), 0f)
        assertEquals(1f, Telling.weight("Белая тойота камри"), 0f)
    }

    @Test
    fun `answer comes before the same question asked earlier`() {
        val index = SaidIndex(listOf(
            SaidTurn(1, 1, 1, "Зарплату мне дают пятого числа"),
            SaidTurn(2, 2, 2, "Когда мне дают зарплату?"),
            SaidTurn(3, 3, 3, "Составь письмо про зарплату")
        ))
        assertEquals(1L, index.search("когда мне дают зарплату").first().segment.turn.id)
    }
}
