package com.omnix.server.license

import com.omnix.server.auth.AuthSource
import com.omnix.server.auth.AuthenticatedClient
import com.omnix.server.auth.ClientTier
import com.omnix.server.usage.AiUsageRecord
import com.omnix.server.usage.InMemoryUsageRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** Месячный бюджет ИИ в деньгах: списывается цена по токенам, а не «один ответ». */
class AiBudgetGateTest {

    private val now = Instant.parse("2026-12-11T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private fun record(
        provider: String,
        model: String,
        input: Long,
        output: Long,
        at: Instant = now,
        success: Boolean = true,
        clientId: String = "acct-1"
    ) = AiUsageRecord(
        requestId = UUID.randomUUID().toString(),
        clientId = clientId,
        provider = provider,
        model = model,
        latencyMs = 10,
        inputTokens = input,
        outputTokens = output,
        totalTokens = input + output,
        success = success,
        errorCode = null,
        promptChars = 10,
        responseChars = 10,
        timestamp = at,
        feature = "voice_ai"
    )

    private fun client(planId: String?, source: AuthSource = AuthSource.LICENSE_TOKEN, tier: ClientTier = ClientTier.PRO) =
        AuthenticatedClient(clientId = "acct-1", tier = tier, accountId = UUID.randomUUID(), authSource = source, planId = planId)

    @Test
    fun `cost follows tokens and model, not the number of answers`() {
        val prices = AiPrices()
        // Короткий ответ Flash-Lite и длинный разговор Claude — разница в десятки раз.
        val cheap = prices.costUsd(listOf(com.omnix.server.usage.ModelTokens("GEMINI", "gemini-3.5-flash-lite", 300, 60)))
        val long = prices.costUsd(listOf(com.omnix.server.usage.ModelTokens("ANTHROPIC", "claude-sonnet-5-5", 8_000, 800)))
        assertEquals(0.00024, cheap, 1e-9)
        assertEquals(0.024, long, 1e-9)
        assertTrue(long / cheap > 50)
    }

    @Test
    fun `free budget closes cloud ai until the 1st of next month`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val gate = AiBudgetGate(usage, AiPrices(), clock)
        // $0.12 Flash: 40 000 вход × 1.5 + 8 000 выход × 7.5 = 0.06 + 0.06
        usage.record(record("GEMINI", "gemini-3.8-flash", 40_000, 8_000))
        assertEquals(AiBudgetGate.Verdict.Allowed, gate.check(client(null)))

        usage.record(record("GEMINI", "gemini-3.8-flash", 40_000, 8_000))
        val verdict = gate.check(client(null))
        assertTrue(verdict is AiBudgetGate.Verdict.Exhausted)
        verdict as AiBudgetGate.Verdict.Exhausted
        assertEquals(0.15, verdict.budgetUsd, 1e-9)
        assertEquals(0.24, verdict.spentUsd, 1e-9)
        // До 2027-01-01T00:00Z: 20 дней и 14 часов.
        assertEquals(20L * 86_400 + 14 * 3_600, verdict.retryAfterSeconds)
    }

    @Test
    fun `last month, failed answers and other clients do not count`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val gate = AiBudgetGate(usage, AiPrices(), clock)
        usage.record(record("ANTHROPIC", "claude", 1_000_000, 100_000, at = Instant.parse("2026-11-30T23:00:00Z")))
        usage.record(record("ANTHROPIC", "claude", 1_000_000, 100_000, success = false))
        usage.record(record("ANTHROPIC", "claude", 1_000_000, 100_000, clientId = "other"))
        assertEquals(0.0, gate.spentUsd("acct-1"), 1e-9)
        assertEquals(AiBudgetGate.Verdict.Allowed, gate.check(client(PlanCatalog.PRO)))
    }

    @Test
    fun `pro and max budgets, trusted static tokens without budget`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val gate = AiBudgetGate(usage, AiPrices(), clock)
        // $3: больше Pro ($2.5), меньше Max ($6).
        usage.record(record("ANTHROPIC", "claude-sonnet-5-5", 1_000_000, 100_000))
        assertTrue(gate.check(client(PlanCatalog.PRO)) is AiBudgetGate.Verdict.Exhausted)
        assertEquals(AiBudgetGate.Verdict.Allowed, gate.check(client(PlanCatalog.OMNIX)))
        assertEquals(AiBudgetGate.Verdict.Allowed, gate.check(client(null, AuthSource.STATIC, ClientTier.ADMIN)))
    }
}
