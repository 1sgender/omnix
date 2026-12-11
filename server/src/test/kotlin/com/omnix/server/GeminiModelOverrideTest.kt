package com.omnix.server

import com.omnix.server.config.ProviderConfig
import com.omnix.server.provider.GeminiProvider
import com.omnix.server.provider.HttpTransport
import com.omnix.server.provider.HttpTransportResponse
import com.omnix.server.provider.ProviderId
import com.omnix.server.provider.ProviderRequest
import com.omnix.server.provider.ProviderResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** Бесплатный тариф отвечает на Flash-Lite: модель запроса — в адресе Gemini и в учёте. */
class GeminiModelOverrideTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private class UrlTransport : HttpTransport {
        var url: String? = null
        override suspend fun post(
            url: String,
            headers: Map<String, String>,
            body: String,
            connectTimeoutMs: Long,
            requestTimeoutMs: Long
        ): HttpTransportResponse {
            this.url = url
            return HttpTransportResponse(200, """{"candidates":[{"content":{"parts":[{"text":"ok"}]}}]}""")
        }
    }

    private val config = ProviderConfig(
        id = ProviderId.GEMINI,
        enabled = true,
        priority = 1,
        apiKey = "k",
        model = "gemini-3.8-flash",
        baseUrl = "https://provider.invalid/v1beta/models",
        connectTimeoutMs = 100,
        requestTimeoutMs = 200
    )

    private fun request(override: String?) = ProviderRequest(
        requestId = "r",
        prompt = "Привет",
        systemPrompt = "правила",
        maxTokens = 100,
        temperature = 0.5,
        modelOverride = override
    )

    @Test
    fun `override changes the model in the url and in the result`() = runBlocking {
        val t = UrlTransport()
        val result = GeminiProvider(config, t, json).execute(request("gemini-3.5-flash-lite"))
        assertEquals("https://provider.invalid/v1beta/models/gemini-3.5-flash-lite:generateContent", t.url)
        assertEquals("gemini-3.5-flash-lite", (result as ProviderResult.Success).model)
    }

    @Test
    fun `no override or an unsafe one keeps the configured model`() = runBlocking {
        val t = UrlTransport()
        GeminiProvider(config, t, json).execute(request(null))
        assertEquals("https://provider.invalid/v1beta/models/gemini-3.8-flash:generateContent", t.url)
        GeminiProvider(config, t, json).execute(request("../evil?key=1"))
        assertEquals("https://provider.invalid/v1beta/models/gemini-3.8-flash:generateContent", t.url)
    }
}
