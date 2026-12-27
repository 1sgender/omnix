package com.omnix.assistant.agent.media.yandex

import com.omnix.assistant.agent.media.player.MusicTrack
import com.omnix.assistant.core.network.CloudProcessingMonitor
import com.omnix.assistant.core.security.SecurityManager
import com.omnix.assistant.data.remote.OmnixApiClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Музыка Яндекса через сервер OMNIX: разбор, отказы и память о недоступности. Сеть поддельная. */
class YandexMusicClientTest {

    private lateinit var server: MockWebServer
    private var now = 1_000L
    private val accessToken = MutableStateFlow(TOKEN)
    private lateinit var client: YandexMusicClient

    private val song = MusicTrack("7", "Песня", listOf("Певица"), 200_000, null)

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        val security = object : SecurityManager {
            override fun getAccessToken(): String = accessToken.value
            override fun saveAccessToken(token: String) { accessToken.value = token }
            override fun clearAccessToken() { accessToken.value = "" }
            override fun hasValidAccessToken(): Boolean = accessToken.value.length >= 32
            override val accessTokenFlow: Flow<String> = accessToken
        }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val original = chain.request()
            chain.proceed(original.newBuilder().url(server.url(original.url.encodedPath)).build())
        }.build()
        client = YandexMusicClient(OmnixApiClient(http, security, Json { ignoreUnknownKeys = true }, CloudProcessingMonitor())) { now }
    }

    @After
    fun tearDown() = server.shutdown()

    private fun answer(body: String, code: Int = 200) = server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    private fun refuse(errorCode: String, http: Int) =
        answer("""{"success":false,"error":{"code":"$errorCode","message":"x","requestId":"r"}}""", http)

    private fun search() = runBlocking { client.search("песня") }
    private fun link(track: MusicTrack = song) = runBlocking { client.link(track) }

    @Test
    fun `search goes to our server under the phone's own access`() {
        answer(FOUND)
        val track = search().single()

        assertEquals("7", track.id)
        assertEquals("Певица", track.artistLine)
        assertEquals("https://c.example/600", track.coverUrl)
        assertNull("ссылка берётся перед самой песней", track.streamUrl)
        val request = server.takeRequest()
        assertEquals("/v1/music/search", request.path)
        assertEquals("Bearer $TOKEN", request.getHeader("Authorization"))
        assertEquals("""{"query":"песня"}""", request.body.readUtf8())
    }

    @Test
    fun `every link is asked anew`() {
        answer(LINK)
        answer(LINK)
        assertEquals("https://f.example/7.mp3", link())
        assertEquals("https://f.example/7.mp3", link())
        assertEquals("/v1/music/link", server.takeRequest().path)
        assertEquals("""{"trackId":"7"}""", server.takeRequest().body.readUtf8())
    }

    @Test
    fun `closed Yandex is not asked for ten minutes`() {
        val refusals = listOf(
            "MUSIC_DISABLED" to 503, "MUSIC_REGION_BLOCKED" to 503, "MUSIC_PREVIEW_ONLY" to 503,
            "MUSIC_UNAVAILABLE" to 503, "PAYMENT_REQUIRED" to 402, "INVALID_REQUEST" to 404
        )
        refusals.forEach { (code, http) ->
            refuse(code, http)
            assertTrue(code, search().isEmpty())
            val asked = server.requestCount
            now += YandexMusicClient.REST_MS - 1
            assertTrue(search().isEmpty())
            assertEquals("$code: сразу второй каталог", asked, server.requestCount)
            now += 1
            answer(FOUND)
            assertEquals("$code: через десять минут снова спрашиваем", 1, search().size)
        }
    }

    @Test
    fun `no connection and an unreadable answer are remembered too`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        assertTrue(search().isEmpty())
        val afterBreak = server.requestCount
        assertTrue(search().isEmpty())
        assertEquals(afterBreak, server.requestCount)

        now += YandexMusicClient.REST_MS
        answer("<html>заглушка</html>")
        assertTrue(search().isEmpty())
        val afterStub = server.requestCount
        assertTrue(search().isEmpty())
        assertEquals(afterStub, server.requestCount)
    }

    @Test
    fun `one closed song or a busy minute does not switch Yandex off`() {
        listOf("MUSIC_TRACK_UNAVAILABLE" to 404, "RATE_LIMITED" to 429, "SERVER_BUSY" to 503).forEach { (code, http) ->
            refuse(code, http)
            assertNull(code, link())
            answer(FOUND)
            assertEquals(code, 1, search().size)
        }
    }

    @Test
    fun `an excerpt is refused and remembered`() {
        answer("""{"url":"https://f.example/7.mp3","soundMs":30000,"requestId":"r"}""")
        assertNull(link())
        val asked = server.requestCount
        assertTrue(search().isEmpty())
        assertEquals(asked, server.requestCount)
    }

    @Test
    fun `a playing queue still gets its links while search rests`() {
        client.rest()
        answer(LINK)
        assertEquals("https://f.example/7.mp3", link())
        // Ссылка пришла — значит, Яндекс снова отвечает.
        answer(FOUND)
        assertEquals(1, search().size)
    }

    @Test
    fun `without activation nothing leaves the phone`() {
        accessToken.value = ""
        assertTrue(search().isEmpty())
        assertNull(link())
        assertEquals(0, server.requestCount)
    }

    private companion object {
        const val TOKEN = "test-client-token-abcdefghijklmnopqrstuvwxyz"
        const val FOUND = """{"tracks":[{"id":"7","title":"Песня","artists":["Певица"],"durationMs":200000,
            "coverUrl":"https://c.example/600","thumbUrl":null}],"success":true,"requestId":"r"}"""
        const val LINK = """{"url":"https://f.example/7.mp3","soundMs":199000,"success":true,"requestId":"r"}"""
    }
}
