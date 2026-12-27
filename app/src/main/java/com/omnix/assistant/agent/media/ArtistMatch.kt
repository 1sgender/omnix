package com.omnix.assistant.agent.media

import com.omnix.assistant.agent.media.hinlen.HlArtist

/**
 * «Включи мэдкид», «включи джелил» — это исполнитель, а не песня. Поиск Hiňlen по трекам ищет
 * только в названиях песен: «мэдкид» находил «Meňki», «династия» — чужой трек с этим словом в
 * имени соавтора (владелец 13.12). Здесь решаем, назвал ли человек исполнителя из каталога:
 * сравниваем имена в одном латинском написании с допуском на одну-две буквы.
 */
object ArtistMatch {

    /** Подходящий исполнитель из найденных или null — тогда ищем по названию песни. */
    fun best(query: String, artists: List<HlArtist>): HlArtist? {
        val q = canonical(query)
        if (q.length < MIN_LENGTH) return null
        val qWords = words(query)
        return artists.firstOrNull { artist ->
            val name = canonical(artist.name)
            close(q, name) || startsWithWords(qWords, words(artist.name))
        }
    }

    /** Латиница для поиска исполнителя в каталоге: «джелил» → «jelil», «мэдкид» → «medkid». */
    fun latin(text: String): String = buildString {
        text.lowercase().forEach { c -> append(CYRILLIC[c] ?: TURKMEN[c] ?: c.toString()) }
    }.replace("dzh", "j")

    /** Одно написание для сравнения: латиница, «madk1d» = «madkid», без пробелов и знаков. */
    internal fun canonical(text: String): String =
        latin(text).map { DIGITS[it] ?: it }.joinToString("").filter { it.isLetterOrDigit() }

    internal fun words(text: String): List<String> =
        latin(text).split(Regex("[^\\p{L}\\d]+")).filter { it.isNotEmpty() }.map(::canonical)

    /** «династия» = «Династия Шанхая»: запрос — первые слова имени, и не короче [MIN_PREFIX]. */
    private fun startsWithWords(query: List<String>, name: List<String>): Boolean =
        query.isNotEmpty() && query.size < name.size && query.joinToString("").length >= MIN_PREFIX &&
            query.indices.all { query[it] == name[it] }

    internal fun close(a: String, b: String): Boolean {
        val allowed = when {
            maxOf(a.length, b.length) >= LONG_NAME -> 2
            maxOf(a.length, b.length) >= MIN_LENGTH + 1 -> 1
            else -> 0
        }
        return kotlin.math.abs(a.length - b.length) <= allowed && distance(a, b) <= allowed
    }

    private fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            prev = cur
        }
        return prev[b.length]
    }

    private const val MIN_LENGTH = 4
    private const val LONG_NAME = 9
    private const val MIN_PREFIX = 6

    private val DIGITS = mapOf('1' to 'i', '0' to 'o')

    private val TURKMEN = mapOf(
        'ä' to "a", 'ç' to "ch", 'ň' to "n", 'ö' to "o", 'ş' to "sh", 'ü' to "u", 'ý' to "y", 'ž' to "zh"
    )

    private val CYRILLIC = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "e", 'ж' to "zh",
        'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o",
        'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "ts",
        'ч' to "ch", 'ш' to "sh", 'щ' to "sh", 'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu",
        'я' to "ya", 'ә' to "a", 'ө' to "o", 'ү' to "u", 'ң' to "n", 'җ' to "j"
    )
}
