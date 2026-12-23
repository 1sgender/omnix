package com.omnix.assistant.core.privacy

import com.omnix.assistant.core.security.SecurityManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.net.InetAddress

class HttpDeletionApiTest {
    private lateinit var server: MockWebServer
    private val token = "omx_" + "A".repeat(43)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun tearDown() = server.shutdown()

    private fun api(accessToken: String = token): HttpDeletionApi {
        val security = mockk<SecurityManager>(relaxed = true)
        every { security.getAccessToken() } returns accessToken
        return HttpDeletionApi(security, server.url("/").newBuilder().host("127.0.0.1").build().toString().trimEnd('/'))
    }

    @Test
    fun `only the kind is sent, never the contents`(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"requests":[{"id":"a","kind":"MEMORY","status":"PENDING"}]}"""))
        assertEquals(DeletionTicket("a", "MEMORY", DeletionTicket.PENDING), api().create(DeletionKind.MEMORY))
        val sent = server.takeRequest()
        assertEquals("/v1/privacy/deletion", sent.path)
        assertEquals("Bearer $token", sent.getHeader("Authorization"))
        assertEquals("""{"kind":"MEMORY"}""", sent.body.readUtf8())
    }

    @Test
    fun `sync reports what is done and taken back`(): Unit = runBlocking {
        server.enqueue(MockResponse().setBody("""{"requests":[{"id":"a","kind":"MEMORY","status":"APPROVED"}]}"""))
        assertEquals(DeletionTicket.APPROVED, api().sync(setOf("a"), setOf("b"), setOf("c"))?.single()?.status)
        val sent = server.takeRequest()
        assertEquals("/v1/privacy/deletion/sync", sent.path)
        assertEquals("""{"ids":["a"],"done":["b"],"canceled":["c"]}""", sent.body.readUtf8())
    }

    @Test
    fun `an error or a strange answer is never an approval`(): Unit = runBlocking {
        listOf(401, 403, 404, 429, 500).forEach { code ->
            server.enqueue(MockResponse().setResponseCode(code))
            assertNull(api().sync(setOf("a"), emptySet(), emptySet()))
        }
        server.enqueue(MockResponse().setBody("<html>"))
        assertNull(api().sync(setOf("a"), emptySet(), emptySet()))
        assertNull(api(accessToken = "").create(DeletionKind.MEMORY))
    }
}
