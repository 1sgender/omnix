package com.omnix.server

import com.omnix.server.config.RateLimitConfig
import com.omnix.server.ratelimit.PostgresRateLimiter
import com.omnix.server.ratelimit.RateLimitDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class PostgresRateLimiterTest : PostgresTestSupport() {
    @Test
    fun `concurrent limits are shared across limiter instances`() {
        val first = PostgresRateLimiter(dataSource, "redeem_test", RateLimitConfig(10, 100)) { 1_000L }
        val second = PostgresRateLimiter(dataSource, "redeem_test", RateLimitConfig(10, 100)) { 1_000L }
        val pool = Executors.newFixedThreadPool(20)
        try {
            val results = pool.invokeAll(
                List(100) { index -> Callable { (if (index % 2 == 0) first else second).check("same-ip") } }
            ).map { it.get() }
            assertEquals(10, results.count { it is RateLimitDecision.Allowed })
            assertEquals(90, results.count { it is RateLimitDecision.Limited })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `persistent limiter resets exact identity without affecting another`() {
        val limiter = PostgresRateLimiter(dataSource, "validate_test", RateLimitConfig(1, 10)) { 5_000L }
        assertTrue(limiter.check("account-a") is RateLimitDecision.Allowed)
        assertTrue(limiter.check("account-a") is RateLimitDecision.Limited)
        assertTrue(limiter.check("account-b") is RateLimitDecision.Allowed)
        limiter.reset("account-a")
        assertTrue(limiter.check("account-a") is RateLimitDecision.Allowed)
    }

    @Test
    fun `scopes that share a day keep their own minute`() {
        val together = setOf("chat_test", "voice_test")
        val chat = PostgresRateLimiter(dataSource, "chat_test", RateLimitConfig(2, 5), together) { 1_000L }
        val voice = PostgresRateLimiter(dataSource, "voice_test", RateLimitConfig(4, 5), together) { 1_000L }

        repeat(4) { assertTrue(voice.check("client") is RateLimitDecision.Allowed) }
        assertEquals("per_minute", (voice.check("client") as RateLimitDecision.Limited).scope)
        assertTrue("минута чата своя", chat.check("client") is RateLimitDecision.Allowed)
        assertEquals("день общий", "per_day", (chat.check("client") as RateLimitDecision.Limited).scope)
    }

    @Test
    fun `rate limit survives limiter recreation and expires by TTL window`() {
        var now = 10_000L
        val first = PostgresRateLimiter(dataSource, "restart_test", RateLimitConfig(1, 10)) { now }
        assertTrue(first.check("client") is RateLimitDecision.Allowed)

        val recreated = PostgresRateLimiter(dataSource, "restart_test", RateLimitConfig(1, 10)) { now }
        assertTrue(recreated.check("client") is RateLimitDecision.Limited)

        now += 60_001L
        assertTrue(recreated.check("client") is RateLimitDecision.Allowed)
    }
}
