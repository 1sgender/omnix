package com.omnix.assistant.agent.media

import com.omnix.assistant.agent.media.hinlen.HinlenProtocol
import com.omnix.assistant.agent.media.hinlen.HlArtist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtistMatchTest {

    private val madkid = HlArtist(27007, "madk1d")
    private val dynasty = HlArtist(31603, "Династия Шанхая")
    private val jelil = HlArtist(293, "Jelil")

    @Test
    fun `artist said by ear in cyrillic is found`() {
        assertEquals(madkid, ArtistMatch.best("мэдкид", listOf(madkid, HlArtist(892, "Маша и медведь"))))
        assertEquals(madkid, ArtistMatch.best("madkid", listOf(madkid)))
        assertEquals(jelil, ArtistMatch.best("джелил", listOf(jelil)))
        assertEquals(dynasty, ArtistMatch.best("династия", listOf(dynasty)))
    }

    @Test
    fun `unrelated artists from fuzzy search are not taken`() {
        assertNull(ArtistMatch.best("мэдкид", listOf(HlArtist(892, "Маша и медведь"), HlArtist(9005, "Matt Medved"))))
        assertNull(ArtistMatch.best("madkid", listOf(HlArtist(6429, "Madlib"), HlArtist(12808, "Maddix"))))
        assertNull(ArtistMatch.best("ты", listOf(HlArtist(1, "Ты"))))
    }

    @Test
    fun `latin spelling is used to ask the catalog`() {
        assertEquals("jelil", ArtistMatch.latin("джелил"))
        assertEquals("medkid", ArtistMatch.latin("мэдкид"))
    }

    @Test
    fun `artist search page is parsed`() {
        val body = """{"status":"success","data":{"last_page":4,"total_count":20,"data":[
            {"id":27007,"name":"madk1d","image":null},{"id":6429,"name":"Madlib"},{"name":"no id"}]}}"""
        assertEquals(listOf(madkid, HlArtist(6429, "Madlib")), HinlenProtocol.parseArtists(body))
    }
}
