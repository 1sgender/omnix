package com.omnix.assistant.agent.media.hinlen

import com.omnix.assistant.agent.media.player.MusicTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Итог сетевого шага Hiňlen. */
sealed interface HlResult<out T> {
    data class Ok<T>(val value: T) : HlResult<T>
    data object NoResults : HlResult<Nothing>
    data object Unavailable : HlResult<Nothing>
}

/** Клиент API Hiňlen: поиск треков и топ. Звук играет общий плеер
 * [com.omnix.assistant.agent.media.player.MusicPlayer] по ссылке из [HinlenProtocol.streamUrl]. */
@Singleton
class HinlenClient internal constructor(
    private val http: OkHttpClient,
    private val baseUrl: String
) {
    @Inject
    constructor() : this(
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            // Через VPN сервис отвечает за 6–9 с (замер 24.12): с пределом 8 с музыка была «недоступна».
            // Три запроса подряд всё ещё укладываются в бюджет media-инструмента (50 с).
            .callTimeout(15, TimeUnit.SECONDS)
            .build(),
        HinlenProtocol.BASE_URL
    )

    suspend fun search(query: String, limit: Int = PAGE_SIZE): HlResult<List<MusicTrack>> {
        val url = baseUrl.toHttpUrl().newBuilder()
            .addPathSegments("api/v1/track/")
            .addQueryParameter("search", query)
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("page", "1")
            .build()
        return when (val body = get(url)) {
            is HlResult.Ok -> HinlenProtocol.playableQueue(HinlenProtocol.parseSearch(body.value).tracks, limit)
                .let { if (it.isEmpty()) HlResult.NoResults else HlResult.Ok(it) }
            HlResult.NoResults -> HlResult.NoResults
            HlResult.Unavailable -> HlResult.Unavailable
        }
    }

    /** Исполнители по имени; ошибка сети — пустой список (тогда ищем по названию песни). */
    suspend fun searchArtists(query: String, limit: Int = ARTIST_LIMIT): List<HlArtist> {
        val url = baseUrl.toHttpUrl().newBuilder()
            .addPathSegments("api/v1/artist/")
            .addQueryParameter("search", query)
            .addQueryParameter("limit", limit.toString())
            .build()
        return (get(url) as? HlResult.Ok)?.let { HinlenProtocol.parseArtists(it.value) }.orEmpty()
    }

    /** Треки исполнителя из каталога. */
    suspend fun artistTracks(artistId: Long, limit: Int = PAGE_SIZE): HlResult<List<MusicTrack>> {
        val url = baseUrl.toHttpUrl().newBuilder()
            .addPathSegments("api/v1/track/")
            .addQueryParameter("artist_id", artistId.toString())
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("page", "1")
            .build()
        return when (val body = get(url)) {
            is HlResult.Ok -> HinlenProtocol.playableQueue(HinlenProtocol.parseSearch(body.value).tracks, limit)
                .let { if (it.isEmpty()) HlResult.NoResults else HlResult.Ok(it) }
            HlResult.NoResults -> HlResult.NoResults
            HlResult.Unavailable -> HlResult.Unavailable
        }
    }

    suspend fun top(): HlResult<List<MusicTrack>> {
        val url = baseUrl.toHttpUrl().newBuilder().addPathSegments("api/v1/top-tracks/").build()
        return when (val body = get(url)) {
            is HlResult.Ok -> HinlenProtocol.playableQueue(HinlenProtocol.parseTop(body.value), TOP_SIZE)
                .let { if (it.isEmpty()) HlResult.NoResults else HlResult.Ok(it) }
            HlResult.NoResults -> HlResult.NoResults
            HlResult.Unavailable -> HlResult.Unavailable
        }
    }

    private suspend fun get(url: okhttp3.HttpUrl): HlResult<String> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("Referer", HinlenProtocol.REFERER).build()
        try {
            http.newCall(request).execute().use { response ->
                when {
                    response.code == 404 -> HlResult.NoResults
                    !response.isSuccessful -> HlResult.Unavailable
                    else -> HlResult.Ok(response.body?.string().orEmpty())
                }
            }
        } catch (_: IOException) {
            HlResult.Unavailable
        }
    }

    private companion object {
        const val PAGE_SIZE = 20
        const val TOP_SIZE = 100
        const val ARTIST_LIMIT = 6
    }
}
