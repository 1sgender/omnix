package com.omnix.assistant.agent.media

import com.omnix.assistant.agent.media.player.MusicTrack

/**
 * Похожа ли найденная песня на просьбу. Большой каталог всегда что-нибудь отвечает, даже когда такой
 * песни у него нет; чужая песня хуже честного «не нашёл». Сравниваем как [ArtistMatch]: в одном
 * латинском написании, с допуском на опечатку распознавания.
 */
object SongMatch {

    fun matches(query: String, track: MusicTrack): Boolean {
        val whole = ArtistMatch.canonical(query)
        if (whole.isEmpty()) return false
        val names = track.artists + track.title
        if (names.any { ArtistMatch.close(whole, ArtistMatch.canonical(it)) }) return true

        val wanted = ArtistMatch.words(query).filterNot { it in SERVICE_WORDS }
        val known = names.flatMap(ArtistMatch::words)
        var recognised = false
        for (word in wanted) {
            val consonants = consonants(word)
            when {
                known.any { near(word, it) } -> recognised = true
                // Короткое слово в чужой записи («ю» — «you») ни за, ни против.
                word.length <= SHORT_WORD -> Unit
                consonants.length >= MIN_CONSONANTS && known.any { consonants(it) == consonants } ->
                    if (consonants.length >= SURE_CONSONANTS) recognised = true
                else -> return false
            }
        }
        return recognised
    }

    private fun near(asked: String, known: String): Boolean =
        ArtistMatch.close(asked, known) || (asked.length >= MIN_PREFIX && known.startsWith(asked))

    /** Русская запись чужого слова держится на согласных: «джин» и «jean», «шейп» и «shape». */
    private fun consonants(word: String): String {
        var folded = word
        SAME_SOUND.forEach { (from, to) -> folded = folded.replace(from, to) }
        return folded.replace(Regex("(.)\\1+"), "$1").filterNot { it in VOWELS }
    }

    private const val SHORT_WORD = 2
    private const val MIN_PREFIX = 4
    private const val MIN_CONSONANTS = 2

    /** Столько совпавших согласных случайными уже не бывают. */
    private const val SURE_CONSONANTS = 4
    private const val VOWELS = "aeiouy"

    private val SAME_SOUND = listOf(
        "zh" to "j", "ph" to "f", "ck" to "k", "th" to "t", "ch" to "4", "c" to "k", "q" to "k", "x" to "ks", "w" to "v"
    )

    /** Слова вокруг названия: в самой песне их может не быть. */
    private val SERVICE_WORDS = setOf(
        "pesnya", "pesnyu", "pesni", "trek", "muzyka", "muzyku", "gruppa", "gruppy", "ispolnitel", "ispolnitelya",
        "song", "track", "music", "aydym", "aydymy", "aydymyny", "sharky", "sharkysy", "feat", "ft"
    )
}
