package com.omnix.assistant.agent.media

/**
 * Подготовка запроса «включи песню X». Музыка — каталог Hiňlen (плеер внутри OMNIX,
 * [com.omnix.assistant.agent.media.hinlen.HinlenPlayer]); Яндекс Музыка убрана 2026-11-30.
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

    private val TOP_PHRASES = setOf(
        "топ", "top", "топ хинлен", "топ hinlen", "hinlen top", "hiňlen top", "top hiňlen", "топ 100", "top 100",
        "популярное", "популярные", "популярные песни", "хиты", "meşhur", "meşhur aýdymlar", "top aýdymlar"
    )

    private const val MAX_QUERY_CHARS = 200
}
