package com.omnix.assistant.agent.media.yandex

import com.omnix.assistant.agent.media.player.MusicTrack
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Временная ссылка на песню и длина звука по ней, если сервер её знает. */
internal data class YandexLink(val url: String, val soundMs: Long?)

/**
 * Разговор с сервером OMNIX про музыку Яндекса: `/v1/music/search` и `/v1/music/link`.
 * Ключ Яндекса есть только у сервера. Здесь чистый разбор, сеть — в [YandexMusicClient].
 */
internal object YandexMusicProtocol {
    const val SEARCH_PATH = "/v1/music/search"
    const val LINK_PATH = "/v1/music/link"

    @Serializable
    private data class SearchRequest(@SerialName("query") val query: String)

    @Serializable
    private data class LinkRequest(@SerialName("trackId") val trackId: String)

    @Serializable
    private data class Track(
        @SerialName("id") val id: String,
        @SerialName("title") val title: String,
        @SerialName("artists") val artists: List<String> = emptyList(),
        @SerialName("durationMs") val durationMs: Long? = null,
        @SerialName("coverUrl") val coverUrl: String? = null,
        @SerialName("thumbUrl") val thumbUrl: String? = null
    )

    @Serializable
    private data class SearchReply(@SerialName("tracks") val tracks: List<Track>)

    @Serializable
    private data class LinkReply(
        @SerialName("url") val url: String,
        @SerialName("soundMs") val soundMs: Long? = null
    )

    @Serializable
    private data class ErrorBody(@SerialName("code") val code: String)

    @Serializable
    private data class ErrorReply(@SerialName("error") val error: ErrorBody)

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Отказы про одну песню или одну минуту: следующую просьбу можно снова нести в Яндекс.
     * Все остальные — выключен, закрыт для страны, нет доступа — за минуту не проходят.
     */
    private val PASSING = setOf(
        "MUSIC_TRACK_UNAVAILABLE", "PRIVACY_POLICY_VIOLATION", "RATE_LIMITED", "SERVER_BUSY"
    )

    fun searchRequest(query: String): String = json.encodeToString(SearchRequest.serializer(), SearchRequest(query))

    fun linkRequest(trackId: String): String = json.encodeToString(LinkRequest.serializer(), LinkRequest(trackId))

    /** null — ответ непонятен. Адреса звука у песен нет: он берётся перед проигрыванием. */
    fun parseSearch(body: String): List<MusicTrack>? =
        decode { json.decodeFromString(SearchReply.serializer(), body) }?.tracks?.map {
            MusicTrack(it.id, it.title, it.artists, it.durationMs, it.coverUrl, it.thumbUrl)
        }

    fun parseLink(body: String): YandexLink? =
        decode { json.decodeFromString(LinkReply.serializer(), body) }
            ?.takeIf { it.url.startsWith("https://") }
            ?.let { YandexLink(it.url, it.soundMs) }

    fun isPassing(errorBody: String): Boolean =
        decode { json.decodeFromString(ErrorReply.serializer(), errorBody) }?.error?.code in PASSING

    private fun <T> decode(parse: () -> T): T? = try {
        parse()
    } catch (_: SerializationException) {
        null
    }
}
