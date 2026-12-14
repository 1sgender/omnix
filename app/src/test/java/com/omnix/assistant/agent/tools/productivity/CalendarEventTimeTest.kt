package com.omnix.assistant.agent.tools.productivity

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarEventTimeTest {

    private val zone = ZoneId.of("Asia/Ashgabat")
    private val now = LocalDateTime.of(2026, 12, 14, 10, 0).atZone(zone).toInstant().toEpochMilli()

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int) =
        CalendarEventTime.Result.At(LocalDateTime.of(y, m, d, h, min).atZone(zone).toInstant().toEpochMilli())

    @Test
    fun `iso date and time from the model`() {
        assertEquals(at(2026, 12, 15, 15, 0), CalendarEventTime.parse("2026-12-15 15:00", now, zone))
        assertEquals(at(2026, 12, 15, 9, 30), CalendarEventTime.parse("2026-12-15T9:30", now, zone))
        assertEquals(at(2026, 12, 15, 15, 0), CalendarEventTime.parse("2026-12-15T15:00:00", now, zone))
    }

    @Test
    fun `date alone is an all day event at utc midnight`() {
        val expected = LocalDate.of(2026, 12, 20).atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()
        assertEquals(CalendarEventTime.Result.AllDay(expected), CalendarEventTime.parse("2026-12-20", now, zone))
    }

    @Test
    fun `spoken time is understood like reminders`() {
        assertEquals(at(2026, 12, 15, 15, 0), CalendarEventTime.parse("завтра в 15:00", now, zone))
        assertEquals(at(2026, 12, 14, 18, 0), CalendarEventTime.parse("в 18:00", now, zone))
    }

    @Test
    fun `unparsed time asks again instead of using now`() {
        assertEquals(CalendarEventTime.Result.Invalid, CalendarEventTime.parse("когда-нибудь", now, zone))
        assertEquals(CalendarEventTime.Result.Invalid, CalendarEventTime.parse("2026-13-45 10:00", now, zone))
        assertEquals(CalendarEventTime.Result.Invalid, CalendarEventTime.parse("2026-02-30", now, zone))
    }
}
