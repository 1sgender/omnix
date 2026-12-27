package com.omnix.assistant.agent.station

import com.omnix.assistant.core.security.SecurityManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import java.net.InetAddress

class HttpStationApiTest {
    private lateinit var server: MockWebServer
    private val token = "omx_" + "A".repeat(43)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun api(accessToken: String = token): HttpStationApi {
        val security = mockk<SecurityManager>(relaxed = true)
        every { security.getAccessToken() } returns accessToken
        return HttpStationApi(security, server.url("/").newBuilder().host("127.0.0.1").build().toString().trimEnd('/'))
    }

    @Test
    fun `a code is asked for with the model name only`(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":"a","code":"SECRET","expires_at":"2026-12-27T10:00:00Z"}"""))
        val invite = (api().invite("Станция Мини 3") as StationAnswer.Ok).value
        assertEquals("SECRET", invite.code)
        assertFalse("SECRET" in invite.toString())
        val sent = server.takeRequest()
        assertEquals("/v1/station/code", sent.path)
        assertEquals("Bearer $token", sent.getHeader("Authorization"))
        assertEquals("""{"name":"Станция Мини 3"}""", sent.body.readUtf8())
    }

    @Test
    fun `the list and what is left after removing`(): Unit = runBlocking {
        val body = """{"stations":[{"id":"a","name":"Кухня","connected_at":"2026-12-27T10:00:00Z","last_used_at":null}],"limit":5}"""
        server.enqueue(MockResponse().setBody(body))
        assertEquals(StationAnswer.Ok(listOf(ConnectedStation("a", "Кухня", "2026-12-27T10:00:00Z"))), api().list())
        server.enqueue(MockResponse().setBody("""{"stations":[],"limit":5}"""))
        assertEquals(StationAnswer.Ok(emptyList<ConnectedStation>()), api().remove("a"))
        assertEquals("/v1/station/list", server.takeRequest().path)
        val removed = server.takeRequest()
        assertEquals("/v1/station/remove", removed.path)
        assertEquals("""{"id":"a"}""", removed.body.readUtf8())
    }

    @Test
    fun `every refusal has its own reason`(): Unit = runBlocking {
        mapOf(
            401 to StationProblem.NOT_ACTIVATED, 403 to StationProblem.NOT_ACTIVATED, 402 to StationProblem.NO_PLAN,
            409 to StationProblem.TOO_MANY, 404 to StationProblem.SERVER, 503 to StationProblem.SERVER
        ).forEach { (status, problem) ->
            server.enqueue(MockResponse().setResponseCode(status).setBody("""{"error":{"code":"X"}}"""))
            assertEquals(StationAnswer.Refused(problem), api().list())
        }
        server.enqueue(MockResponse().setBody("<html>"))
        assertEquals(StationAnswer.Refused(StationProblem.SERVER), api().list())
        assertEquals(StationAnswer.Refused(StationProblem.NOT_ACTIVATED), api(accessToken = "").list())
        server.shutdown()
        assertEquals(StationAnswer.Refused(StationProblem.NO_CONNECTION), api().list())
    }
}
