package com.omnix.server.license

import com.omnix.server.auth.AuthSource
import com.omnix.server.auth.AuthenticatedClient
import com.omnix.server.auth.ClientTier
import com.omnix.server.usage.AiUsageRecord
import com.omnix.server.usage.InMemoryUsageRepository
import com.omnix.server.usage.ModelTokens
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Бюджет ИИ в деньгах по окнам, как у Claude: 5 часов, неделя и месяц.
 * Списывается цена по токенам, а не «один ответ».
 */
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

    /** $0.006 на Gemini Flash: 2 000 × 1.5 + 400 × 7.5 (за 1 млн). */
    private fun flash006(at: Instant) = record("GEMINI", "gemini-3.8-flash", 2_000, 400, at)

    /** $0.13 на Claude: 40 000 × 2 + 5 000 × 10 (за 1 млн). */
    private fun claude013(at: Instant) = record("ANTHROPIC", "claude-sonnet-5-5", 40_000, 5_000, at)

    private fun client(planId: String?, source: AuthSource = AuthSource.LICENSE_TOKEN, tier: ClientTier = ClientTier.PRO) =
        AuthenticatedClient(clientId = "acct-1", tier = tier, accountId = UUID.randomUUID(), authSource = source, planId = planId)

    private fun gate(usage: InMemoryUsageRepository) = AiBudgetGate(usage, AiPrices(), clock)

    @Test
    fun `cost follows tokens and model, not the number of answers`() {
        val prices = AiPrices()
        val cheap = prices.costUsd(listOf(ModelTokens("GEMINI", "gemini-3.5-flash-lite", 300, 60)))
        val long = prices.costUsd(listOf(ModelTokens("ANTHROPIC", "claude-sonnet-5-5", 8_000, 800)))
        assertEquals(0.00024, cheap, 1e-9)
        assertEquals(0.024, long, 1e-9)
        assertTrue(long / cheap > 50)
    }

    @Test
    fun `window budgets come from the monthly one`() {
        val pro = PlanCatalog.forPlanId(PlanCatalog.PRO)
        assertEquals(2.5, pro.monthlyAiBudgetUsd, 1e-9)
        assertEquals(2.5 * 7 / 30, pro.weeklyAiBudgetUsd, 1e-9)
        assertEquals(2.5 * 7 / 30 / 4, pro.fiveHourAiBudgetUsd, 1e-9)
    }

    @Test
    fun `five hour window reopens in hours, not at the end of the month`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val gate = gate(usage)
        usage.record(flash006(now.minus(Duration.ofHours(4))))
        assertEquals(AiBudgetGate.Verdict.Allowed, gate.check(client(null)))

        // Free: 5 часов = $0.15 × 7/30 / 4 = $0.00875; потрачено $0.012.
        usage.record(flash006(now.minus(Duration.ofHours(1))))
        val verdict = gate.check(client(null)) as AiBudgetGate.Verdict.Exhausted
        assertEquals(BudgetWindow.FIVE_HOURS, verdict.window)
        assertEquals(0.012, verdict.spentUsd, 1e-9)
        // Первый ответ выйдет из окна через час — и бюджета снова хватит.
        assertEquals(3_600L, verdict.retryAfterSeconds)

        val spent = gate.spent("acct-1")
        assertEquals(0.012, spent.fiveHoursUsd, 1e-9)
        assertEquals(0.012, spent.weekUsd, 1e-9)
        assertEquals(0.012, spent.monthUsd, 1e-9)
    }

    @Test
    fun `week window closes a steady heavy user until the oldest day leaves`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val gate = gate(usage)
        // Pro: неделя = $0.583, 5 часов = $0.146. По $0.13 в день 5 дней — каждые 5 часов в норме.
        for (days in 6 downTo 2) usage.record(claude013(now.minus(Duration.ofDays(days.toLong()))))
        val verdict = gate.check(client(PlanCatalog.PRO)) as AiBudgetGate.Verdict.Exhausted
        assertEquals(BudgetWindow.WEEK, verdict.window)
        assertEquals(86_400L, verdict.retryAfterSeconds)
    }

    @Test
    fun `month stays the outer cap that guarantees the margin`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val gate = gate(usage)
        // Max: месяц $6; два ответа по $3.25 в начале месяца, вне недельного окна.
        usage.record(record("ANTHROPIC", "claude", 1_000_000, 125_000, at = Instant.parse("2026-12-01T10:00:00Z")))
        usage.record(record("ANTHROPIC", "claude", 1_000_000, 125_000, at = Instant.parse("2026-12-02T10:00:00Z")))
        val verdict = gate.check(client(PlanCatalog.OMNIX)) as AiBudgetGate.Verdict.Exhausted
        assertEquals(BudgetWindow.MONTH, verdict.window)
        // До 2027-01-01T00:00Z: 20 дней и 14 часов.
        assertEquals(20L * 86_400 + 14 * 3_600, verdict.retryAfterSeconds)
    }

    @Test
    fun `last month, failed answers, other clients and trusted tokens do not count`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val gate = gate(usage)
        usage.record(record("ANTHROPIC", "claude", 1_000_000, 100_000, at = Instant.parse("2026-11-30T23:00:00Z")))
        usage.record(record("ANTHROPIC", "claude", 1_000_000, 100_000, success = false))
        usage.record(record("ANTHROPIC", "claude", 1_000_000, 100_000, clientId = "other"))
        assertEquals(0.0, gate.spent("acct-1").monthUsd, 1e-9)
        assertEquals(AiBudgetGate.Verdict.Allowed, gate.check(client(PlanCatalog.PRO)))

        usage.record(record("ANTHROPIC", "claude", 1_000_000, 100_000))
        assertEquals(AiBudgetGate.Verdict.Allowed, gate.check(client(null, AuthSource.STATIC, ClientTier.ADMIN)))
    }
}
