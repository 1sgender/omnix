package com.omnix.assistant.agent.media.hinlen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HinlenProtocolTest {

    // Сокращённые настоящие ответы api.hinlen.com (2026-11-30).
    private val search = """{"status":"SUCCESS","data":{"last_page":12,"total_count":58,"data":[
        {"id":4737,"name":"Jelil","duration":283,"path":"/uploads/audio/3082afcb-ddf4/","album":{"name":"A","image_thumbnail":"https://api.hinlen.com/media/a.webp"},"artist":[{"id":293,"name":"Jelil"}]},
        {"id":4738,"name":"Без пути","duration":100,"artist":[]}
    ]},"error":null}"""

    private val top = """{"status":"SUCCESS","data":[{"track":{"id":378201,"name":"Barsam bolýamy (feat. Mad Nazarow)","duration":179,
        "path":"/uploads/track/2026/10/10/b1668d07-e29e-4274-a9df-424ae4f5adfe/","album":{"image":"https://api.hinlen.com/media/b.webp"},
        "artist":[{"name":"Jelil"},{"name":"Mad Nazarow"}]},"position":1,"status":"UP"}]}"""

    @Test
    fun `search page is parsed and tracks without audio are skipped`() {
        val page = HinlenProtocol.parseSearch(search)
        assertEquals(12, page.lastPage)
        assertEquals(1, page.tracks.size)
        val t = page.tracks[0]
        assertEquals(4737L, t.id)
        assertEquals("Jelil", t.artistLine)
        assertEquals(283_000L, t.durationMs)
        assertEquals("https://api.hinlen.com/media/a.webp", t.coverUrl)
        assertEquals("https://api.hinlen.com/media/a.webp", t.thumbUrl)
    }

    @Test
    fun `top tracks come from the track field`() {
        val tracks = HinlenProtocol.parseTop(top)
        assertEquals(1, tracks.size)
        assertEquals("Barsam bolýamy (feat. Mad Nazarow)", tracks[0].title)
        assertEquals("Jelil, Mad Nazarow", tracks[0].artistLine)
    }

    @Test
    fun `stream url is base plus path plus p_m3u8`() {
        assertEquals(
            "https://api.hinlen.com/uploads/track/2026/10/10/b1668d07-e29e-4274-a9df-424ae4f5adfe/p.m3u8",
            HinlenProtocol.streamUrl("/uploads/track/2026/10/10/b1668d07-e29e-4274-a9df-424ae4f5adfe/")
        )
        assertEquals("https://api.hinlen.com/uploads/x/p.m3u8", HinlenProtocol.streamUrl("/uploads/x"))
    }

    @Test
    fun `foreign or broken paths give no stream`() {
        assertNull(HinlenProtocol.streamUrl("https://evil.example/x/"))
        assertNull(HinlenProtocol.streamUrl("/uploads/../../etc/"))
        assertNull(HinlenProtocol.streamUrl("uploads/x/"))
    }

    @Test
    fun `queue for the player has ready addresses and no repeats`() {
        val tracks = HinlenProtocol.parseTop(top) + HinlenProtocol.parseTop(top) + HlTrack(1, "x", emptyList(), null, "bad", null)
        val queued = HinlenProtocol.playableQueue(tracks).single()
        assertEquals("378201", queued.id)
        assertEquals(HinlenProtocol.streamUrl(tracks.first().path), queued.streamUrl)
    }

    @Test
    fun `only Hinlen itself gets the referer`() {
        assertEquals(HinlenProtocol.REFERER, HinlenProtocol.headersFor("https://api.hinlen.com/media/a.webp")["Referer"])
        assertTrue(HinlenProtocol.headersFor("https://api.hinlen.com.evil.example/a").isEmpty())
        assertTrue(HinlenProtocol.headersFor("https://files.example/a.mp3").isEmpty())
    }

    @Test
    fun `broken json gives empty results`() {
        assertTrue(HinlenProtocol.parseSearch("not json").tracks.isEmpty())
        assertTrue(HinlenProtocol.parseTop("{}").isEmpty())
    }
}
