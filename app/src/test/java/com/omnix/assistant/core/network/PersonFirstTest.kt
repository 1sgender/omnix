package com.omnix.assistant.core.network

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Alcatel 3L, 23.12: две загрузки занимали весь канал, и вопрос о погоде не успевал. */
class PersonFirstTest {

    private var now = 0L
    private val person = PersonFirst { now }
    private val http = OkHttpClient.Builder().addInterceptor(person).retryOnConnectionFailure(false).build()

    @Test
    fun `downloads wait while a question is on its way and a little after`() {
        var duringRequest = false
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    duringRequest = person.isWaiting
                    return MockResponse().setBody("ok")
                }
            }
            assertFalse("никто ничего не спрашивал", person.isWaiting)
            http.newCall(Request.Builder().url(server.url("/")).build()).execute().close()
        }

        assertTrue(duringRequest)
        assertTrue("ответ ещё дочитывается", person.isWaiting)
        now += TimeUnit.SECONDS.toNanos(3)
        assertFalse(person.isWaiting)
    }

    @Test
    fun `a failed question lets downloads go on`() {
        val dead = MockWebServer().apply { start() }
        val url = dead.url("/")
        dead.shutdown()

        try {
            http.newCall(Request.Builder().url(url).build()).execute().close()
        } catch (_: IOException) {
            // Так и задумано: сервера нет.
        }
        now += TimeUnit.SECONDS.toNanos(3)

        assertFalse(person.isWaiting)
    }
}
