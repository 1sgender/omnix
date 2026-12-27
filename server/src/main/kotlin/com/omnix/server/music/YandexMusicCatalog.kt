package com.omnix.server.music

import com.omnix.server.provider.HttpTransport
import com.omnix.server.provider.HttpTransportResponse
import com.omnix.server.provider.TransportException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.time.Clock

/**
 * Яндекс Музыка от имени одного ключа сервера. Через сервер идут только список песен и ссылка:
 * сам звук телефон берёт у Яндекса, у сервера одно ядро и 2 ГБ памяти.
 */
class YandexMusicCatalog(
    private val transport: HttpTransport,
    private val key: MusicKey,
    private val baseUrl: String = YandexMusicProtocol.BASE_URL,
    private val clock: Clock = Clock.systemUTC()
) : MusicCatalog {

    private class CachedSearch(val storedAt: Long, val tracks: List<CatalogTrack>)

    private val searches = object : LinkedHashMap<String, CachedSearch>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSearch>?): Boolean =
            size > MAX_CACHED_SEARCHES
    }

    override suspend fun search(query: String): MusicOutcome<List<CatalogTrack>> {
        val cacheKey = query.trim().lowercase().replace(Regex("\\s+"), " ")
        val now = clock.millis()
        synchronized(searches) { searches[cacheKey] }
            ?.takeIf { now - it.storedAt < SEARCH_TTL_MS }
            ?.let { return MusicOutcome.Ok(it.tracks) }

        val url = baseUrl.toHttpUrl().newBuilder()
            .addPathSegment("search")
            .addQueryParameter("text", query)
            .addQueryParameter("nocorrect", "False")
            .addQueryParameter("type", "track")
            .addQueryParameter("page", "0")
            .addQueryParameter("playlist-in-best", "False")
            .build()
        val response = request(url) ?: return failed(MusicFailureKind.UNAVAILABLE)
        failureOf(response.status)?.let { return failed(it) }
        val tracks = YandexMusicProtocol.parseSearch(response.body, MAX_TRACKS)
            ?: return failed(MusicFailureKind.UNAVAILABLE)
        // Пустой ответ не запоминаем: песня могла не найтись из-за сбоя на той стороне.
        if (tracks.isNotEmpty()) synchronized(searches) { searches[cacheKey] = CachedSearch(now, tracks) }
        return MusicOutcome.Ok(tracks)
    }

    /** Ссылки не запоминаем: они протухают за минуты. */
    override suspend fun link(trackId: String): MusicOutcome<TrackLink> {
        val timestampSec = clock.millis() / 1000
        val url = baseUrl.toHttpUrl().newBuilder()
            .addPathSegment("get-file-info")
            .addQueryParameter("ts", timestampSec.toString())
            .addQueryParameter("trackId", trackId)
            .addQueryParameter("quality", YandexMusicProtocol.QUALITY)
            .addQueryParameter("codecs", YandexMusicProtocol.CODECS.joinToString(","))
            .addQueryParameter("transports", YandexMusicProtocol.TRANSPORT)
            .addQueryParameter("sign", YandexMusicProtocol.sign(timestampSec, trackId))
            .build()
        val response = request(url) ?: return failed(MusicFailureKind.UNAVAILABLE)
        // 403 на одну песню — нет прав на неё, а не плохой ключ: остальные могут играть.
        if (response.status == 403 || response.status == 404) return failed(MusicFailureKind.TRACK_UNAVAILABLE)
        failureOf(response.status)?.let { return failed(it) }
        if (YandexMusicProtocol.isPreview(response.body)) return failed(MusicFailureKind.PREVIEW_ONLY)
        val link = YandexMusicProtocol.parseLink(response.body)
            ?: return failed(MusicFailureKind.TRACK_UNAVAILABLE)
        return MusicOutcome.Ok(link)
    }

    private suspend fun request(url: HttpUrl): HttpTransportResponse? = try {
        transport.get(
            url = url.toString(),
            headers = mapOf(
                "Authorization" to key.authorizationHeader(),
                "User-Agent" to YandexMusicProtocol.USER_AGENT,
                YandexMusicProtocol.CLIENT_HEADER to YandexMusicProtocol.CLIENT_VALUE
            ),
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            requestTimeoutMs = REQUEST_TIMEOUT_MS
        )
    } catch (_: TransportException) {
        null
    }

    private fun failureOf(status: Int): MusicFailureKind? = when (status) {
        in 200..299 -> null
        401, 403 -> MusicFailureKind.KEY_REJECTED
        451 -> MusicFailureKind.REGION_BLOCKED
        else -> MusicFailureKind.UNAVAILABLE
    }

    private fun failed(kind: MusicFailureKind) = MusicOutcome.Failed(kind)

    companion object {
        const val MAX_TRACKS = 20
        const val MAX_CACHED_SEARCHES = 200
        const val SEARCH_TTL_MS = 10L * 60 * 1000

        // Телефон ждёт недолго и уходит ко второму каталогу: медленный ответ ему уже не нужен.
        private const val CONNECT_TIMEOUT_MS = 2_000L
        private const val REQUEST_TIMEOUT_MS = 4_000L
    }
}
