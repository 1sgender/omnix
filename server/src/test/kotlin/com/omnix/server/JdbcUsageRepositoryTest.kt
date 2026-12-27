package com.omnix.server

import com.omnix.server.usage.AiUsageRecord
import com.omnix.server.usage.JdbcUsageRepository
import com.omnix.server.usage.ModelTokens
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class JdbcUsageRepositoryTest : PostgresTestSupport() {
    private fun record(
        requestId: String,
        clientId: String = "client-a",
        // Динамичная дата: record() чистит записи старше retention (30 дней по
        // умолчанию, реальные часы), фиксированная дата протухла 2026-09-21 и
        // записи удалялись в той же транзакции вставки.
        timestamp: Instant = Instant.now().minus(Duration.ofMinutes(10))
    ) = AiUsageRecord(
        requestId = requestId,
        clientId = clientId,
        provider = "GROQ",
        model = "model",
        latencyMs = 10,
        inputTokens = 2,
        outputTokens = 3,
        totalTokens = 5,
        success = true,
        errorCode = null,
        promptChars = 12,
        responseChars = 24,
        timestamp = timestamp
    )

    @Test
    fun `two repository instances share usage state and survive local recreation`() = runBlocking {
        val first = JdbcUsageRepository(dataSource)
        val second = JdbcUsageRepository(dataSource)

        first.record(record("request-1"))
        assertEquals(listOf("request-1"), second.all().map { it.requestId })

        val recreated = JdbcUsageRepository(dataSource)
        assertEquals(listOf("request-1"), recreated.recentFor("client-a").map { it.requestId })
    }

    @Test
    fun `concurrent updates are complete and a redelivered record is idempotent`() = runBlocking {
        val first = JdbcUsageRepository(dataSource)
        val second = JdbcUsageRepository(dataSource)
        val pool = Executors.newFixedThreadPool(16)
        try {
            pool.invokeAll(
                List(100) { index ->
                    Callable {
                        runBlocking {
                            (if (index % 2 == 0) first else second).record(record("request-$index"))
                        }
                    }
                }
            ).forEach { it.get() }
            assertEquals(100, first.all().size)

            // The SAME record redelivered (retry after an ambiguous failure) is idempotent.
            val redelivered = record("same-request")
            pool.invokeAll(
                List(20) { index ->
                    Callable {
                        runBlocking {
                            (if (index % 2 == 0) first else second).record(redelivered)
                        }
                    }
                }
            ).forEach { it.get() }
            assertEquals(101, second.all().size)
            assertEquals(1, second.all().count { it.requestId == "same-request" })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a client that reuses one request id is still counted on every request`() = runBlocking {
        // Audit OMX-004: request_id is client-chosen. Deduplicating the ledger by it let a
        // modified client reuse one id and never advance its daily plan quota.
        val repository = JdbcUsageRepository(dataSource)
        val since = Instant.now().minus(Duration.ofHours(1))

        repeat(5) { repository.record(record("reused-id")) }

        assertEquals(5, repository.all().count { it.requestId == "reused-id" })
        assertEquals(5L, repository.countSince("client-a", since, "base_ai"))
    }

    /** Общий расход на Claude: по моделям, длинные запросы отдельно (у Haiku они дороже). */
    @Test
    fun `provider usage is split by model and prompt length`() = runBlocking {
        val repository = JdbcUsageRepository(dataSource)
        val now = Instant.now()
        fun claude(id: String, model: String, input: Long) = record(id, timestamp = now)
            .copy(provider = "ANTHROPIC", model = model, inputTokens = input, outputTokens = 10)
        repository.record(claude("haiku-1", "claude-haiku-5-5", 1_000))
        repository.record(claude("haiku-2", "claude-haiku-5-5", 2_000))
        repository.record(claude("haiku-long", "claude-haiku-5-5", 150_000))
        repository.record(claude("sonnet", "claude-sonnet-5-5", 4_000))
        repository.record(claude("failed", "claude-sonnet-5-5", 9_000).copy(success = false))
        repository.record(claude("old", "claude-sonnet-5-5", 9_000).copy(timestamp = now.minus(Duration.ofDays(2))))
        repository.record(record("other-provider", timestamp = now))

        assertEquals(
            setOf(
                ModelTokens("ANTHROPIC", "claude-haiku-5-5", 3_000, 20),
                ModelTokens("ANTHROPIC", "claude-haiku-5-5", 150_000, 10, longPrompt = true),
                ModelTokens("ANTHROPIC", "claude-sonnet-5-5", 4_000, 10)
            ),
            repository.providerUsageSince("ANTHROPIC", now.minus(Duration.ofDays(1))).toSet()
        )
    }

    @Test
    fun `retention expiration removes old usage but keeps current records`() = runBlocking {
        val now = Instant.parse("2026-08-22T00:00:00Z")
        val repository = JdbcUsageRepository(
            dataSource = dataSource,
            retention = Duration.ofDays(1),
            clock = Clock.fixed(now, ZoneOffset.UTC)
        )

        repository.record(record("expired", timestamp = now.minus(Duration.ofDays(2))))
        assertTrue(repository.all().isEmpty())
        repository.record(record("current", timestamp = now))
        assertEquals(listOf("current"), repository.all().map { it.requestId })
    }
}
