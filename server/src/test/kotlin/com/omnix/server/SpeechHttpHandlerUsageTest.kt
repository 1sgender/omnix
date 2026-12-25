package com.omnix.server

import com.omnix.server.auth.ClientTier
import com.omnix.server.auth.TierAuthorizer
import com.omnix.server.auth.TokenAuthenticator
import com.omnix.server.config.RateLimitConfig
import com.omnix.server.config.ValidationConfig
import com.omnix.server.http.HttpRequestContext
import com.omnix.server.http.SpeechHttpHandler
import com.omnix.server.license.AiPrices
import com.omnix.server.observability.ConsoleStructuredLogger
import com.omnix.server.observability.Metrics
import com.omnix.server.provider.ProviderFailureKind
import com.omnix.server.ratelimit.SlidingWindowRateLimiter
import com.omnix.server.stt.SpeechToText
import com.omnix.server.stt.SttOutcome
import com.omnix.server.usage.InMemoryUsageRepository
import com.omnix.server.usage.ModelTokens
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** Аудит 13.12: распознавание речи раньше не писало расход и не тратило бюджет ИИ. */
class SpeechHttpHandlerUsageTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val token = "test-client-token-abcdefghijklmnopqrstuvwxyz"

    private class FixedStt(private val outcome: SttOutcome) : SpeechToText {
        override suspend fun transcribe(wav: ByteArray, languageHint: String?): SttOutcome = outcome
    }

    /** Одна секунда тишины: заголовок RIFF/WAVE и 32 000 байт данных. */
    private fun oneSecondWav(): ByteArray {
        val bytes = ByteArray(44 + 32_000)
        "RIFF".toByteArray().copyInto(bytes, 0)
        "WAVE".toByteArray().copyInto(bytes, 8)
        return bytes
    }

    private fun handler(stt: SpeechToText, usage: InMemoryUsageRepository) = SpeechHttpHandler(
        authenticator = TokenAuthenticator(mapOf(token to "android-1")) { ClientTier.FREE },
        authorizer = TierAuthorizer(),
        rateLimiter = SlidingWindowRateLimiter(RateLimitConfig(perMinute = 1000, perDay = 10_000)),
        validation = ValidationConfig(),
        logger = ConsoleStructuredLogger(sink = {}),
        metrics = Metrics(),
        json = json,
        entitlementChecker = { true },
        speechToText = stt,
        usageRepository = usage
    )

    private fun post(): HttpRequestContext {
        val body = """{"audio":"${Base64.getEncoder().encodeToString(oneSecondWav())}","languageHint":"ru"}"""
        return HttpRequestContext(
            method = "POST", path = "/v1/stt/transcribe", authorizationHeader = "Bearer $token",
            body = body, contentLength = body.length.toLong()
        )
    }

    @Test
    fun `a recognised phrase is recorded for the ai budget`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val response = handler(FixedStt(SttOutcome.Success("привет", "ru")), usage).handle(post())
        assertEquals(200, response.status)
        val records = usage.all()
        assertEquals(1, records.size)
        val record = records.single()
        assertEquals(SpeechHttpHandler.STT_FEATURE, record.feature)
        assertEquals("android-1", record.clientId)
        // Groq берёт за короткую фразу как за 10 секунд: $0.111 / 3600 × 10.
        val cost = AiPrices().costUsd(listOf(ModelTokens(record.provider!!, record.model, record.inputTokens!!, record.outputTokens!!)))
        assertEquals(0.111 / 3600 * 10, cost, 1e-9)
    }

    @Test
    fun `a failed recognition costs nothing`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val response = handler(FixedStt(SttOutcome.Failure(ProviderFailureKind.SERVER_ERROR)), usage).handle(post())
        assertEquals(503, response.status)
        assertTrue(usage.all().isEmpty())
    }
}
