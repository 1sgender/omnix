package com.omnix.assistant.agent.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class KnownPlacesTest {

    @Test
    fun `the city comes from what the person said about home`() {
        assertEquals("Мары", PlaceFromTalk.guess(listOf("привет", "у нас в Мары сегодня жарко", "включи музыку")))
        assertEquals("Ашхабад", PlaceFromTalk.guess(listOf("Я живу в Ашхабаде, работаю допоздна")))
    }

    @Test
    fun `weather questions count when they repeat, home words weigh more`() {
        assertNull(PlaceFromTalk.guess(listOf("какая погода в Стамбуле")))
        assertEquals("Ашхабад", PlaceFromTalk.guess(listOf("погода в Ашхабаде", "какая погода завтра в Ашхабаде?")))
        assertEquals(
            "Мары",
            PlaceFromTalk.guess(listOf("погода в Стамбуле", "нахожусь в Мары", "погода в Стамбуле"))
        )
    }

    @Test
    fun `the later of two equal cities wins`() {
        assertEquals("Дашогуз", PlaceFromTalk.guess(listOf("я сейчас в Мары", "мы сейчас в Дашогузе")))
        assertEquals("Мары", PlaceFromTalk.guess(listOf("у нас в Дашогузе снег", "у нас в Мары тепло")))
    }

    @Test
    fun `other words after the preposition and pasted texts are not cities`() {
        assertNull(PlaceFromTalk.guess(listOf("у нас в офисе холодно", "живу в мире иллюзий", "погода в выходные", "погода в выходные")))
        assertNull(PlaceFromTalk.guess(listOf("у нас в Мары " + "очень длинный чужой текст ".repeat(20))))
        assertNull(PlaceFromTalk.guess(emptyList()))
    }

    @Test
    fun `a country is not taken for a city`() {
        listOf("Туркменистан", "Туркменистане", "Türkmenistan", "Turkmenistan", "Турция", "Турции", "Россия").forEach {
            assertTrue(it, CountryNames.matches(it))
        }
        listOf("Ашхабад", "Мары", "Туркменабат", "Туркменбаши", "Стамбул", "Дубай").forEach {
            assertFalse(it, CountryNames.matches(it))
        }
    }

    @Test
    fun `the time zone names a city or nothing`() {
        assertEquals("Ashgabat", TimeZoneCity.of(ZoneId.of("Asia/Ashgabat")))
        assertEquals("New York", TimeZoneCity.of(ZoneId.of("America/New_York")))
        assertNull(TimeZoneCity.of(ZoneId.of("Etc/GMT-5")))
        assertNull(TimeZoneCity.of(ZoneId.of("UTC")))
        assertNull(TimeZoneCity.of(ZoneId.of("+05:00")))
    }
}
