package com.omnix.assistant.presentation.reminders

import com.omnix.assistant.agent.reminder.ReminderEntity
import com.omnix.assistant.agent.reminder.ReminderStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class ReminderCalendarTest {

    private val zone = ZoneId.of("Asia/Ashgabat")

    @Test
    fun `month grid covers whole weeks from monday`() {
        // Декабрь 2026: 1-е — вторник, 31-е — четверг.
        val grid = ReminderCalendar.monthGrid(LocalDate.of(2026, 12, 13), DayOfWeek.MONDAY)
        assertEquals(LocalDate.of(2026, 11, 30), grid.first())
        assertEquals(LocalDate.of(2027, 1, 3), grid.last())
        assertEquals(0, grid.size % 7)
        assertTrue(grid.contains(LocalDate.of(2026, 12, 31)))
    }

    @Test
    fun `month grid respects sunday start`() {
        val grid = ReminderCalendar.monthGrid(LocalDate.of(2026, 12, 1), DayOfWeek.SUNDAY)
        assertEquals(DayOfWeek.SUNDAY, grid.first().dayOfWeek)
        assertEquals(DayOfWeek.SATURDAY, grid.last().dayOfWeek)
    }

    @Test
    fun `week of returns seven days containing the date`() {
        val week = ReminderCalendar.weekOf(LocalDate.of(2026, 12, 13), DayOfWeek.MONDAY)
        assertEquals(7, week.size)
        assertEquals(LocalDate.of(2026, 12, 7), week.first())
        assertEquals(LocalDate.of(2026, 12, 13), week.last())
    }

    @Test
    fun `shift moves by mode`() {
        val d = LocalDate.of(2026, 1, 31)
        assertEquals(LocalDate.of(2026, 2, 1), ReminderCalendar.shift(d, CalendarMode.DAY, 1))
        assertEquals(LocalDate.of(2026, 1, 24), ReminderCalendar.shift(d, CalendarMode.WEEK, -1))
        assertEquals(LocalDate.of(2026, 2, 28), ReminderCalendar.shift(d, CalendarMode.MONTH, 1))
    }

    @Test
    fun `by date hides cancelled and groups in phone zone`() {
        val lateEvening = ReminderCalendar.epochMillis(LocalDate.of(2026, 12, 13), LocalTime.of(23, 30), zone)
        val items = listOf(
            ReminderEntity(id = 1, text = "a", triggerAt = lateEvening),
            ReminderEntity(id = 2, text = "b", triggerAt = lateEvening, status = ReminderStatus.CANCELLED),
            ReminderEntity(id = 3, text = "c", triggerAt = lateEvening - 3_600_000, status = ReminderStatus.DONE)
        )
        val map = ReminderCalendar.byDate(items, zone)
        assertEquals(listOf(3L, 1L), map[LocalDate.of(2026, 12, 13)]?.map { it.id })
        assertEquals(1, map.size)
    }

    @Test
    fun `default time is next hour today and nine otherwise`() {
        val now = ZonedDateTime.of(2026, 12, 13, 15, 37, 0, 0, zone)
        assertEquals(LocalTime.of(16, 0), ReminderCalendar.defaultTime(now.toLocalDate(), now))
        assertEquals(LocalTime.of(9, 0), ReminderCalendar.defaultTime(now.toLocalDate().plusDays(1), now))
        val late = ZonedDateTime.of(2026, 12, 13, 23, 20, 0, 0, zone)
        assertEquals(LocalTime.of(23, 59), ReminderCalendar.defaultTime(late.toLocalDate(), late))
    }
}
