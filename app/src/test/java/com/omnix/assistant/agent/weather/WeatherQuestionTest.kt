package com.omnix.assistant.agent.weather

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** Alcatel, 23.12: «Какая погода завтра в Ашхабаде?» → «назовите город». */
class WeatherQuestionTest {

    private val wednesday = LocalDate.of(2026, 12, 23)

    private fun ask(text: String) = WeatherQuestion.parse(text, wednesday).let { it.place to it.daysAhead }

    @Test
    fun `the place is found wherever it stands`() {
        assertEquals("ашхабаде" to 1, ask("Какая погода завтра в Ашхабаде?"))
        assertEquals("ашхабаде" to 1, ask("какая погода в ашхабаде завтра"))
        assertEquals("мары" to 0, ask("погода в Мары"))
        assertEquals("ашхабаде" to 2, ask("а в Ашхабаде послезавтра какая будет погода"))
        assertEquals("нью-йорке" to 0, ask("погода в Нью-Йорке"))
        assertEquals("london" to 1, ask("weather in London tomorrow"))
        assertEquals("мары" to 1, ask("будет ли дождь завтра в Мары"))
    }

    @Test
    fun `a day or a time is not a place`() {
        assertEquals("мары" to 3, ask("погода в субботу в Мары"))
        assertEquals(null to 3, ask("погода на выходные"))
        assertEquals(null to 5, ask("какая погода будет в понедельник"))
        assertEquals(null to 0, ask("какая погода в среду"))
        assertEquals(null to 0, ask("какая погода в городе"))
        assertEquals(null to 1, ask("погода завтра в обед"))
        assertEquals(null to 0, ask("посмотри в интернете погоду"))
        assertEquals(null to 0, ask("что в новостях про погоду"))
        assertEquals("душанбе" to 1, ask("завтра в Душанбе какая погода"))
    }

    @Test
    fun `another sentence does not give a place`() {
        assertEquals(null to 0, ask("погода хорошая, пойду в магазин"))
        assertEquals(null to 0, ask("какая погода"))
        assertEquals(null to 0, ask(""))
    }
}
