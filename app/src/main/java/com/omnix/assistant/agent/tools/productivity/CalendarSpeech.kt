package com.omnix.assistant.agent.tools.productivity

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** Дни, о которых спросили: [from] включительно, [until] — уже нет. */
internal data class CalendarPeriod(val from: LocalDate, val until: LocalDate, val label: String) {

    val isOneDay: Boolean get() = from.plusDays(1) == until

    fun startMs(zone: ZoneId): Long = from.atStartOfDay(zone).toInstant().toEpochMilli()

    fun endMs(zone: ZoneId): Long = until.atStartOfDay(zone).toInstant().toEpochMilli()

    /** Событие на весь день хранится по UTC и по местному времени попало бы ещё и в соседний день. */
    fun holds(event: CalendarEntry, zone: ZoneId): Boolean {
        if (!event.allDay) return event.startMs < endMs(zone) && (event.endMs > startMs(zone) || event.startMs >= startMs(zone))
        val first = Instant.ofEpochMilli(event.startMs).atZone(ZoneOffset.UTC).toLocalDate()
        val after = Instant.ofEpochMilli(event.endMs).atZone(ZoneOffset.UTC).toLocalDate()
        return first < until && (after > from || first >= from)
    }

    companion object {
        private val ISO = Regex("\\d{4}-\\d{2}-\\d{2}")
        private val WEEKDAYS = listOf("понедельник", "вторник", "сред", "четверг", "пятниц", "суббот", "воскресень")
        private val WEEKDAY_LABELS =
            listOf("в понедельник", "во вторник", "в среду", "в четверг", "в пятницу", "в субботу", "в воскресенье")

        /** Пустая строка — сегодня; null — день не понят. */
        fun parse(words: String, today: LocalDate): CalendarPeriod? {
            val q = words.trim().lowercase()
            if (q.isEmpty() || "сегодня" in q || "today" in q) return day(today, "сегодня")
            if ("послезавтра" in q) return day(today.plusDays(2), "послезавтра")
            if ("завтра" in q || "tomorrow" in q) return day(today.plusDays(1), "завтра")
            if ("недел" in q || "week" in q) {
                if ("следующ" !in q && "next" !in q) return CalendarPeriod(today, today.plusDays(DAYS_IN_WEEK), "на этой неделе")
                val monday = today.with(TemporalAdjusters.next(DayOfWeek.MONDAY))
                return CalendarPeriod(monday, monday.plusDays(DAYS_IN_WEEK), "на следующей неделе")
            }
            if ("месяц" in q || "month" in q) return CalendarPeriod(today, today.plusMonths(1), "за месяц")
            ISO.find(q)?.let { found ->
                val date = try {
                    LocalDate.parse(found.value)
                } catch (e: DateTimeException) {
                    return null
                }
                return day(date, CalendarSpeech.day(date, today))
            }
            val weekday = WEEKDAYS.indexOfFirst { it in q }
            if (weekday < 0) return null
            return day(today.with(TemporalAdjusters.nextOrSame(DayOfWeek.of(weekday + 1))), WEEKDAY_LABELS[weekday])
        }

        private fun day(date: LocalDate, label: String) = CalendarPeriod(date, date.plusDays(1), label)
        private const val DAYS_IN_WEEK = 7L
    }
}

internal object CalendarSpeech {
    private const val SHOWN = 8
    private val DAY = DateTimeFormatter.ofPattern("d MMMM", Locale("ru"))
    private val TIME = DateTimeFormatter.ofPattern("H:mm")

    fun day(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "сегодня"
        today.plusDays(1) -> "завтра"
        else -> DAY.format(date)
    }

    fun moment(startMs: Long, allDay: Boolean, today: LocalDate, zone: ZoneId): String {
        val start = Instant.ofEpochMilli(startMs)
        if (allDay) return "${day(start.atZone(ZoneOffset.UTC).toLocalDate(), today)}, весь день"
        val local = start.atZone(zone)
        return "${day(local.toLocalDate(), today)} в ${TIME.format(local)}"
    }

    fun describe(events: List<CalendarEntry>, period: CalendarPeriod, today: LocalDate, zone: ZoneId): String {
        val head = period.label.replaceFirstChar(Char::uppercase)
        if (events.isEmpty()) return "$head в календаре ничего нет."
        val lines = events.take(SHOWN).joinToString("; ") { event ->
            val moment = when {
                !period.isOneDay -> moment(event.startMs, event.allDay, today, zone)
                event.allDay -> "весь день"
                else -> "в ${TIME.format(Instant.ofEpochMilli(event.startMs).atZone(zone))}"
            }
            "$moment — ${event.title}" + event.place?.let { ", $it" }.orEmpty()
        }
        val more = if (events.size > SHOWN) " И ещё ${events.size - SHOWN}." else ""
        return "$head: $lines.$more"
    }
}
