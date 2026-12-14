package com.omnix.assistant.presentation.reminders

import com.omnix.assistant.agent.reminder.ReminderEntity
import com.omnix.assistant.agent.reminder.ReminderStatus
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale

/** Масштаб календаря напоминаний. */
enum class CalendarMode { DAY, WEEK, MONTH }

/**
 * Даты календаря напоминаний без Android: какие дни показать, куда листать,
 * какие напоминания попадают в день. Вся арифметика здесь, экран только рисует.
 */
object ReminderCalendar {

    /** Первый день недели по языку: понедельник для ru/tk/tr/uz/kk, воскресенье для en-US. */
    fun firstDayOfWeek(locale: Locale): DayOfWeek = WeekFields.of(locale).firstDayOfWeek

    /** Семь дней недели, в которую входит [date]. */
    fun weekOf(date: LocalDate, firstDay: DayOfWeek): List<LocalDate> {
        val start = date.with(TemporalAdjusters.previousOrSame(firstDay))
        return List(DAYS_IN_WEEK) { start.plusDays(it.toLong()) }
    }

    /**
     * Сетка месяца: целые недели от недели первого числа до недели последнего (4–6 строк по 7 дней).
     * Дни соседних месяцев остаются в сетке, экран рисует их приглушёнными.
     */
    fun monthGrid(date: LocalDate, firstDay: DayOfWeek): List<LocalDate> {
        val first = date.withDayOfMonth(1)
        val last = date.withDayOfMonth(date.lengthOfMonth())
        val start = first.with(TemporalAdjusters.previousOrSame(firstDay))
        val end = last.with(TemporalAdjusters.nextOrSame(firstDay.minus(1)))
        val days = ArrayList<LocalDate>()
        var day = start
        while (!day.isAfter(end)) {
            days += day
            day = day.plusDays(1)
        }
        return days
    }

    /** Шаг «вперёд/назад» на один день, неделю или месяц. */
    fun shift(date: LocalDate, mode: CalendarMode, steps: Long): LocalDate = when (mode) {
        CalendarMode.DAY -> date.plusDays(steps)
        CalendarMode.WEEK -> date.plusWeeks(steps)
        CalendarMode.MONTH -> date.plusMonths(steps)
    }

    /** Отменённые не показываем: их убрали голосом или в карточке, в календаре они — шум. */
    fun visible(reminders: List<ReminderEntity>): List<ReminderEntity> =
        reminders.filter { it.status != ReminderStatus.CANCELLED }.sortedBy { it.triggerAt }

    fun dateOf(reminder: ReminderEntity, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(reminder.triggerAt).atZone(zone).toLocalDate()

    /** Напоминания, разложенные по дням: для точек в сетке и списка выбранного дня. */
    fun byDate(reminders: List<ReminderEntity>, zone: ZoneId): Map<LocalDate, List<ReminderEntity>> =
        visible(reminders).groupBy { dateOf(it, zone) }

    /** Момент для выбранных даты и времени в поясе телефона. */
    fun epochMillis(date: LocalDate, time: LocalTime, zone: ZoneId): Long =
        date.atTime(time).atZone(zone).toInstant().toEpochMilli()

    /**
     * Время нового напоминания по умолчанию: на сегодня — следующий целый час,
     * на другой день — 09:00. Так «+» на сегодня не предлагает уже прошедшее время.
     */
    fun defaultTime(date: LocalDate, now: java.time.ZonedDateTime): LocalTime {
        if (date != now.toLocalDate()) return LocalTime.of(DEFAULT_HOUR, 0)
        val next = now.toLocalTime().withMinute(0).withSecond(0).withNano(0).plusHours(1)
        // После 23:00 следующий час — уже завтра: оставляем 23:59 сегодняшнего дня.
        return if (next.isBefore(now.toLocalTime())) LocalTime.of(LAST_HOUR, LAST_MINUTE) else next
    }

    const val DAYS_IN_WEEK = 7
    private const val DEFAULT_HOUR = 9
    private const val LAST_HOUR = 23
    private const val LAST_MINUTE = 59
}
