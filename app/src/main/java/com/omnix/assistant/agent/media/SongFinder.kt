package com.omnix.assistant.agent.media

import com.omnix.assistant.agent.media.hinlen.HinlenClient
import com.omnix.assistant.agent.media.hinlen.HlResult
import com.omnix.assistant.agent.media.player.MusicFailure
import com.omnix.assistant.agent.media.player.MusicPlayResult
import com.omnix.assistant.agent.media.player.MusicPlayer
import com.omnix.assistant.agent.media.player.MusicTrack
import com.omnix.assistant.agent.media.yandex.YandexMusicClient
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import javax.inject.Inject
import javax.inject.Singleton

/** Чем закончилась просьба включить песню. */
sealed interface SongResult {
    data class Started(val track: MusicTrack) : SongResult
    data object NotFound : SongResult
    data object Unavailable : SongResult
}

/**
 * «Включи песню X»: сначала Яндекс, потом Hiňlen. Во второй каталог идём по любой причине, по которой
 * первый не заиграл: нет такой песни, нашлась чужая, закрыт, отдаёт отрывок, нет связи. Азиатской и
 * туркменской музыки в Яндексе часто нет, поэтому очередь каждой просьбы — из одного каталога.
 */
@Singleton
class SongFinder @Inject constructor(
    private val yandex: YandexMusicClient,
    private val hinlen: HinlenClient,
    private val player: MusicPlayer
) {
    suspend fun play(query: String): SongResult {
        playFromYandex(query)?.let { return SongResult.Started(it) }
        return when (val found = findInHinlen(query)) {
            is HlResult.Ok -> when (val played = player.play(found.value)) {
                is MusicPlayResult.Started -> SongResult.Started(played.track)
                is MusicPlayResult.Failed -> SongResult.Unavailable
            }
            HlResult.NoResults -> SongResult.NotFound
            HlResult.Unavailable -> SongResult.Unavailable
        }
    }

    private suspend fun playFromYandex(query: String): MusicTrack? {
        val queue = yandex.search(query).filter { SongMatch.matches(query, it) }
        if (queue.isEmpty()) return null
        // Одна попытка: не заиграла нужная песня — её скорее даст второй каталог, чем следующая в списке.
        return when (val played = player.play(queue, attempts = 1)) {
            is MusicPlayResult.Started -> played.track
            is MusicPlayResult.Failed -> {
                if (played.failure == MusicFailure.BAD_SOUND) yandex.rest()
                null
            }
        }
    }

    /**
     * Песня или исполнитель: оба поиска сразу. Назвали исполнителя из каталога («мэдкид» → madk1d,
     * «джелил» → Jelil) — играем его треки; иначе — поиск по названию песни.
     */
    private suspend fun findInHinlen(query: String): HlResult<List<MusicTrack>> = coroutineScope {
        val songs = async { hinlen.search(query) }
        val artists = listOf(query, ArtistMatch.latin(query)).distinct()
            .map { q -> async { hinlen.searchArtists(q) } }
            .awaitAll().flatten().distinctBy { it.id }
        val artist = ArtistMatch.best(query, artists)
        val songResult = songs.await()
        val exactSong = (songResult as? HlResult.Ok)?.value?.take(3)
            ?.any { ArtistMatch.canonical(it.title) == ArtistMatch.canonical(query) } == true
        val exactArtist = artist != null && ArtistMatch.canonical(artist.name) == ArtistMatch.canonical(query)
        if (artist != null && (exactArtist || !exactSong)) {
            val byArtist = hinlen.artistTracks(artist.id)
            if (byArtist is HlResult.Ok) return@coroutineScope byArtist
        }
        onlyMatching(query, songResult)
    }

    private fun onlyMatching(query: String, found: HlResult<List<MusicTrack>>): HlResult<List<MusicTrack>> {
        if (found !is HlResult.Ok) return found
        val songs = found.value.filter { SongMatch.matches(query, it) }
        return if (songs.isEmpty()) HlResult.NoResults else HlResult.Ok(songs)
    }
}
