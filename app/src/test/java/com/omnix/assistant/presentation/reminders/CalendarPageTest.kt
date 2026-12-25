package com.omnix.assistant.presentation.reminders

import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Сетка едет только тогда, когда календарь листнули, и в сторону времени. */
class CalendarPageTest {

    private fun month(month: Int, day: Int) = CalendarPage(CalendarMode.MONTH, LocalDate.of(2026, month, day))
    private fun week(day: Int) = CalendarPage(CalendarMode.WEEK, LocalDate.of(2026, 12, day))

    @Test
    fun `another day of the same month keeps the page`() {
        assertEquals(month(12, 3).period(DayOfWeek.MONDAY), month(12, 25).period(DayOfWeek.MONDAY))
        assertNotEquals(month(11, 30).period(DayOfWeek.MONDAY), month(12, 1).period(DayOfWeek.MONDAY))
    }

    @Test
    fun `weeks follow the first day of the locale`() {
        // 20 декабря 2026 — воскресенье.
        assertNotEquals(week(20).period(DayOfWeek.MONDAY), week(21).period(DayOfWeek.MONDAY))
        assertEquals(week(20).period(DayOfWeek.SUNDAY), week(21).period(DayOfWeek.SUNDAY))
    }

    @Test
    fun `later comes from the right, earlier from the left, another view from nowhere`() {
        assertEquals(1, month(12, 1).sideOf(month(11, 1)))
        assertEquals(-1, month(10, 1).sideOf(month(11, 1)))
        assertEquals(0, week(20).sideOf(month(11, 1)))
    }
}
