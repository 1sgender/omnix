package com.omnix.assistant.agent.memory.v2.recall

import org.junit.Assert.assertEquals
import org.junit.Test

class SameWordsTest {

    @Test
    fun `the same fact is found in other wording`() {
        assertEquals(
            listOf("40 minutes each way"),
            SameWords.find("Reaching my mother takes about 40 minutes each way, so plan for it.", "approximately 40 minutes each way")
        )
        assertEquals(
            listOf("18 000 манат в месяц"),
            SameWords.find("Получаю 18 000 манат в месяц, хватает.", "18 000 манат в месяц")
        )
        assertEquals(listOf("улице Гёроглы 12"), SameWords.find("Живу на улице Гёроглы 12, второй этаж", "улица Гёроглы 12"))
    }

    @Test
    fun `another number is another fact`() {
        assertEquals(emptyList<String>(), SameWords.find("My commute takes 60 minutes each way.", "40 minutes each way"))
        assertEquals(emptyList<String>(), SameWords.find("У меня опыт 12 лет", "8 лет"))
        assertEquals(listOf("8 лет"), SameWords.find("Стаж у меня 8 лет.", "8 лет"))
    }

    @Test
    fun `every repeat in the text is found and nothing between them`() {
        assertEquals(
            listOf("Leeds"),
            SameWords.find("I moved to Leeds. Leeds is fine.", "Leeds")
        )
        assertEquals(
            listOf("six to nine months", "nine to six months"),
            SameWords.find("The course takes six to nine months. Not nine to six months, of course.", "six to nine months")
        )
        assertEquals(emptyList<String>(), SameWords.find("", "x"))
        assertEquals(emptyList<String>(), SameWords.find("text", ""))
    }
}
