package com.omnix.server.music

import com.omnix.server.config.ServerConfig
import com.omnix.server.provider.HttpTransport
import com.omnix.server.provider.HttpTransportResponse
import com.omnix.server.provider.ProviderFailureKind
import com.omnix.server.provider.TransportException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Разговор с каталогом Яндекса на поддельной сети: подпись, разбор, отказы, кеш, ключ. */
class YandexMusicCatalogTest {

    private val rawKey = "fake-music-key-for-tests-000"
    private val key = MusicKey.parse(rawKey)!!

    private class FakeTransport(private val answer: () -> HttpTransportResponse) : HttpTransport {
        val urls = mutableListOf<String>()
        var headers: Map<String, String> = emptyMap()

        override suspend fun post(
            url: String, headers: Map<String, String>, body: String, connectTimeoutMs: Long, requestTimeoutMs: Long
        ): HttpTransportResponse = error("каталог спрашивают только GET")

        override suspend fun get(
            url: String, headers: Map<String, String>, connectTimeoutMs: Long, requestTimeoutMs: Long
        ): HttpTransportResponse {
            urls += url
            this.headers = headers
            return answer()
        }
    }

    private class MovingClock(var now: Long) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(now)
    }

    private val searchBody = """{"result":{"tracks":{"results":[
        {"id":1234567,"title":"Песня","version":"Live","durationMs":201000,"available":true,
         "coverUri":"avatars.example/get-music-content/1/2/%%","artists":[{"name":"Первый"},{"name":"Вторая"}]},
        {"id":"1234567","title":"Повтор","artists":[]},
        {"id":"2","title":"Закрыта","available":false},
        {"id":"0a1b-чужой-файл","title":"Загружена человеком"},
        {"id":"3","title":"Без обложки","durationMs":0}
    ]}}}"""

    private fun linkBody(extra: String = "") =
        """{"result":{"downloadInfo":{"url":"https://files.example/a.mp3","transport":"raw",
            "size":4800000,"bitrate":192$extra}}}"""

    private fun transport(status: Int, body: String = "{}") = FakeTransport { HttpTransportResponse(status, body) }

    @Test
    fun `signature matches the desktop client`() {
        // Посчитано отдельно, другой программой: HMAC-SHA256 от «время+id+nq+mp3aac+raw».
        assertEquals("XAXzeTPVcNijH8G6yycqDsPRL1rI5aj/cVfoiAQdmmU", YandexMusicProtocol.sign(1_700_000_000, "1234567"))
    }

    @Test
    fun `search keeps playable songs with numeric ids`() = runBlocking {
        val transport = transport(200, searchBody)
        val tracks = (YandexMusicCatalog(transport, key).search("песня") as MusicOutcome.Ok).value

        assertEquals(listOf("1234567", "3"), tracks.map { it.id })
        val first = tracks.first()
        assertEquals("Песня (Live)", first.title)
        assertEquals(listOf("Первый", "Вторая"), first.artists)
        assertEquals(201_000L, first.durationMs)
        assertEquals("https://avatars.example/get-music-content/1/2/600x600", first.coverUrl)
        assertEquals("https://avatars.example/get-music-content/1/2/100x100", first.thumbUrl)
        assertNull(tracks.last().coverUrl)
        assertNull(tracks.last().durationMs)

        val url = transport.urls.single().toHttpUrl()
        assertEquals("api.music.yandex.net", url.host)
        assertEquals("песня", url.queryParameter("text"))
        assertEquals("OAuth $rawKey", transport.headers["Authorization"])
        assertEquals("YandexMusicDesktopAppWindows/5.95.0", transport.headers["X-Yandex-Music-Client"])
        assertFalse("ключ не должен попасть в адрес", rawKey in url.toString())
    }

    @Test
    fun `link request is signed and tells how long the sound is`() = runBlocking {
        val transport = transport(200, linkBody())
        val catalog = YandexMusicCatalog(transport, key, clock = MovingClock(1_700_000_000_000))
        val link = (catalog.link("1234567") as MusicOutcome.Ok).value

        assertEquals("https://files.example/a.mp3", link.url)
        assertEquals(200_000L, link.soundMs)
        val url = transport.urls.single().toHttpUrl()
        assertEquals("1234567", url.queryParameter("trackId"))
        assertEquals("1700000000", url.queryParameter("ts"))
        assertEquals("XAXzeTPVcNijH8G6yycqDsPRL1rI5aj/cVfoiAQdmmU", url.queryParameter("sign"))
    }

    @Test
    fun `encrypted and missing links are not playable`() = runBlocking {
        val bodies = listOf(
            linkBody(""","key":"abc""""), """{"result":{}}""", "не json",
            linkBody().replace("\"raw\"", "\"encraw\""), linkBody().replace("https://", "http://")
        )
        bodies.forEach { body ->
            val outcome = YandexMusicCatalog(transport(200, body), key).link("1")
            assertEquals(body, MusicOutcome.Failed(MusicFailureKind.TRACK_UNAVAILABLE), outcome)
        }
    }

    @Test
    fun `a preview instead of the song is told apart`() = runBlocking {
        val outcome = YandexMusicCatalog(transport(200, linkBody(""","preview":true""")), key).link("1")
        assertEquals(MusicOutcome.Failed(MusicFailureKind.PREVIEW_ONLY), outcome)
    }

    @Test
    fun `every refusal has its own reason`() = runBlocking {
        fun failed(kind: MusicFailureKind) = MusicOutcome.Failed(kind)
        suspend fun search(status: Int) = YandexMusicCatalog(transport(status), key).search("x")
        suspend fun link(status: Int) = YandexMusicCatalog(transport(status), key).link("1")

        assertEquals(failed(MusicFailureKind.REGION_BLOCKED), search(451))
        assertEquals(failed(MusicFailureKind.REGION_BLOCKED), link(451))
        assertEquals(failed(MusicFailureKind.KEY_REJECTED), search(401))
        assertEquals(failed(MusicFailureKind.KEY_REJECTED), search(403))
        assertEquals(failed(MusicFailureKind.KEY_REJECTED), link(401))
        assertEquals(failed(MusicFailureKind.TRACK_UNAVAILABLE), link(403))
        assertEquals(failed(MusicFailureKind.TRACK_UNAVAILABLE), link(404))
        assertEquals(failed(MusicFailureKind.UNAVAILABLE), search(500))
        assertEquals("заглушка вместо ответа", failed(MusicFailureKind.UNAVAILABLE), search(200))
        val down = FakeTransport { throw TransportException(ProviderFailureKind.TIMEOUT, "timeout") }
        assertEquals(failed(MusicFailureKind.UNAVAILABLE), YandexMusicCatalog(down, key).search("x"))
    }

    @Test
    fun `same search is not repeated for ten minutes and links are always fresh`() = runBlocking {
        val clock = MovingClock(0)
        val transport = transport(200, searchBody)
        val catalog = YandexMusicCatalog(transport, key, clock = clock)
        catalog.search("Песня  Первого")
        catalog.search(" песня первого ")
        assertEquals(1, transport.urls.size)
        clock.now = YandexMusicCatalog.SEARCH_TTL_MS
        catalog.search("песня первого")
        assertEquals(2, transport.urls.size)

        val links = transport(200, linkBody())
        YandexMusicCatalog(links, key, clock = clock).run { link("1"); link("1") }
        assertEquals(2, links.urls.size)
    }

    @Test
    fun `search memory is bounded and does not keep empty answers`() = runBlocking {
        val transport = transport(200, searchBody)
        val catalog = YandexMusicCatalog(transport, key, clock = MovingClock(0))
        repeat(YandexMusicCatalog.MAX_CACHED_SEARCHES + 1) { catalog.search("песня $it") }
        catalog.search("песня 0")
        assertEquals(YandexMusicCatalog.MAX_CACHED_SEARCHES + 2, transport.urls.size)

        val empty = transport(200, """{"result":{}}""")
        YandexMusicCatalog(empty, key).run { search("нет такой"); search("нет такой") }
        assertEquals(2, empty.urls.size)
    }

    @Test
    fun `key is never printed and a broken one switches music off`() {
        assertFalse(rawKey in key.toString())
        val config = ServerConfig.fromEnv { name -> if (name == "YANDEX_MUSIC_TOKEN") rawKey else null }
        assertEquals("OAuth $rawKey", config.yandexMusicKey?.authorizationHeader())
        assertFalse("настройки целиком могут попасть в журнал", rawKey in config.toString())

        assertNull(ServerConfig.fromEnv { null }.yandexMusicKey)
        listOf(null, "", "  ", "ключ", "с пробелом", "a\nb").forEach { assertNull(MusicKey.parse(it)) }
        assertTrue(MusicKey.parse(" $rawKey\n") != null)
    }
}
