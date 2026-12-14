package com.omnix.assistant.agent.tools.productivity

import com.omnix.assistant.agent.reminder.ReminderTimeParser
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException

/**
 * Время события для [CalendarTool]: ISO от ИИ («2026-12-15 15:00», «2026-12-15T15:00»,
 * «2026-12-15» — на весь день) или фраза, которую понимают напоминания («завтра в 15:00», «18:00»).
 */
internal object CalendarEventTime {

    sealed interface Result {
        data class At(val startMillis: Long) : Result
        data class AllDay(val startMillis: Long) : Result

        /** Время названо, но не разобрано: лучше переспросить, чем открыть форму на «сейчас». */
        data object Invalid : Result
    }

    private val isoDate = Regex("""\d{4}-\d{2}-\d{2}""")
    private val isoDateTime = Regex("""(\d{4}-\d{2}-\d{2})[T ](\d{1,2}:\d{2})(?::\d{2})?""")

    fun parse(raw: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): Result {
        val text = raw.trim()
        isoDateTime.matchEntire(text)?.let { match ->
            val (date, time) = match.destructured
            return try {
                val local = LocalDateTime.parse("${date}T${time.padStart(5, '0')}")
                Result.At(local.atZone(zone).toInstant().toEpochMilli())
            } catch (e: DateTimeParseException) {
                Result.Invalid
            }
        }
        if (isoDate.matches(text)) {
            return try {
                // Событие на весь день календарь ждёт в полночь UTC.
                Result.AllDay(LocalDate.parse(text).atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli())
            } catch (e: DateTimeParseException) {
                Result.Invalid
            }
        }
        // Фразу разбирает парсер напоминаний; ему нужен текст события, подставляем заглушку.
        return when (val parsed = ReminderTimeParser.parse("$text $PLACEHOLDER", now, zone)) {
            is ReminderTimeParser.Result.Ok -> Result.At(parsed.triggerAt)
            else -> Result.Invalid
        }
    }

    private const val PLACEHOLDER = "событие"
}
