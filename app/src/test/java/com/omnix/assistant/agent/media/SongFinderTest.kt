package com.omnix.assistant.agent.media

import com.omnix.assistant.agent.media.hinlen.HinlenClient
import com.omnix.assistant.agent.media.hinlen.HlArtist
import com.omnix.assistant.agent.media.hinlen.HlResult
import com.omnix.assistant.agent.media.player.MusicFailure
import com.omnix.assistant.agent.media.player.MusicPlayResult
import com.omnix.assistant.agent.media.player.MusicPlayer
import com.omnix.assistant.agent.media.player.MusicTrack
import com.omnix.assistant.agent.media.yandex.YandexMusicClient
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** Порядок каталогов: сначала Яндекс, при любой его неудаче — Hiňlen, отказ — только если нет в обоих. */
class SongFinderTest {

    private val yandex = mockk<YandexMusicClient>(relaxed = true)
    private val hinlen = mockk<HinlenClient>()
    private val player = mockk<MusicPlayer>()
    private val finder = SongFinder(yandex, hinlen, player)

    private val yandexSong = MusicTrack("7", "Barsam bolýamy", listOf("Jelil"), 200_000, null)
    private val foreignSong = MusicTrack("8", "Bolero", listOf("Balsam"), 200_000, null)
    private val hinlenSong = yandexSong.copy(id = "378201", streamUrl = "https://api.hinlen.com/uploads/x/p.m3u8")

    @Before
    fun setUp() {
        coEvery { hinlen.searchArtists(any()) } returns emptyList()
        coEvery { hinlen.search(any()) } returns HlResult.Ok(listOf(hinlenSong))
        coEvery { player.play(listOf(hinlenSong), any()) } returns MusicPlayResult.Started(hinlenSong)
    }

    private fun play(query: String = "Barsam bolýamy") = runBlocking { finder.play(query) }

    @Test
    fun `a song from Yandex plays and Hinlen is not even asked`() {
        coEvery { yandex.search("Barsam bolýamy") } returns listOf(foreignSong, yandexSong)
        coEvery { player.play(listOf(yandexSong), 1) } returns MusicPlayResult.Started(yandexSong)

        assertEquals(SongResult.Started(yandexSong), play())
        coVerify(exactly = 0) { hinlen.search(any()) }
        coVerify(exactly = 0) { hinlen.searchArtists(any()) }
    }

    @Test
    fun `nothing in Yandex or a foreign song leads to Hinlen`() {
        listOf(emptyList(), listOf(foreignSong)).forEach { found ->
            coEvery { yandex.search(any()) } returns found
            assertEquals(SongResult.Started(hinlenSong), play())
        }
        // Чужая песня не прозвучала ни на секунду.
        coVerify(exactly = 0) { player.play(match { foreignSong in it }, any()) }
    }

    @Test
    fun `a song Yandex refuses to give plays from Hinlen`() {
        coEvery { yandex.search(any()) } returns listOf(yandexSong)
        coEvery { player.play(listOf(yandexSong), 1) } returns MusicPlayResult.Failed(MusicFailure.NO_LINK)

        assertEquals(SongResult.Started(hinlenSong), play())
        // Почему нет ссылки, клиент уже разобрал сам: одна закрытая песня — не повод забыть про Яндекс.
        verify(exactly = 0) { yandex.rest() }
    }

    @Test
    fun `an excerpt or a dead link sends the next requests straight to Hinlen`() {
        coEvery { yandex.search(any()) } returns listOf(yandexSong)
        coEvery { player.play(listOf(yandexSong), 1) } returns MusicPlayResult.Failed(MusicFailure.BAD_SOUND)

        assertEquals(SongResult.Started(hinlenSong), play())
        verify(exactly = 1) { yandex.rest() }
    }

    @Test
    fun `stop pressed while the song was loading does not start another catalog`() {
        coEvery { yandex.search(any()) } returns listOf(yandexSong)
        coEvery { player.play(listOf(yandexSong), 1) } returns MusicPlayResult.Failed(MusicFailure.INTERRUPTED)

        assertEquals(SongResult.Unavailable, play())
        coVerify(exactly = 0) { hinlen.search(any()) }
        verify(exactly = 0) { yandex.rest() }
    }

    @Test
    fun `refusal comes only after both catalogs`() {
        coEvery { yandex.search(any()) } returns emptyList()
        coEvery { hinlen.search(any()) } returns HlResult.NoResults
        assertEquals(SongResult.NotFound, play())

        coEvery { hinlen.search(any()) } returns HlResult.Unavailable
        assertEquals(SongResult.Unavailable, play())

        coEvery { hinlen.search(any()) } returns HlResult.Ok(listOf(hinlenSong))
        coEvery { player.play(listOf(hinlenSong), any()) } returns MusicPlayResult.Failed(MusicFailure.BAD_SOUND)
        assertEquals(SongResult.Unavailable, play())
    }

    @Test
    fun `a foreign song from Hinlen is an honest not found`() {
        coEvery { yandex.search(any()) } returns emptyList()
        coEvery { hinlen.search(any()) } returns HlResult.Ok(listOf(foreignSong))
        assertEquals(SongResult.NotFound, play())
        coVerify(exactly = 0) { player.play(any(), any()) }
    }

    @Test
    fun `an artist Yandex does not know plays from the Hinlen catalog`() {
        val other = hinlenSong.copy(title = "Meňki", artists = listOf("madk1d"))
        coEvery { yandex.search(any()) } returns emptyList()
        coEvery { hinlen.search(any()) } returns HlResult.NoResults
        coEvery { hinlen.searchArtists("medkid") } returns listOf(HlArtist(6428, "madk1d"))
        coEvery { hinlen.artistTracks(6428) } returns HlResult.Ok(listOf(other))
        coEvery { player.play(listOf(other), any()) } returns MusicPlayResult.Started(other)

        assertEquals(SongResult.Started(other), play("мэдкид"))
    }
}
