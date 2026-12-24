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
    fun `a neighbour fact in the same sentence stays`() {
        assertEquals(
            listOf("give my parents 1,500"),
            SameWords.find("I pay 4,200 MAD per month for a small rented apartment and give my parents 1,500.", "give my parents 1,500 MAD per month")
        )
        assertEquals(
            listOf("850,000 for rear bumper replacement"),
            SameWords.find("They asked ₩850,000 for rear bumper replacement. The other driver estimates ₩1,100,000 for the front.", "₩850,000 for rear bumper replacement")
        )
        assertEquals(emptyList<String>(), SameWords.find("I moved this year, and last three jobs were in Oslo", "three years"))
        assertEquals(listOf("отдаю родителям 1500 манат"), SameWords.find("Плачу за квартиру 3 000, отдаю родителям 1500 манат", "родителям отдаю 1 500 манат в месяц"))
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
