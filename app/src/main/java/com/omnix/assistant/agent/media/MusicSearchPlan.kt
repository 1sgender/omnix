package com.omnix.assistant.agent.media

import com.omnix.assistant.agent.media.player.MusicTrack
import kotlin.random.Random

/**
 * Подготовка просьбы о музыке: песня, топ или стиль. Песню ищет [SongFinder], топ и стили — подборки
 * Hiňlen; играет всё [com.omnix.assistant.agent.media.player.MusicPlayer].
 */
object MusicSearchPlan {

    /** Подготовка запроса: пробелы, длина. null — искать нечего. */
    fun sanitize(raw: String?): String? =
        raw?.replace(Regex("\\s+"), " ")?.trim()?.take(MAX_QUERY_CHARS)?.takeIf { it.isNotEmpty() }

    /** «Включи топ», «топ Хинлен», «популярное» — популярные треки, а не поиск слова «топ». */
    fun isTopRequest(query: String): Boolean {
        val q = query.lowercase().replace(Regex("[^\\p{L}\\d ]"), " ").replace(Regex("\\s+"), " ").trim()
        return q in TOP_PHRASES
    }

    /**
     * Стиль запроса: явный от роутера (`style`) или угаданный по тексту, который прислал планировщик
     * («восточная музыка»). Если запрос — ровно один из поисковых запросов стиля («love», «jazz»),
     * это поиск песни с таким названием, а не стиль.
     */
    fun styleOf(query: String, explicitStyle: String?): MusicStyle? {
        explicitStyle?.let { name -> MusicStyle.values().firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } }
            ?.let { return it }
        val style = MusicStyle.fromQuery(query) ?: return null
        val plain = query.lowercase().trim()
        return style.takeUnless { s -> s.queries.any { it.equals(plain, ignoreCase = true) } }
    }

    /** Треки нескольких запросов стиля: по очереди из каждого списка, без повторов, затем перемешать. */
    fun mixStyleResults(lists: List<List<MusicTrack>>, random: Random = Random.Default): List<MusicTrack> {
        val seen = HashSet<String>()
        val seenTitles = HashSet<String>()
        val mixed = ArrayList<MusicTrack>()
        val maxLen = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (list in lists) {
                val track = list.getOrNull(i) ?: continue
                val titleKey = track.title.lowercase().trim() + "|" + track.artists.joinToString().lowercase()
                if (seen.add(track.id) && seenTitles.add(titleKey)) mixed.add(track)
            }
        }
        return mixed.shuffled(random).take(STYLE_QUEUE_SIZE)
    }

    private const val STYLE_QUEUE_SIZE = 40

    private val TOP_PHRASES = setOf(
        "топ", "top", "топ хинлен", "топ hinlen", "hinlen top", "hiňlen top", "top hiňlen", "топ 100", "top 100",
        "популярное", "популярные", "популярные песни", "хиты", "meşhur", "meşhur aýdymlar", "top aýdymlar"
    )

    private const val MAX_QUERY_CHARS = 200
}
