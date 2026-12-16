package com.omnix.assistant.agent.fast

import org.junit.Assert.assertEquals
import org.junit.Test

class CommandFuzzyTest {

    @Test
    fun `typos in command words are fixed`() {
        assertEquals("какие важные смс пришли", CommandFuzzy.correct("какие важрые смс пришли"))
        assertEquals("прочитай сообщения", CommandFuzzy.correct("прочитй сообщения"))
        assertEquals("что нового в телеграме", CommandFuzzy.correct("что новго в телеграмме"))
    }

    @Test
    fun `real words close to commands stay`() {
        listOf(
            "напиши маме почти дома", "мама позвонила", "мы прошли", "я позвонил", "что такое тоже",
            // Бенчмарк 16.12: настоящие слова рядом с командами телефона.
            "установи громкость 50 процентов", "составь подробный план", "предложи улучшения",
            "запомни мой пароль", "постав таймер на 10 мин"
        )
            .forEach { assertEquals(it, CommandFuzzy.correct(it)) }
    }

    @Test
    fun `leading particles are not part of the command`() {
        assertEquals("включи музыку", CommandText.normalize("А включи музыку"))
        assertEquals("что по почте", CommandText.normalize("ну что по почте"))
        assertEquals("позвони маме", CommandText.normalize("слушай, позвони маме"))
    }
}
