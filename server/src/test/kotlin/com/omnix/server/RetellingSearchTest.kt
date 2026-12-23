package com.omnix.server

import com.omnix.server.provider.ApiKeyPool
import com.omnix.server.provider.HttpTransport
import com.omnix.server.provider.HttpTransportResponse
import com.omnix.server.provider.ProviderFailureKind
import com.omnix.server.provider.TransportException
import com.omnix.server.search.RetellingSearchProvider
import com.omnix.server.search.SearchOutcome
import com.omnix.server.search.SearchProvider
import com.omnix.server.search.SearchResultItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 23.12: на вопрос о курсе маната телефон показал пять английских отрывков об азербайджанском манате. */
class RetellingSearchTest {

    private class FakeTransport(private val respond: () -> HttpTransportResponse) : HttpTransport {
        var calls = 0
        var url = ""
        var body = ""
        override suspend fun post(
            url: String, headers: Map<String, String>, body: String,
            connectTimeoutMs: Long, requestTimeoutMs: Long
        ): HttpTransportResponse {
            calls++
            this.url = url
            this.body = body
            return respond()
        }
    }

    private val excerpts = SearchOutcome.Success(
        listOf(SearchResultItem("USD to TMT", "https://example.com/tmt", "1 US Dollar = 3.50 Turkmenistan manat")),
        servedBy = "brave"
    )

    private fun search(transport: HttpTransport, found: SearchOutcome) = runBlocking {
        val delegate = object : SearchProvider {
            override suspend fun search(query: String, lang: String?) = found
        }
        RetellingSearchProvider(delegate, transport, ApiKeyPool(listOf("k")), "lite", "https://gemini.test")
            .search("курс маната", "ru")
    }

    @Test
    fun `excerpts become a short answer in the person's language`() {
        val transport = FakeTransport {
            HttpTransportResponse(200, """{"candidates":[{"content":{"parts":[{"text":"За 100 долларов дают 350 манатов."}]}}]}""")
        }

        val outcome = search(transport, excerpts) as SearchOutcome.Success

        assertEquals("За 100 долларов дают 350 манатов.", outcome.answer)
        assertEquals("источники остаются", excerpts.results, outcome.results)
        assertEquals("цена поиска прежняя", "brave", outcome.servedBy)
        assertEquals("https://gemini.test/lite:generateContent", transport.url)
        assertTrue(transport.body.contains("3.50 Turkmenistan manat"))
        assertTrue(transport.body.contains("Язык ответа: ru"))
    }

    @Test
    fun `a silent model leaves the excerpts as they were`() {
        val silent = FakeTransport { throw TransportException(ProviderFailureKind.TIMEOUT, "timeout") }
        assertEquals(excerpts, search(silent, excerpts))
        assertEquals(excerpts, search(FakeTransport { HttpTransportResponse(429, "{}") }, excerpts))
        assertEquals(excerpts, search(FakeTransport { HttpTransportResponse(200, "не json") }, excerpts))
    }

    @Test
    fun `a ready answer and a failed search are not sent to the model`() {
        val transport = FakeTransport { HttpTransportResponse(200, "{}") }
        val ready = excerpts.copy(answer = "+12 °C")
        val failed = SearchOutcome.Failure(ProviderFailureKind.TIMEOUT)

        assertEquals(ready, search(transport, ready))
        assertEquals(failed, search(transport, failed))
        assertEquals(0, transport.calls)
    }
}
