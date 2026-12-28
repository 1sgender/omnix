package com.omnix.assistant.agent.tools.productivity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class CalendarSpeechTest {

    private val zone = ZoneId.of("Asia/Ashgabat")
    private val monday = LocalDate.of(2026, 12, 28)

    private fun period(words: String) = CalendarPeriod.parse(words, monday)!!

    private fun at(date: LocalDate, hour: Int, title: String) = LocalDateTime.of(date, java.time.LocalTime.of(hour, 0))
        .atZone(zone).toInstant().toEpochMilli().let { CalendarEntry(title, it, it + 3_600_000, allDay = false) }

    private fun allDay(date: LocalDate, title: String): CalendarEntry {
        val start = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return CalendarEntry(title, start, start + 86_400_000, allDay = true)
    }

    @Test
    fun `days are understood in words`() {
        assertEquals(monday, period("").from)
        assertEquals(monday.plusDays(1), period("завтра").from)
        assertEquals("послезавтра не должно стать завтра", monday.plusDays(2), period("послезавтра").from)
        assertEquals(monday.plusDays(7), period("на этой неделе").until)
        assertEquals(LocalDate.of(2027, 1, 4), period("на следующей неделе").from)
        assertEquals(LocalDate.of(2027, 1, 1), period("в пятницу").from)
        assertEquals(LocalDate.of(2026, 12, 31), period("2026-12-31").from)
        assertNull(CalendarPeriod.parse("когда рак свистнет", monday))
        assertNull(CalendarPeriod.parse("2026-13-45", monday))
    }

    @Test
    fun `an all day event belongs to one day only`() {
        val birthday = allDay(monday, "День рождения")
        assertTrue(period("сегодня").holds(birthday, zone))
        assertFalse(period("завтра").holds(birthday, zone))
        assertFalse(period("завтра").holds(at(monday, 23, "Поздний звонок"), zone))
    }

    @Test
    fun `the answer is short and says when`() {
        val events = listOf(allDay(monday, "День рождения"), at(monday, 15, "Врач").copy(place = "Клиника"))
        assertEquals(
            "Сегодня: весь день — День рождения; в 15:00 — Врач, Клиника.",
            CalendarSpeech.describe(events, period("сегодня"), monday, zone)
        )
        assertEquals("Завтра в календаре ничего нет.", CalendarSpeech.describe(emptyList(), period("завтра"), monday, zone))
        val week = CalendarSpeech.describe(listOf(at(monday.plusDays(1), 9, "Планёрка")), period("неделя"), monday, zone)
        assertTrue(week, week.contains("завтра в 9:00 — Планёрка"))
        val many = CalendarSpeech.describe(List(10) { at(monday, 10, "Дело $it") }, period("сегодня"), monday, zone)
        assertTrue(many, many.endsWith("И ещё 2."))
    }
}
