package com.omnix.assistant.agent.reminder

import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Разбор фразы «напомни в 18:00 позвонить маме» на время и текст.
 *
 * Понимает русский полностью, туркменский, английский, турецкий, узбекский
 * (латиница) и казахский в базовых формах: «через N минут/часов», «в HH:MM»,
 * «в N часов (вечера)», «вечером в 8», «завтра», «в понедельник», «25 декабря»,
 * «каждый день» ([ReminderDays]). Время без дня — ближайшее будущее.
 * Чистая логика без Android: проверяется юнит-тестами.
 */
object ReminderTimeParser {

    sealed interface Result {
        /** [repeat] — человек просил повторять; [triggerAt] — ближайший раз. */
        data class Ok(
            val text: String,
            val triggerAt: Long,
            val repeat: ReminderRepeat = ReminderRepeat.NONE
        ) : Result

        /** В фразе нет времени: надо спросить, когда напомнить. */
        data object NoTime : Result

        /** Есть время, но не сказано, о чём напомнить. */
        data object NoText : Result
    }

    // Границы слов через lookaround: \b в разных движках по-разному понимает кириллицу.
    private const val L0 = """(?<![\p{L}\p{N}])"""
    private const val L1 = """(?![\p{L}\p{N}])"""

    private const val AMOUNT = """(\d{1,3}|an?|one|bir|бір|один|одну|одна)"""
    private const val MIN_UNIT = """(?:минут\p{L}*|мин|minutes?|mins?|dakika\p{L}*|dk|minut\p{L}*|daqiqa\p{L}*|дақиқа\p{L}*)"""
    private const val HOUR_UNIT = """(?:час\p{L}*|hours?|hrs?|saat\p{L}*|sagat\p{L}*|soat\p{L}*|сағат\p{L}*)"""

    private val startVerb = Regex(
        """^(?:(?:пожалуйста|please)[,\s]+)?(?:(?:напомни(?:ть)?|напоминай)(?:\s+мне)?|""" +
            """(?:поставь|создай|добавь|сделай|установи)\s+(?:мне\s+)?напоминание|""" +
            """remind\s+me|(?:set|add|create)\s+(?:a\s+)?reminder)${L1}"""
    )
    /**
     * Повелительный глагол не в начале фразы: «через 20 минут напомни выключить
     * плиту», «завтра в 10 напомни купить хлеб», «in an hour remind me to…».
     * Только повелительная форма: «можешь напомнить…» остаётся разговором.
     */
    private val midVerb = Regex("""${L0}(?:(?:напомни(?:те)?|напоминай(?:те)?)(?:\s+мне)?|remind\s+me)${L1}""")
    private val anyVerb = Regex("""(?:hatırlat|ýatla|ýadyma\s+sal|eslat|еске\s+сал|ескерт)\p{L}*""")

    private val halfHour = Regex(
        """${L0}(?:через\s+полчаса|in\s+half\s+an?\s+hour|yarım\s+saat\s+sonra|""" +
            """yarım\s+sagat(?:dan)?|yarim\s+soat(?:dan)?\s+keyin|жарты\s+сағат(?:тан)?)${L1}"""
    )
    private val oneWord = Regex("""${L0}через\s+(час|минуту|минутку)${L1}""")
    private val hourAndHalf = Regex("""${L0}через\s+(?:(?:час|(\d{1,2})\s+час\p{L}*)\s+с\s+половиной|(\d{1,2})\s+с\s+половиной\s+час\p{L}*|полтора\s+часа)${L1}""")
    private val hourAndMinutes = Regex("""${L0}через\s+(?:(\d{1,2})\s+)?час\p{L}*\s+(?:и\s+)?(\d{1,2})\s*(?:минут\p{L}*|мин)${L1}""")

    private val relativeMinutes = listOf(
        Regex("""${L0}(?:через|in)\s+${AMOUNT}\s*${MIN_UNIT}${L1}"""),
        Regex("""${L0}${AMOUNT}\s*${MIN_UNIT}\s+(?:sonra|keyin|кейін|соң|soň)${L1}"""),
        Regex("""${L0}(\d{1,3}|bir|бір)\s*(?:minut|минут)(?:dan|den|тан|тен)${L1}""")
    )
    private val relativeHours = listOf(
        Regex("""${L0}(?:через|in)\s+${AMOUNT}\s*${HOUR_UNIT}${L1}"""),
        Regex("""${L0}${AMOUNT}\s*${HOUR_UNIT}\s+(?:sonra|keyin|кейін|соң|soň)${L1}"""),
        Regex("""${L0}(\d{1,3}|bir|бір)\s*(?:sagat|сағат)(?:dan|den|тан|тен)${L1}""")
    )

    private const val PREP = """(?:в|at|saat|sagat|soat|сағат|соат)"""
    private const val MERIDIEM = """(?:\s*(am|pm|вечера|утра|дня|ночи))?"""
    // Падежное окончание татарского/тюркского типа: «18-да», «6'da», «18:00 da».
    private const val CASE_SUFFIX = """(?:['’-]\p{L}{1,3}(?![\p{L}])|\s+(?:da|de)${L1})?"""

    private val clockColon = Regex("""${L0}(?:(?:${PREP}|на)\s+)?(\d{1,2}):(\d{2})${MERIDIEM}${CASE_SUFFIX}${L1}""")
    private val clockDot = Regex("""${L0}(?:${PREP}|на)\s+(\d{1,2})\.(\d{2})${MERIDIEM}${CASE_SUFFIX}${L1}""")
    private val clockHour = Regex(
        """${L0}${PREP}\s+(\d{1,2})(?![\d:]|\.\d)(?:\s*(?:часов|часа|час))?${MERIDIEM}${CASE_SUFFIX}${L1}"""
    )

    private val noon = Regex("""${L0}(?:в\s+(полдень|полночь)|at\s+(noon|midnight))${L1}""")
    private val oneOClock = Regex("""${L0}в\s+час\s+(дня|ночи)${L1}""")
    private val halfPast = Regex(
        """${L0}(?:в\s+половин[еу]\s+|в\s+пол[\s-]?)(перв|втор|треть|четв[её]рт|пят|шест|седьм|восьм|девят|десят|одиннадцат|двенадцат)(?:ого|его)""" +
            """(?:\s+(вечера|утра|дня|ночи))?${L1}"""
    )
    private val halfPastStems =
        listOf("перв", "втор", "треть", "четверт", "пят", "шест", "седьм", "восьм", "девят", "десят", "одиннадцат", "двенадцат")

    private val leadingFiller = Regex("""^(?:мне|me|to|that|about|про|что|чтобы|надо|нужно|ve|and)${L1}[\s,:;.-]*""")
    private val trailingFiller = Regex("""[\s,]+(?:на|в|at|on|for)$""")
    private val spaces = Regex("""\s+""")

    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 3_600_000L
    private const val HALF_HOUR_MS = 1_800_000L
    private const val NOON = 12
    private const val HALF_PAST = 30

    /** Похоже ли на просьбу поставить напоминание. */
    fun isReminderRequest(query: String): Boolean {
        val q = query.lowercase().trim()
        return startVerb.containsMatchIn(q) || midVerb.containsMatchIn(q) || anyVerb.containsMatchIn(q)
    }

    fun parse(input: String, now: Long, zone: ZoneId = ZoneId.systemDefault()): Result {
        val q = input.lowercase().trim()
        val consumed = mutableListOf<IntRange>()
        (startVerb.find(q) ?: midVerb.find(q))?.let { consumed += it.range }
        anyVerb.findAll(q).forEach { consumed += it.range }

        val moment = relativeTime(q, now, consumed)?.let { Moment(it) }
            ?: absoluteTime(q, now, zone, consumed)
            ?: return Result.NoTime
        val text = cleanText(q, consumed)
        return if (text.isEmpty()) Result.NoText else Result.Ok(text, moment.at, moment.repeat)
    }

    private class Moment(val at: Long, val repeat: ReminderRepeat = ReminderRepeat.NONE)

    /**
     * Ближайший момент с часами [hour]:[minute], считая от дня «сегодня + [dayOffset]».
     * Уже прошедшее время переносится на следующие сутки.
     */
    fun nextOccurrence(hour: Int, minute: Int, now: Long, zone: ZoneId, dayOffset: Int = 0): Long {
        val time = LocalTime.of(hour, minute)
        var date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(dayOffset.toLong())
        var at = date.atTime(time).atZone(zone).toInstant().toEpochMilli()
        if (at <= now) {
            date = date.plusDays(1)
            at = date.atTime(time).atZone(zone).toInstant().toEpochMilli()
        }
        return at
    }

    private fun relativeTime(q: String, now: Long, consumed: MutableList<IntRange>): Long? {
        halfHour.find(q)?.let {
            consumed += it.range
            return now + HALF_HOUR_MS
        }
        hourAndHalf.find(q)?.let {
            consumed += it.range
            val hours = (it.groupValues[1] + it.groupValues[2]).toIntOrNull() ?: 1
            return now + hours * HOUR_MS + HALF_HOUR_MS
        }
        hourAndMinutes.find(q)?.let {
            consumed += it.range
            val hours = it.groupValues[1].toIntOrNull() ?: 1
            return now + hours * HOUR_MS + it.groupValues[2].toInt() * MINUTE_MS
        }
        oneWord.find(q)?.let {
            consumed += it.range
            return now + if (it.groupValues[1] == "час") HOUR_MS else MINUTE_MS
        }
        for ((regexes, unitMs) in listOf(relativeMinutes to MINUTE_MS, relativeHours to HOUR_MS)) {
            for (regex in regexes) {
                val match = regex.find(q) ?: continue
                val amount = match.groupValues[1].toIntOrNull() ?: 1
                if (amount < 1) continue
                consumed += match.range
                return now + amount * unitMs
            }
        }
        return null
    }

    /** День, часть суток и часы вместе: «в понедельник вечером в 8», «25 декабря в 10», «каждое утро». */
    private fun absoluteTime(q: String, now: Long, zone: ZoneId, consumed: MutableList<IntRange>): Moment? {
        // «25.12 в 10»: числа с точкой — дата, когда время названо отдельно, иначе «в 18.30» — часы.
        val byDate = findClock(q, allowDot = false)
        val clock = byDate ?: findClock(q, allowDot = true)
        clock?.let { consumed += it.range }
        val every = ReminderDays.findEveryDay(q, consumed)?.also { consumed += it }
        val part = ReminderDays.findPart(q, consumed)?.also { consumed += it.range }
        val time = when {
            clock != null -> clock.at(part?.part)
            else -> part?.part?.defaultHour?.let { LocalTime.of(it, 0) }
        }
        val from = LocalDateTime.ofInstant(Instant.ofEpochMilli(now), zone)
        if (time == null) {
            // «Через 3 дня» без времени — в этот же час.
            val (range, days) = ReminderDays.findInDays(q, consumed) ?: return null
            consumed += range
            return Moment(from.plusDays(days.toLong()).atZone(zone).toInstant().toEpochMilli())
        }
        if (every != null || part?.daily == true) {
            return Moment(nextOccurrence(time.hour, time.minute, now, zone), ReminderRepeat.DAILY)
        }
        val day = ReminderDays.findDay(q, consumed, dotIsDate = byDate != null || clock == null)
            ?: return Moment(nextOccurrence(time.hour, time.minute, now, zone))
        consumed += day.range
        // День назвали, но такого дня нет или он прошёл: переспросить лучше, чем поставить на другой.
        val at = day.resolve(from, time)?.atZone(zone)?.toInstant()?.toEpochMilli()?.takeIf { it > now } ?: return null
        return Moment(at, day.repeat)
    }

    private class Clock(val hour: Int, val minute: Int, val range: IntRange, val exact: Boolean) {
        /** «Вечером в 8» — 20:00; «в 8 утра» и «20:00» часть суток уже не меняет. */
        fun at(part: DayPart?): LocalTime = LocalTime.of(if (exact || part == null) hour else part.hour24(hour), minute)
    }

    private fun findClock(q: String, allowDot: Boolean): Clock? =
        clockIn(q, clockColon)
            ?: (if (allowDot) clockIn(q, clockDot) else null)
            ?: clockHour.findAll(q).firstNotNullOfOrNull { clockOf(it.groupValues[1], "0", it.groupValues[2], it.range) }
            ?: wordClock(q)

    private fun clockIn(q: String, regex: Regex): Clock? = regex.findAll(q).firstNotNullOfOrNull {
        clockOf(it.groupValues[1], it.groupValues[2], it.groupValues[3], it.range)
    }

    /** Время словами: «в полдень», «в час дня», «в половине восьмого», «в полвосьмого». */
    private fun wordClock(q: String): Clock? {
        noon.find(q)?.let { match ->
            val midday = match.groupValues[1] == "полдень" || match.groupValues[2] == "noon"
            return Clock(if (midday) NOON else 0, 0, match.range, exact = true)
        }
        oneOClock.find(q)?.let { return clockOf("1", "0", it.groupValues[1], it.range) }
        val match = halfPast.find(q) ?: return null
        val index = halfPastStems.indexOf(match.groupValues[1].replace('ё', 'е'))
        // «Половина первого» — 12:30, «половина восьмого» — 7:30.
        val hour = if (index == 0) NOON else index
        return clockOf(hour.toString(), HALF_PAST.toString(), match.groupValues[2], match.range)
    }

    private fun clockOf(hourText: String, minuteText: String, meridiem: String, range: IntRange): Clock? {
        val hour = hourText.toIntOrNull() ?: return null
        val minute = minuteText.toIntOrNull() ?: return null
        val adjusted = when (meridiem) {
            "pm", "вечера", "дня" -> if (hour in 1..11) hour + 12 else hour
            "am", "утра", "ночи" -> if (hour == 12) 0 else hour
            else -> hour
        }
        if (adjusted !in 0..23 || minute !in 0..59) return null
        return Clock(adjusted, minute, range, exact = meridiem.isNotEmpty())
    }

    private fun cleanText(q: String, consumed: List<IntRange>): String {
        val removed = BooleanArray(q.length)
        for (range in consumed) for (i in range) if (i in removed.indices) removed[i] = true
        val kept = StringBuilder()
        for (i in q.indices) kept.append(if (removed[i]) ' ' else q[i])
        var text = kept.toString().replace(spaces, " ").trim()
        repeat(FILLER_PASSES) {
            text = leadingFiller.replace(text.trim { it in PUNCTUATION }, "")
            text = trailingFiller.replace(text.trim { it in PUNCTUATION }, "")
        }
        text = text.trim { it in PUNCTUATION }
        return text.replaceFirstChar { it.titlecase() }
    }

    private const val FILLER_PASSES = 3
    private const val PUNCTUATION = " ,.;:!?-"
}
