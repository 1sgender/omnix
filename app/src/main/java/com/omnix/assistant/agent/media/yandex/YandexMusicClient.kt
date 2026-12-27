package com.omnix.assistant.agent.media.yandex

import android.os.SystemClock
import com.omnix.assistant.agent.media.player.MusicTrack
import com.omnix.assistant.agent.media.player.TrackLinks
import com.omnix.assistant.data.remote.OmnixApiClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Музыка Яндекса через сервер OMNIX. Причина отказа человеку не важна: при любой играет второй
 * каталог. Важно не ждать закрытый Яндекс на каждой просьбе, поэтому о нём помнят [REST_MS].
 */
@Singleton
class YandexMusicClient internal constructor(
    private val server: OmnixApiClient,
    private val nowMs: () -> Long
) : TrackLinks {

    @Inject
    constructor(server: OmnixApiClient) : this(server, SystemClock::elapsedRealtime)

    /** До какого времени Яндекс не спрашиваем; null — отвечает. */
    @Volatile
    private var restUntilMs: Long? = null

    /** Пустой список — не нашлось или Яндекс недоступен. */
    suspend fun search(query: String): List<MusicTrack> {
        if (restUntilMs?.let { nowMs() < it } == true) return emptyList()
        val body = ask(YandexMusicProtocol.SEARCH_PATH, YandexMusicProtocol.searchRequest(query)) ?: return emptyList()
        return YandexMusicProtocol.parseSearch(body) ?: emptyList<MusicTrack>().also { rest() }
    }

    /** Очередь уже играет, поэтому ссылку спрашиваем всегда, даже когда поиск отдыхает. */
    override suspend fun link(track: MusicTrack): String? {
        val body = ask(YandexMusicProtocol.LINK_PATH, YandexMusicProtocol.linkRequest(track.id)) ?: return null
        val link = YandexMusicProtocol.parseLink(body)
        // Отрывок отдают, когда у ключа нет подписки: с остальными песнями будет то же самое.
        if (link == null || track.isCutShort(link.soundMs)) {
            rest()
            return null
        }
        return link.url
    }

    /** Яндекс не играет: ближайшие [REST_MS] просьбы сразу идут во второй каталог. */
    fun rest() {
        restUntilMs = nowMs() + REST_MS
    }

    /** Тело удачного ответа; null — отказ или нет связи. */
    private suspend fun ask(path: String, payload: String): String? {
        val reply = server.post(path, payload, TIMEOUT_SECONDS)
        if (reply != null && reply.code == HTTP_OK) {
            restUntilMs = null
            return reply.body
        }
        if (reply == null || !YandexMusicProtocol.isPassing(reply.body)) rest()
        return null
    }

    internal companion object {
        const val REST_MS = 10L * 60 * 1000

        /** Дольше ждать нельзя: впереди ещё второй каталог, а человек слушает тишину. */
        private const val TIMEOUT_SECONDS = 7L
        private const val HTTP_OK = 200
    }
}
