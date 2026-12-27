package com.omnix.assistant.agent.media

import com.omnix.assistant.agent.media.player.MusicTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Похожа ли найденная песня на просьбу: чужая хуже честного «не нашёл». */
class SongMatchTest {

    private fun matches(query: String, title: String, vararg artists: String) =
        SongMatch.matches(query, MusicTrack("1", title, artists.toList(), null, null))

    @Test
    fun `the asked song and artist are recognised in any spelling`() {
        assertTrue(matches("Barsam bolýamy", "Barsam bolýamy (feat. Mad Nazarow)", "Jelil"))
        assertTrue(matches("барсам болямы", "Barsam bolýamy", "Jelil"))
        assertTrue(matches("джелил", "Meňki", "Jelil"))
        assertTrue(matches("мэд кид", "Sen", "madk1d"))
        assertTrue(matches("Jelil Barsam bolýamy", "Barsam bolýamy", "Jelil"))
        assertTrue(matches("песня белые розы", "Белые розы", "Ласковый май"))
        assertTrue(matches("группа кино", "Пачка сигарет", "КИНО"))
    }

    @Test
    fun `foreign names written the russian way are recognised by consonants`() {
        assertTrue(matches("билли джин", "Billie Jean", "Michael Jackson"))
        assertTrue(matches("шейп оф ю", "Shape of You", "Ed Sheeran"))
        assertTrue(matches("титаника", "Titanic", "James Horner"))
        assertTrue(matches("бтс динамит", "Dynamite", "BTS"))
        assertTrue(matches("блэкпинк", "How You Like That", "BLACKPINK"))
    }

    @Test
    fun `someone else's song is not passed off as the asked one`() {
        assertFalse(matches("мэдкид", "Meňki", "Jelil"))
        assertFalse(matches("madkid", "Intro", "Madlib"))
        assertFalse(matches("восточный ветер", "Ветер", "Наутилус"))
        assertFalse(matches("джелил", "Julia", "The Beatles"))
        assertFalse(matches("Barsam bolýamy", "Bolero", "Balsam"))
        assertFalse(matches("gözel gyz", "Gel gör", "Azat"))
    }

    @Test
    fun `an empty request matches nothing`() {
        assertFalse(matches("", "Песня", "Певица"))
        assertFalse(matches("…", "Песня", "Певица"))
    }

    @Test
    fun `an excerpt is much shorter than the song`() {
        val song = MusicTrack("1", "Песня", emptyList(), durationMs = 200_000, coverUrl = null)
        assertTrue(song.isCutShort(30_000))
        assertFalse(song.isCutShort(190_000))
        // Длина неизвестна — не повод отказывать.
        listOf(null, 0L, -1L).forEach { assertFalse(song.isCutShort(it)) }
        assertEquals(false, song.copy(durationMs = null).isCutShort(30_000))
    }
}
