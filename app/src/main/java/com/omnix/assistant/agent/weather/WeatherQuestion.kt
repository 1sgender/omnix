package com.omnix.assistant.agent.weather

import java.time.DayOfWeek
import java.time.LocalDate

/** Где и на какой день спрашивают погоду: «погода завтра в Ашхабаде», «в субботу в Мары». */
data class WeatherQuestion(val place: String?, val daysAhead: Int) {

    companion object {
        private const val WEEK = 7
        private const val WORDS_TO_PLACE = 7
        private val PREPOSITIONS = setOf("в", "во", "in")
        private val OPENERS = setOf("а", "и", "омни", "скажи", "сегодня", "сейчас", "завтра", "послезавтра", "какая", "будет")
        private val SUBJECT = Regex("погод|weather|дожд|снег|гроз|ветер|жар|зонт|градус|холодно|тепло")

        /** После «в» бывает не только город: день, время, «в городе», «в интернете». */
        private val NOT_A_PLACE = Regex(
            "(?:понедельник|вторник|сред[уые]|четверг|пятниц|суббот|воскресень|выходн|обед|полдень|полночь|" +
                "течени|эт(?:от|у|и)$|ближайш|следующ|цел|город[е]?$|район|наш|мо[ейё]|интернет|гугл|яндекс|час|" +
                "январ|феврал|март|апрел|ма[ея]$|июн|июл|август|сентябр|октябр|ноябр|декабр|" +
                "дом[е]?$|семье$|мир[е]?$|душе$|голове$|отношени|the$|\\d).*"
        )

        private val WEEKDAYS = listOf(
            Regex("понедельник\\p{L}*") to DayOfWeek.MONDAY,
            Regex("вторник\\p{L}*") to DayOfWeek.TUESDAY,
            Regex("сред[ау]") to DayOfWeek.WEDNESDAY,
            Regex("четверг\\p{L}*") to DayOfWeek.THURSDAY,
            Regex("пятниц\\p{L}*") to DayOfWeek.FRIDAY,
            Regex("суббот\\p{L}*|выходн\\p{L}*") to DayOfWeek.SATURDAY,
            Regex("воскресень\\p{L}*") to DayOfWeek.SUNDAY
        )

        fun parse(text: String, today: LocalDate = LocalDate.now()): WeatherQuestion {
            val words = text.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
            return WeatherQuestion(place(words), daysAhead(words.map(::bare), today))
        }

        private fun place(words: List<String>): String? {
            val subject = words.indexOfFirst { SUBJECT.containsMatchIn(it) }
            // «погода хорошая, пойду в магазин»: за запятой уже другой разговор.
            val after = words.drop(subject + 1).take(WORDS_TO_PLACE).let { tail ->
                val end = tail.indexOfFirst { it.last() in ",;.!?" }
                if (end < 0) tail else tail.take(end + 1)
            }
            val glued = subject >= 0 && words[subject].last() in ",;.!?"
            // «В Мары какая погода»: город впереди — только в начале фразы, а не «что в новостях о погоде».
            val before = words.take(maxOf(subject, 0)).dropWhile { bare(it) in OPENERS }.take(2)
            return (if (glued) null else placeIn(after)) ?: placeIn(before)
        }

        private fun placeIn(words: List<String>): String? = words.zipWithNext()
            .filter { (before, _) -> bare(before) in PREPOSITIONS }
            .map { (_, word) -> bare(word) }
            .firstOrNull { it.length > 1 && !NOT_A_PLACE.matches(it) }

        private fun daysAhead(words: List<String>, today: LocalDate): Int = when {
            "послезавтра" in words -> 2
            "завтра" in words || "tomorrow" in words -> 1
            else -> words.firstNotNullOfOrNull { word -> WEEKDAYS.firstOrNull { it.first.matches(word) }?.second }
                ?.let { day -> Math.floorMod(day.value - today.dayOfWeek.value, WEEK) } ?: 0
        }

        private fun bare(word: String): String = word.trim { !it.isLetterOrDigit() && it != '-' }
    }
}
