package com.omnix.assistant.agent.memory.v2

import java.util.Calendar
import java.util.TimeZone

/**
 * Время события из фразы: «вчера», «неделю назад», «месяц назад», «в 2020
 * году», «düýn», «bir aý öň», «a week ago», «in 2020». Нет выражения — null:
 * время события не придумывается (тогда известна только дата, когда OMNIX узнал).
 */
object TimeExpressions {

    private const val DAY = 24L * 60 * 60 * 1000

    private val NUMBER_WORDS = mapOf(
        "один" to 1, "одну" to 1, "одна" to 1, "два" to 2, "две" to 2, "три" to 3, "четыре" to 4, "пять" to 5,
        "шесть" to 6, "семь" to 7, "восемь" to 8, "девять" to 9, "десять" to 10, "пару" to 2, "несколько" to 3,
        "bir" to 1, "iki" to 2, "üç" to 3, "uc" to 3, "dört" to 4, "dort" to 4, "bäş" to 5, "bas" to 5, "alty" to 6,
        "ýedi" to 7, "yedi" to 7, "sekiz" to 8, "dokuz" to 9, "on" to 10,
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "couple" to 2, "few" to 3
    )

    private val UNIT_DAYS = listOf(
        Regex("^(дн|день|дня|дней|сутк|gün|gun|day)") to 1L,
        Regex("^(недел|hepde|week)") to 7L,
        Regex("^(месяц|месяца|месяцев|aý|ay|month)") to 30L,
        Regex("^(год|года|лет|ýyl|yyl|year)") to 365L
    )

    private val AGO = Regex("(?<![\\p{L}\\d])(?:(\\d{1,3}|\\p{L}+)\\s+)?(\\p{L}+)\\s+(назад|öň|ozal|ago)(?![\\p{L}])")
    private val YEAR = Regex("(?<![\\d])(19[5-9]\\d|20[0-4]\\d)(?![\\d])")

    /**
     * @return время события в мс или null, если в тексте нет указания времени.
     */
    fun eventTime(text: String, nowMs: Long): Long? {
        val t = MemoryText.normalize(text)
        val words = MemoryText.words(t)
        when {
            words.any { it == "позавчера" } -> return nowMs - 2 * DAY
            words.any { it == "вчера" || it == "düýn" || it == "duyn" || it == "yesterday" } -> return nowMs - DAY
            words.any { it == "сегодня" || it == "şu" && words.contains("gün") || it == "today" } -> return nowMs
        }
        if (Regex("(в прошлом месяце|geçen aý|gecen ay|last month)").containsMatchIn(t)) return nowMs - 30 * DAY
        if (Regex("(на прошлой неделе|geçen hepde|gecen hepde|last week)").containsMatchIn(t)) return nowMs - 7 * DAY
        if (Regex("(в прошлом году|geçen ýyl|gecen yyl|last year)").containsMatchIn(t)) return nowMs - 365 * DAY

        AGO.find(t)?.let { m ->
            val count = m.groupValues[1].let { it.toIntOrNull() ?: NUMBER_WORDS[it] ?: 1 }
            val unit = m.groupValues[2]
            val days = UNIT_DAYS.firstOrNull { (re, _) -> re.containsMatchIn(unit) }?.second
            if (days != null) return nowMs - count * days * DAY
        }
        YEAR.find(t)?.let { m ->
            // Год без месяца — 1 января этого года (UTC): точнее сказать нельзя.
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            cal.clear()
            cal.set(m.value.toInt(), Calendar.JANUARY, 1)
            if (cal.timeInMillis <= nowMs) return cal.timeInMillis
        }
        return null
    }

    /** Фраза о прошлом: «раньше», «жил», «used to», «öň» — для поиска исторических фактов. */
    fun asksAboutPast(text: String): Boolean =
        Regex("(раньше|прежде|до этого|в прошлом|когда-то|был[аи]? |жил[аи]? |работал[аи]? |öň|ozal|öňki|onki|previous|before|used to|in the past|did i)")
            .containsMatchIn(MemoryText.normalize(text) + " ")
}
