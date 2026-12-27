package com.omnix.server

import com.omnix.server.api.ApiErrorResponse
import com.omnix.server.api.MusicLinkResponse
import com.omnix.server.api.MusicSearchResponse
import com.omnix.server.auth.ClientTier
import com.omnix.server.auth.TierAuthorizer
import com.omnix.server.auth.TokenAuthenticator
import com.omnix.server.config.RateLimitConfig
import com.omnix.server.config.ValidationConfig
import com.omnix.server.http.HttpRequestContext
import com.omnix.server.http.HttpResponseContext
import com.omnix.server.http.MusicHttpHandler
import com.omnix.server.music.CatalogTrack
import com.omnix.server.music.MusicCatalog
import com.omnix.server.music.MusicFailureKind
import com.omnix.server.music.MusicKey
import com.omnix.server.music.MusicOutcome
import com.omnix.server.music.TrackLink
import com.omnix.server.music.YandexMusicCatalog
import com.omnix.server.observability.ConsoleStructuredLogger
import com.omnix.server.observability.Metrics
import com.omnix.server.provider.HttpTransport
import com.omnix.server.provider.HttpTransportResponse
import com.omnix.server.ratelimit.SlidingWindowRateLimiter
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** /v1/music/search и /v1/music/link: доступ, входные данные, коды отказов, журнал без слов и ключа. */
class MusicHttpHandlerTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val token = "test-client-token-abcdefghijklmnopqrstuvwxyz"
    private val log = StringBuilder()

    private class FakeCatalog(
        private val found: MusicOutcome<List<CatalogTrack>> =
            MusicOutcome.Ok(listOf(CatalogTrack("7", "Песня", listOf("Певица"), 200_000, "https://c.example/b", null))),
        private val linked: MusicOutcome<TrackLink> = MusicOutcome.Ok(TrackLink("https://f.example/7.mp3", 200_000))
    ) : MusicCatalog {
        val calls = mutableListOf<String>()
        override suspend fun search(query: String) = found.also { calls += query }
        override suspend fun link(trackId: String) = linked.also { calls += trackId }
    }

    private fun handler(
        catalog: MusicCatalog?,
        entitled: Boolean = true,
        rateLimit: RateLimitConfig = RateLimitConfig(perMinute = 100, perDay = 1000)
    ) = MusicHttpHandler(
        authenticator = TokenAuthenticator(mapOf(token to "android-1")) { ClientTier.FREE },
        authorizer = TierAuthorizer(),
        rateLimiter = SlidingWindowRateLimiter(rateLimit),
        validation = ValidationConfig(),
        logger = ConsoleStructuredLogger(sink = { log.append(it).append('\n') }),
        metrics = Metrics(),
        json = json,
        entitlementChecker = { entitled },
        catalog = catalog
    )

    private fun post(body: String, bearer: String? = token) = HttpRequestContext(
        method = "POST",
        path = "/v1/music/search",
        authorizationHeader = bearer?.let { "Bearer $it" },
        body = body,
        contentLength = body.length.toLong()
    )

    private fun HttpResponseContext.code() = json.decodeFromString(ApiErrorResponse.serializer(), body).error.code

    @Test
    fun `search and link answer with what the phone needs`() = runBlocking {
        val catalog = FakeCatalog()
        val found = handler(catalog).search(post("""{"query":" песня ","requestId":"r-1"}"""))
        assertEquals(200, found.status)
        val page = json.decodeFromString(MusicSearchResponse.serializer(), found.body)
        assertEquals("r-1", page.requestId)
        assertEquals("Певица", page.tracks.single().artists.single())

        val linked = handler(catalog).link(post("""{"trackId":"7"}"""))
        val link = json.decodeFromString(MusicLinkResponse.serializer(), linked.body)
        assertEquals("https://f.example/7.mp3", link.url)
        assertEquals(200_000L, link.soundMs)
        assertEquals("ссылку нельзя хранить по дороге", "no-store", linked.headers["Cache-Control"])
        assertEquals(listOf("песня", "7"), catalog.calls)
    }

    @Test
    fun `strangers and expired plans never reach the catalog`() = runBlocking {
        val catalog = FakeCatalog()
        assertEquals(401, handler(catalog).search(post("""{"query":"x"}""", bearer = null)).status)
        assertEquals(401, handler(catalog).link(post("""{"trackId":"7"}""", bearer = "wrong-".repeat(6))).status)
        assertEquals(402, handler(catalog, entitled = false).search(post("""{"query":"x"}""")).status)
        // Чужой не должен узнать даже то, подключена ли музыка.
        assertEquals(401, handler(null).search(post("""{"query":"x"}""", bearer = null)).status)
        assertTrue(catalog.calls.isEmpty())
    }

    @Test
    fun `without a key music is off with its own code`() = runBlocking {
        val search = handler(null).search(post("""{"query":"x"}"""))
        assertEquals(503, search.status)
        assertEquals("MUSIC_DISABLED", search.code())
        assertEquals("MUSIC_DISABLED", handler(null).link(post("""{"trackId":"7"}""")).code())
    }

    @Test
    fun `catalog failures keep their meaning`() = runBlocking {
        suspend fun codeOf(kind: MusicFailureKind): String {
            val catalog = FakeCatalog(MusicOutcome.Failed(kind), MusicOutcome.Failed(kind))
            val code = handler(catalog).search(post("""{"query":"x"}""")).code()
            assertEquals(code, handler(catalog).link(post("""{"trackId":"7"}""")).code())
            return code
        }
        assertEquals("MUSIC_REGION_BLOCKED", codeOf(MusicFailureKind.REGION_BLOCKED))
        assertEquals("MUSIC_TRACK_UNAVAILABLE", codeOf(MusicFailureKind.TRACK_UNAVAILABLE))
        assertEquals("MUSIC_PREVIEW_ONLY", codeOf(MusicFailureKind.PREVIEW_ONLY))
        assertEquals("MUSIC_UNAVAILABLE", codeOf(MusicFailureKind.KEY_REJECTED))
        assertEquals("MUSIC_UNAVAILABLE", codeOf(MusicFailureKind.UNAVAILABLE))
        assertTrue("владелец видит в журнале, что ключ устарел", "KEY_REJECTED" in log)
    }

    @Test
    fun `bad input is rejected before the catalog`() = runBlocking {
        val catalog = FakeCatalog()
        val long = "a".repeat(MusicHttpHandler.MAX_QUERY_CHARS + 1)
        listOf("""{"query":"  "}""", """{"query":"$long"}""", "не json").forEach {
            assertEquals(it, 400, handler(catalog).search(post(it)).status)
        }
        listOf("", "12a", "../7", "7&x=1", "٧", "1".repeat(21)).forEach {
            assertEquals(it, 400, handler(catalog).link(post("""{"trackId":"$it"}""")).status)
        }
        assertEquals(413, handler(catalog).search(post("x".repeat(41 * 1024))).status)
        assertTrue(catalog.calls.isEmpty())
    }

    @Test
    fun `a song about an address or a phone number is still a song`() = runBlocking {
        val catalog = FakeCatalog()
        val songs = listOf("Мой адрес Советский Союз", "Мой номер 245")
        songs.forEach { assertEquals(it, 200, handler(catalog).search(post("""{"query":"$it"}""")).status) }
        assertEquals(songs, catalog.calls)
    }

    @Test
    fun `one phone cannot ask too often`() = runBlocking {
        val h = handler(FakeCatalog(), rateLimit = RateLimitConfig(perMinute = 2, perDay = 1000))
        assertEquals(200, h.search(post("""{"query":"один"}""")).status)
        assertEquals(200, h.link(post("""{"trackId":"7"}""")).status)
        val limited = h.search(post("""{"query":"два"}"""))
        assertEquals(429, limited.status)
        assertTrue(limited.headers.getValue("Retry-After").toInt() > 0)
    }

    @Test
    fun `neither the key nor the song reach answers and the log`() = runBlocking {
        val secret = "fake-music-key-for-tests-000"
        listOf(200, 401, 403, 451, 500).forEach { status ->
            val echo = object : HttpTransport {
                override suspend fun post(
                    url: String, headers: Map<String, String>, body: String, connectTimeoutMs: Long, requestTimeoutMs: Long
                ) = error("не используется")

                // Худший случай: каталог повторяет в ответе наши же заголовки.
                override suspend fun get(
                    url: String, headers: Map<String, String>, connectTimeoutMs: Long, requestTimeoutMs: Long
                ) = HttpTransportResponse(status, """{"error":"$headers"}""")
            }
            val h = handler(YandexMusicCatalog(echo, MusicKey.parse(secret)!!))
            val answers = listOf(h.search(post("""{"query":"Тайная песня"}""")), h.link(post("""{"trackId":"7"}""")))
            answers.forEach { assertFalse(secret in it.body || secret in it.headers.toString()) }
        }
        assertFalse(secret in log)
        assertFalse("Тайная песня" in log)
    }
}
