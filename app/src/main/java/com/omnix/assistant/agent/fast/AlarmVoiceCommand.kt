package com.omnix.assistant.agent.fast

/**
 * Будильник и таймер голосом без интернета: «разбуди меня в 6:30»,
 * «поставь будильник на 7 утра», «таймер на 30 секунд», «sagat 7-de oýar»,
 * «wake me up at 6:30», «set a timer for 5 minutes».
 *
 * Числа словами («в шесть тридцать») распознавание уже переводит в цифры
 * (AsrPostProcessor), поэтому здесь разбираются только цифры. Фраза должна
 * начинаться с команды: «какой будильник на 7?» сюда не попадает.
 * Чистая логика без Android: проверяется юнит-тестами.
 */
object AlarmVoiceCommand {

    const val TOOL_ID = "productivity.alarm_timer"

    sealed interface Command {
        data class Alarm(val hour: Int, val minute: Int) : Command
        data class Timer(val seconds: Int) : Command

        /** Выключить будильник; без времени — ближайший (или тот, что звонит). */
        data class CancelAlarm(val hour: Int?, val minute: Int) : Command
        data object CancelTimer : Command
    }

    private const val MAX_HOUR = 23
    private const val MAX_MINUTE = 59
    private const val NOON = 12
    private const val SECONDS_IN_MINUTE = 60
    private const val SECONDS_IN_HOUR = 3_600
    private const val MAX_TIMER_SECONDS = 86_400

    private const val L1 = "(?![\\p{L}\\p{N}])"
    private const val LEADING = "^(?:(?:омни|omni|окей|ok|okay|пожалуйста|please)[,\\s]+)*"
    private const val TIME = "(\\d{1,2})(?:[:.](\\d{2}))?"
    private const val MERIDIEM_RU = "(?:\\s*(?:часов|часа|час))?(?:\\s+(утра|вечера|дня|ночи))?"
    private const val MERIDIEM_EN = "(?:\\s*(am|pm|a\\.m\\.|p\\.m\\.))?"
    private const val TK_SUFFIX = "(?:['’-]?(?:da|de|a|e|ta|te))?"
    private const val RU_MINUTES = "(?:минут\\p{L}*|мин)"

    /**
     * Вопрос, отмена или отрицание — не команда поставить: «будильник в 7 не прозвенел».
     */
    private val NOT_A_COMMAND = Regex(
        "\\?|(?<![\\p{L}])(?:отмени|удали|убери|не|cancel|delete|remove|don't|not)(?![\\p{L}])"
    )

    /** «7 часов 30 минут» → «7:30», чтобы разбирать одним шаблоном времени. */
    private val HOURS_AND_MINUTES = Regex("(\\d{1,2})\\s*(?:часов|часа|час)\\s+(\\d{1,2})\\s*$RU_MINUTES$L1")

    private val ALARM_PATTERNS = listOf(
        // ru: «разбуди (меня) (завтра) (в|к) 6:30 (утра)», «поставь будильник на 7»
        Regex(
            LEADING + "(?:разбуди(?:те)?(?:\\s+меня)?|" +
                "(?:поставь|установи|заведи|включи|сделай)(?:те)?\\s+(?:мне\\s+)?будильник|будильник)" +
                "(?:\\s+(?:на\\s+)?(?:завтра|утром|утро))*\\s+(?:(?:в|к|на)\\s+)?" + TIME + MERIDIEM_RU + L1
        ),
        // en: «wake me (up) at 6:30 (am)», «set an alarm for 7 pm», «alarm for 7»
        Regex(
            LEADING + "(?:wake\\s+me(?:\\s+up)?(?:\\s+tomorrow)?\\s+at|" +
                "(?:set\\s+(?:an?\\s+|the\\s+|my\\s+)?)?alarm\\s+(?:for|at))\\s+" + TIME + MERIDIEM_EN + L1
        ),
        // tk: «(meni) sagat 6:30-da oýar», «oýar meni sagat 7-de»
        Regex(LEADING + "(?:meni\\s+)?(?:ertir\\s+)?(?:sagat|saat)\\s+" + TIME + TK_SUFFIX + "\\s+(?:meni\\s+)?oýar\\p{L}*"),
        Regex(LEADING + "oýar\\p{L}*\\s+(?:meni\\s+)?(?:ertir\\s+)?(?:sagat|saat)\\s+" + TIME + L1)
    )

    private const val UNIT = "(секунд\\p{L}*|сек|минут\\p{L}*|мин|час\\p{L}*|seconds?|secs?|minutes?|mins?|hours?|" +
        "sekunt\\p{L}*|minut\\p{L}*|sagat\\p{L}*)"

    private val TIMER_PATTERNS = listOf(
        // ru: «(поставь) таймер на 30 секунд», «таймер на 1 час 30 минут», «засеки 5 минут»
        Regex(
            LEADING + "(?:(?:(?:поставь|установи|заведи|запусти|включи|сделай)(?:те)?\\s+)?таймер(?:\\s+на)?|засеки)\\s+" +
                "(\\d{1,4})\\s*$UNIT(?:\\s+(\\d{1,2})\\s*$RU_MINUTES)?$L1"
        ),
        // en: «(set a) timer for 5 minutes»
        Regex(LEADING + "(?:set\\s+(?:an?\\s+|the\\s+)?)?timer\\s+for\\s+(\\d{1,4})\\s*$UNIT$L1"),
        // tk: «5 minutlyk taýmer goý», «taýmer 5 minut»
        Regex(LEADING + "(\\d{1,4})\\s*$UNIT\\s+taýmer\\p{L}*"),
        Regex(LEADING + "taýmer\\p{L}*\\s+(?:goý\\s+)?(\\d{1,4})\\s*$UNIT$L1")
    )

    /** «таймер на минуту», «таймер на час», «таймер на полчаса»: без числа. */
    private val TIMER_ONE_WORD = Regex(
        LEADING + "(?:(?:поставь|установи|заведи|запусти|включи)(?:те)?\\s+)?таймер\\s+на\\s+(минуту|час|полчаса)$L1"
    )

    private const val OFF_RU = "(?:отмени|выключи|отключи|убери|удали|сними)(?:те)?"
    private const val OFF_EN = "(?:cancel|turn\\s+off|switch\\s+off|dismiss|delete|remove|stop)"
    private const val OFF_TK = "(?:öçür|aýyr|ýatyr|goýbolsun\\s+et)\\p{L}*"

    /** «(отмени) (мой) будильник (на 7:05 утра)» и «будильник на 7 отмени»; время необязательно. */
    private val CANCEL_ALARM_PATTERNS = listOf(
        Regex("$LEADING$OFF_RU\\s+(?:(?:мой|этот|мне)\\s+)?будильник(?:\\s+(?:на|в)\\s+$TIME$MERIDIEM_RU)?$"),
        Regex("${LEADING}будильник(?:\\s+(?:на|в)\\s+$TIME$MERIDIEM_RU)?\\s+$OFF_RU$"),
        Regex("$LEADING$OFF_EN\\s+(?:(?:the|my|this)\\s+)?alarm(?:\\s+(?:for|at)\\s+$TIME$MERIDIEM_EN)?$"),
        Regex("$LEADING(?:sagat\\s+$TIME(?:['’-]?\\p{L}+)?\\s+)?budilnigi\\s+$OFF_TK$")
    )
    private val CANCEL_TIMER = Regex(
        "$LEADING(?:$OFF_RU\\s+(?:(?:мой|этот)\\s+)?таймер|таймер\\s+$OFF_RU|" +
            "$OFF_EN\\s+(?:(?:the|my|this)\\s+)?timer|taýmeri\\s+$OFF_TK)$"
    )

    private fun parseCancel(q: String): Command? {
        if (CANCEL_TIMER.matches(q)) return Command.CancelTimer
        val match = CANCEL_ALARM_PATTERNS.firstNotNullOfOrNull { it.find(q) } ?: return null
        if (match.groupValues[1].isEmpty()) return Command.CancelAlarm(null, 0)
        return clock(match)?.let { Command.CancelAlarm(it.hour, it.minute) }
    }

    /** Фраза → будильник или таймер; null — это не такая команда. */
    fun parse(query: String): Command? {
        val q = query.lowercase().trim()
        parseCancel(q.trimEnd('.', '!', ' '))?.let { return it }
        if (q.isEmpty() || NOT_A_COMMAND.containsMatchIn(q)) return null
        return parseTimer(q) ?: parseAlarm(q)
    }

    private fun parseAlarm(raw: String): Command? {
        val q = HOURS_AND_MINUTES.replace(raw) { "${it.groupValues[1]}:${it.groupValues[2].padStart(2, '0')}" }
        for (regex in ALARM_PATTERNS) {
            return clock(regex.find(q) ?: continue)
        }
        return null
    }

    /** Время из групп 1–3 шаблона: часы, минуты, половина суток. */
    private fun clock(match: MatchResult): Command.Alarm? {
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].ifEmpty { "0" }.toIntOrNull() ?: return null
        val adjusted = when (match.groupValues.getOrNull(3).orEmpty()) {
            "pm", "p.m.", "вечера", "дня" -> if (hour in 1 until NOON) hour + NOON else hour
            "am", "a.m.", "утра", "ночи" -> if (hour == NOON) 0 else hour
            else -> hour
        }
        return if (adjusted in 0..MAX_HOUR && minute in 0..MAX_MINUTE) Command.Alarm(adjusted, minute) else null
    }

    private fun parseTimer(q: String): Command? {
        TIMER_ONE_WORD.find(q)?.let { match ->
            val seconds = when (match.groupValues[1]) {
                "час" -> SECONDS_IN_HOUR
                "полчаса" -> SECONDS_IN_HOUR / 2
                else -> SECONDS_IN_MINUTE
            }
            return Command.Timer(seconds)
        }
        for (regex in TIMER_PATTERNS) {
            val match = regex.find(q) ?: continue
            val amount = match.groupValues[1].toIntOrNull() ?: return null
            val extraMinutes = match.groupValues.getOrNull(3)?.toIntOrNull() ?: 0
            val seconds = amount * unitSeconds(match.groupValues[2]) + extraMinutes * SECONDS_IN_MINUTE
            return if (seconds in 1..MAX_TIMER_SECONDS) Command.Timer(seconds) else null
        }
        return null
    }

    private fun unitSeconds(unit: String): Int = when {
        unit.startsWith("сек") || unit.startsWith("sec") || unit.startsWith("sek") -> 1
        unit.startsWith("час") || unit.startsWith("hour") || unit.startsWith("sagat") -> SECONDS_IN_HOUR
        else -> SECONDS_IN_MINUTE
    }
}
