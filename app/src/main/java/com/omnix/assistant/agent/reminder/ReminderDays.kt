package com.omnix.assistant.agent.reminder

import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters

/** Как часто повторять: «каждый день в 9», «по понедельникам в 10». */
enum class ReminderRepeat { NONE, DAILY, WEEKLY }

/**
 * Часть суток рядом со временем: «сегодня вечером в 8» — это 20:00, а не 8 утра.
 * [defaultHour] — час, если сказали только «вечером»; ночью наугад не напоминаем.
 */
internal enum class DayPart(val defaultHour: Int?) {
    MORNING(9),
    AFTERNOON(13),
    EVENING(19),
    NIGHT(null);

    fun hour24(hour: Int): Int = when (this) {
        MORNING -> hour
        AFTERNOON -> if (hour in 1..6) hour + 12 else hour
        EVENING -> if (hour in 1..11) hour + 12 else hour
        NIGHT -> if (hour == 12) 0 else if (hour in 8..11) hour + 12 else hour
    }
}

/**
 * День из фразы: «в понедельник», «25 декабря», «через 3 дня», «завтра».
 * [resolve] возвращает ближайший будущий момент с этим днём и временем.
 */
internal class DayMatch(
    val range: IntRange,
    val repeat: ReminderRepeat = ReminderRepeat.NONE,
    val resolve: (now: LocalDateTime, time: LocalTime) -> LocalDateTime?
)

/** Дни, даты, повторы и части суток во фразе напоминания. Чистая логика без Android. */
internal object ReminderDays {

    private const val L0 = """(?<![\p{L}\p{N}])"""
    private const val L1 = """(?![\p{L}\p{N}])"""

    private val dayAfter = Regex("""${L0}(?:послезавтра|day\s+after\s+tomorrow|öbür\s+gün|obur\s+gun|birigün)${L1}""")
    private val dayTomorrow = Regex("""${L0}(?:завтра|tomorrow|yarın|yarin|ertir|ertaga|ертең)${L1}""")
    private val dayToday = Regex("""${L0}(?:сегодня|today|bugün|bugun|bu\s+gün|şu\s+gün|бүгін)${L1}""")

    private val inDays = Regex(
        """${L0}(?:(?:через|in)\s+(?:(\d{1,3}|an?|one|один|одну)\s+)?(?:(день|дня|дней|days?)|(?:недел[юиь]|weeks?))|""" +
            """(\d{1,3}|bir|бір)\s*(?:(gün|kun|күн)|(?:hafta|hepde|апта))\s+(?:sonra|soň|keyin|кейін)|""" +
            """(\d{1,3}|bir|бір)\s*(?:(günden|kundan|күннен)|(?:hepdeden|haftadan|аптадан))(?:\s+(?:soň|keyin|кейін))?)$L1"""
    )

    // Дату и время ИИ иногда присылает в машинном виде: «2026-12-25 10:00».
    private val isoDate = Regex("""${L0}(\d{4})-(\d{2})-(\d{2})(?=$|[^\d-])""")
    private val dotDate = Regex("""${L0}(?:на\s+)?(\d{1,2})\.(\d{2})(?:\.(\d{4}))?$L1""")
    private val dayOfMonth = Regex("""${L0}(?:на\s+)?(\d{1,2})(?:-?го)?\s+числа$L1""")

    private val monthNames: List<String> = listOf(
        "января|january|ocak|ýanwar|yanvar|қаңтар",
        "февраля|february|şubat|fewral|fevral|ақпан",
        "марта|march|mart|наурыз",
        "апреля|april|nisan|aprel|сәуір",
        "мая|may|mayıs|maý|мамыр",
        "июня|june|haziran|iýun|iyun|маусым",
        "июля|july|temmuz|iýul|iyul|шілде",
        "августа|august|ağustos|awgust|avgust|тамыз",
        "сентября|september|eylül|sentýabr|sentabr|қыркүйек",
        "октября|october|ekim|oktýabr|oktabr|қазан",
        "ноября|november|kasım|noýabr|noyabr|қараша",
        "декабря|december|aralık|dekabr|желтоқсан"
    )
    private val anyMonth = monthNames.joinToString("|")

    // «25 декабря», «25-nji dekabrda», «25th of december 2027».
    private val dayMonth = Regex(
        """${L0}(?:(?:на|on)\s+)?(\d{1,2})(?:-?(?:го|е|nji|njy|st|nd|rd|th))?\s+(?:of\s+)?($anyMonth)(?:da|de|ta|te|да|де)?""" +
            """(?:\s+(\d{4})(?:\s+года)?)?$L1"""
    )
    private val monthDay = Regex("""${L0}(?:on\s+)?($anyMonth)\s+(\d{1,2})(?:st|nd|rd|th)?(?![\d:.])$L1""")

    private val weekdayNames: List<String> = listOf(
        "понедельник|monday|pazartesi|duşenbe|dushanba|дүйсенбі",
        "вторник|tuesday|salı|sişenbe|seshanba|сейсенбі",
        "среду|wednesday|çarşamba|çarşenbe|chorshanba|сәрсенбі",
        "четверг|thursday|perşembe|penşenbe|payshanba|бейсенбі",
        // Туркменская пятница — «anna», но это и имя: только вместе с «güni».
        "пятницу|friday|cuma|anna(?=\\s+güni)|juma|жұма",
        "субботу|saturday|cumartesi|şenbe|shanba|сенбі",
        "воскресенье|sunday|pazar(?=\\s+günü)|ýekşenbe|yakshanba|жексенбі"
    )
    private val weekday = Regex(
        """${L0}(?:(?:во?|на|on)\s+)?(?:(следующ\p{L}+|next)\s+|(кажд\p{L}+|every|each|her|har|әр)\s+|(?:эт\p{L}{1,2}|ближайш\p{L}+|this)\s+)?""" +
            """(${weekdayNames.joinToString("|")})(?:\s+(?:günü|güni|gün|kuni|күні))?$L1"""
    )
    private val byWeekdays = Regex("""${L0}по\s+(понедельник|вторник|сред|четверг|пятниц|суббот|воскресень)[аяе]м$L1""")
    private val byWeekdayStems = listOf("понедельник", "вторник", "сред", "четверг", "пятниц", "суббот", "воскресень")
    private val workdays = Regex("""${L0}(?:по\s+(?:будням|рабочим\s+дням)|on\s+weekdays|every\s+weekday)$L1""")
    private val weekends = Regex("""${L0}(?:по\s+выходным|on\s+weekends|every\s+weekend)$L1""")

    private val everyDay = Regex(
        """${L0}(?:(?:кажд(?:ый\s+день|ые\s+сутки))|ежедневно|every\s*day|daily|her\s+gün|har\s+kuni|күн\s+сайын)$L1"""
    )

    private val parts: List<Pair<DayPart, Regex>> = listOf(
        DayPart.MORNING to part("утром", "утро", "утрам", "in\\s+the\\s+morning|morning", "sabah|irden|säher|ertalab|таңертең"),
        DayPart.AFTERNOON to part("дн[её]м", null, null, "in\\s+the\\s+afternoon|afternoon", "gündiz|kunduzi|түсте"),
        DayPart.EVENING to part("вечером", "вечер", "вечерам", "in\\s+the\\s+evening|evening|tonight", "akşam|agşam|kechqurun|кешке"),
        DayPart.NIGHT to part("ночью", "ночь", "ночам", "at\\s+night|night", "gece|gije|tunda|түнде")
    )

    /** Группа 1 — «каждый/по …»: часть суток говорит и о повторе. */
    private fun part(instrumental: String, accusative: String?, plural: String?, english: String, turkic: String): Regex {
        val every = listOfNotNull(accusative?.let { "кажд\\p{L}{2}\\s+$it" }, plural?.let { "по\\s+$it" })
        val repeated = (every + "every\\s+(?:$english)" + "(?:her|har|әр)\\s+(?:$turkic)").joinToString("|")
        return Regex("""${L0}(?:($repeated)|(?:this\s+)?(?:$instrumental|$english|$turkic))$L1""")
    }

    /**
     * Слово о дне относится к самому напоминанию, а не к его содержанию: «напомни в 18:00
     * сказать, что приеду в субботу» — это сегодня в 18:00. Между глаголом (или временем) и днём
     * не должно быть придаточного, а прямо перед днём — «к», «до», «после».
     */
    private val clause = Regex("""${L0}(?:что|чтобы|про|об?|насч[её]т|если|когда|that|about|if|when)$L1""")
    private val deadline = Regex("""${L0}(?:ко?|до|после|со?|от|за|by|until|till|since|before|after)\s*$""")

    private fun aboutReminder(q: String, range: IntRange, consumed: List<IntRange>): Boolean {
        val from = consumed.filter { it.last < range.first }.maxOfOrNull { it.last + 1 } ?: 0
        val before = q.substring(from, range.first)
        if (deadline.containsMatchIn(before)) return false
        // «Напомни, что в субботу в 10 собрание»: день стоит вплотную к часам — это время напоминания.
        val to = consumed.filter { it.first > range.last }.minOfOrNull { it.first }
        val besideClock = to != null && q.substring(range.last + 1, to).isBlank()
        return besideClock || !clause.containsMatchIn(before)
    }

    private fun Regex.first(q: String, consumed: List<IntRange>, accept: (MatchResult) -> Boolean = { true }): MatchResult? =
        findAll(q).firstOrNull { aboutReminder(q, it.range, consumed) && accept(it) }

    class PartMatch(val part: DayPart, val range: IntRange, val daily: Boolean)

    fun findPart(q: String, consumed: List<IntRange>): PartMatch? = parts.firstNotNullOfOrNull { (part, regex) ->
        regex.first(q, consumed)?.let { PartMatch(part, it.range, daily = it.groupValues[1].isNotEmpty()) }
    }

    fun findEveryDay(q: String, consumed: List<IntRange>): IntRange? = everyDay.first(q, consumed)?.range

    /** День, который назвали. «25.12» — дата, только если время сказано отдельно ([dotIsDate]). */
    fun findDay(q: String, consumed: List<IntRange>, dotIsDate: Boolean): DayMatch? =
        relativeDay(q, consumed)
            ?: calendarDate(q, consumed, dotIsDate)
            ?: weekly(q, consumed)
            ?: dayOfMonth.first(q, consumed) { it.groupValues[1].toInt() in 1..MAX_DAY }?.let { match ->
                val day = match.groupValues[1].toInt()
                DayMatch(match.range) { now, time -> nextMonthDay(now, time, day) }
            }

    private fun relativeDay(q: String, consumed: List<IntRange>): DayMatch? {
        dayAfter.first(q, consumed)?.let { return DayMatch(it.range, resolve = afterDays(2)) }
        dayTomorrow.first(q, consumed)?.let { return DayMatch(it.range, resolve = afterDays(1)) }
        dayToday.first(q, consumed)?.let { return DayMatch(it.range, resolve = ::today) }
        return inDays.first(q, consumed)?.let { DayMatch(it.range, resolve = afterDays(daysOf(it))) }
    }

    /** «через 3 дня» без времени — в тот же час. */
    fun findInDays(q: String, consumed: List<IntRange>): Pair<IntRange, Int>? =
        inDays.first(q, consumed)?.let { it.range to daysOf(it) }

    private fun daysOf(match: MatchResult): Int {
        // Три порядка слов, в каждом пара «сколько» и «дней»; пусто во второй группе — это недели.
        val (amounts, days) = match.groupValues.drop(1).chunked(2).map { it[0] to it[1] }.unzip()
        val amount = amounts.joinToString("").toIntOrNull() ?: 1
        return if (days.any { it.isNotEmpty() }) amount else amount * DAYS_IN_WEEK
    }

    private fun afterDays(days: Int): (LocalDateTime, LocalTime) -> LocalDateTime? =
        { now, time -> now.toLocalDate().plusDays(days.toLong()).atTime(time) }

    /** «Сегодня в 8», сказанное днём, — это 20:00; если прошло и оно, остаётся завтра. */
    private fun today(now: LocalDateTime, time: LocalTime): LocalDateTime {
        val at = now.toLocalDate().atTime(time)
        if (at > now) return at
        val evening = if (time.hour in 1..11) at.plusHours(HALF_DAY) else at
        return if (evening > now) evening else at.plusDays(1)
    }

    private fun calendarDate(q: String, consumed: List<IntRange>, dotIsDate: Boolean): DayMatch? {
        isoDate.first(q, consumed)?.let { match ->
            val (year, month, day) = match.destructured
            return DayMatch(match.range) { _, time -> date(year.toInt(), month.toInt(), day.toInt())?.atTime(time) }
        }
        dayMonth.first(q, consumed)?.let { match ->
            val (day, month, year) = match.destructured
            return onDate(match.range, day.toInt(), monthOf(month), year.toIntOrNull())
        }
        monthDay.first(q, consumed)?.let { match ->
            val (month, day) = match.destructured
            return onDate(match.range, day.toInt(), monthOf(month), null)
        }
        if (!dotIsDate) return null
        return dotDate.first(q, consumed) { it.groupValues[2].toInt() in 1..MONTHS && it.groupValues[1].toInt() in 1..MAX_DAY }
            ?.let { match ->
                val (day, month, year) = match.destructured
                onDate(match.range, day.toInt(), month.toInt(), year.toIntOrNull())
            }
    }

    private fun monthOf(name: String): Int = monthNames.indexOfFirst { name in it.split('|') } + 1

    /** Год не назвали — ближайшая такая дата: «5 января» в декабре — это следующий год. */
    private fun onDate(range: IntRange, day: Int, month: Int, year: Int?): DayMatch = DayMatch(range) { now, time ->
        if (year != null) {
            date(year, month, day)?.atTime(time)
        } else {
            (now.year..now.year + LEAP_YEARS).firstNotNullOfOrNull { y -> date(y, month, day)?.atTime(time)?.takeIf { it > now } }
        }
    }

    private fun date(year: Int, month: Int, day: Int): LocalDate? =
        try {
            LocalDate.of(year, month, day)
        } catch (_: DateTimeException) {
            null
        }

    private fun nextMonthDay(now: LocalDateTime, time: LocalTime, day: Int): LocalDateTime? =
        (0L..MONTHS).firstNotNullOfOrNull { ahead ->
            val month = YearMonth.from(now).plusMonths(ahead)
            if (month.isValidDay(day)) month.atDay(day).atTime(time).takeIf { it > now } else null
        }

    private fun weekly(q: String, consumed: List<IntRange>): DayMatch? {
        workdays.first(q, consumed)?.let { return onWeekdays(it.range, WORKDAYS) }
        weekends.first(q, consumed)?.let { return onWeekdays(it.range, WEEKEND) }
        byWeekdays.first(q, consumed)?.let { match ->
            return onWeekdays(match.range, setOf(DayOfWeek.of(byWeekdayStems.indexOf(match.groupValues[1]) + 1)))
        }
        val match = weekday.first(q, consumed) ?: return null
        val (next, every, name) = match.destructured
        val index = weekdayNames.indexOfFirst { names -> names.split('|').any { it.substringBefore("(?=") == name } }
        if (index < 0) return null
        val day = DayOfWeek.of(index + 1)
        if (every.isNotEmpty()) return onWeekdays(match.range, setOf(day))
        if (next.isEmpty()) return onWeekdays(match.range, setOf(day), ReminderRepeat.NONE)
        // «В следующую пятницу» — пятница следующей недели, даже если сегодня четверг.
        return DayMatch(match.range) { now, time ->
            now.toLocalDate().with(TemporalAdjusters.next(DayOfWeek.MONDAY)).with(TemporalAdjusters.nextOrSame(day)).atTime(time)
        }
    }

    private fun onWeekdays(
        range: IntRange,
        days: Set<DayOfWeek>,
        repeat: ReminderRepeat = ReminderRepeat.WEEKLY
    ): DayMatch = DayMatch(range, repeat) { now, time ->
        (0L..DAYS_IN_WEEK).firstNotNullOfOrNull { ahead ->
            now.toLocalDate().plusDays(ahead).atTime(time).takeIf { it > now && it.dayOfWeek in days }
        }
    }

    private val WORKDAYS = setOf(
        DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY
    )
    private val WEEKEND = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)
    private const val DAYS_IN_WEEK = 7
    private const val MONTHS = 12
    private const val MAX_DAY = 31
    private const val HALF_DAY = 12L

    /** 29 февраля бывает раз в четыре года, а на рубеже веков — раз в восемь. */
    private const val LEAP_YEARS = 8
}
