package com.omnix.assistant.agent.media.hinlen

import com.omnix.assistant.agent.media.player.MusicTrack
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * API Hiňlen (туркменская музыкальная платформа, hinlen.com) — доступ дал представитель
 * Hiňlen владельцу OMNIX (2026-11-30).
 *
 *  - поиск: GET /api/v1/track/?search=<запрос>&limit=20&page=1 → data.data[], data.last_page;
 *  - топ: GET /api/v1/top-tracks/ → data[].track;
 *  - звук: BASE_URL + path + "p.m3u8" (HLS), с заголовком Referer: https://hinlen.com/.
 *
 * Здесь только чистая логика (разбор ответов и ссылки), сеть — в [HinlenClient].
 */
data class HlTrack(
    val id: Long,
    val title: String,
    val artists: List<String>,
    val durationMs: Long?,
    /** Папка трека на сервере, например «/uploads/track/2026/10/10/<uuid>/». */
    val path: String,
    /** Полная обложка альбома (у Hiňlen 700×700) — для большого плеера и шторки. */
    val coverUrl: String?,
    /** Миниатюра 100×100 — для строк очереди. */
    val thumbUrl: String? = null
) {
    val artistLine: String get() = artists.joinToString(", ")
}

/** Исполнитель каталога: по id берутся его треки (`track/?artist_id=`). */
data class HlArtist(val id: Long, val name: String)

/** Страница поиска: треки и номер последней страницы. */
data class HlPage(val tracks: List<HlTrack>, val lastPage: Int)

object HinlenProtocol {
    const val BASE_URL = "https://api.hinlen.com"
    const val REFERER = "https://hinlen.com/"
    private const val PLAYLIST = "p.m3u8"

    /** Ссылка на HLS-плейлист трека; null — путь не похож на папку трека Hiňlen. */
    fun streamUrl(path: String): String? {
        val p = path.trim()
        if (!p.startsWith("/") || p.contains("..") || p.contains("://")) return null
        val dir = if (p.endsWith("/")) p else "$p/"
        return BASE_URL + dir + PLAYLIST
    }

    /** Без этого заголовка Hiňlen не отдаёт звук и обложки; другим сайтам он не нужен. */
    fun headersFor(url: String): Map<String, String> =
        if (url.startsWith("$BASE_URL/")) mapOf("Referer" to REFERER) else emptyMap()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseSearch(body: String): HlPage {
        val data = parseObject(body)?.obj("data") ?: return HlPage(emptyList(), 0)
        val tracks = data.arr("data")?.mapNotNull { (it as? JsonObject)?.toTrack() }.orEmpty()
        val last = (data["last_page"] as? JsonPrimitive)?.intOrNull ?: 0
        return HlPage(tracks, last)
    }

    /** Поиск исполнителей: GET /api/v1/artist/?search=<имя> → data.data[] {id, name}. */
    fun parseArtists(body: String): List<HlArtist> =
        parseObject(body)?.obj("data")?.arr("data")
            ?.mapNotNull { item ->
                val o = item as? JsonObject ?: return@mapNotNull null
                val id = (o["id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                val name = o.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                HlArtist(id, name)
            }
            .orEmpty()

    fun parseTop(body: String): List<HlTrack> =
        parseObject(body)?.arr("data")
            ?.mapNotNull { ((it as? JsonObject)?.get("track") as? JsonObject)?.toTrack() }
            .orEmpty()

    /** Очередь для плеера: не больше [limit] треков, без повторов и без треков без звука. */
    fun playableQueue(tracks: List<HlTrack>, limit: Int = 20): List<MusicTrack> =
        tracks.distinctBy { it.id }.mapNotNull { track ->
            streamUrl(track.path)?.let { url ->
                MusicTrack(
                    id = track.id.toString(),
                    title = track.title,
                    artists = track.artists,
                    durationMs = track.durationMs,
                    coverUrl = track.coverUrl,
                    thumbUrl = track.thumbUrl,
                    streamUrl = url
                )
            }
        }.take(limit)

    private fun parseObject(body: String): JsonObject? =
        try { json.parseToJsonElement(body) as? JsonObject } catch (_: Exception) { null }

    private fun JsonObject.toTrack(): HlTrack? {
        val id = (this["id"] as? JsonPrimitive)?.longOrNull ?: return null
        val title = str("name")?.takeIf { it.isNotBlank() } ?: return null
        val path = str("path")?.takeIf { it.isNotBlank() } ?: return null
        val artists = arr("artist")?.mapNotNull { (it as? JsonObject)?.str("name") }.orEmpty()
        val album = obj("album")
        return HlTrack(
            id = id,
            title = title,
            artists = artists,
            durationMs = (this["duration"] as? JsonPrimitive)?.longOrNull?.let { it * 1000 },
            path = path,
            // Миниатюра 100×100 на весь экран выглядела мылом (владелец 13.12) — большая обложка
            // берёт полную картинку, миниатюра остаётся для очереди.
            coverUrl = album?.str("image") ?: album?.str("image_thumbnail"),
            thumbUrl = album?.str("image_thumbnail") ?: album?.str("image")
        )
    }

    private fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject
    private fun JsonObject.arr(name: String): JsonArray? = this[name] as? JsonArray
    private fun JsonObject.str(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
}
