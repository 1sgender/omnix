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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * Дневные квоты тарифа: гейт + подсчёт корзин.
 * Чистый unit-тест без Postgres (InMemoryUsageRepository).
 */
class PlanQuotaGateTest {

    private val fixedNow = Instant.parse("2026-09-13T10:00:00Z")
    private val clock = Clock.fixed(fixedNow, ZoneOffset.UTC)

    private fun record(
        clientId: String,
        feature: String?,
        success: Boolean = true,
        at: Instant = fixedNow
    ) = AiUsageRecord(
        requestId = UUID.randomUUID().toString(),
        clientId = clientId,
        provider = "groq",
        model = "test",
        latencyMs = 10,
        inputTokens = 5,
        outputTokens = 5,
        totalTokens = 10,
        success = success,
        errorCode = null,
        promptChars = 10,
        responseChars = 10,
        timestamp = at,
        feature = feature
    )

    private fun client(planId: String?) = AuthenticatedClient(
        clientId = "acct-1",
        tier = ClientTier.PRO,
        accountId = UUID.randomUUID(),
        authSource = AuthSource.LICENSE_TOKEN,
        planId = planId
    )

    @Test
    fun `free voice quota allows under limit`() = runBlocking {
        val usage = InMemoryUsageRepository()
        repeat(9) { usage.record(record("acct-1", "voice_ai")) }
        val gate = PlanQuotaGate(usage, clock)

        assertTrue(gate.check(client("free"), PlanFeature.VOICE_AI) is PlanQuotaGate.Verdict.Allowed)
    }

    /** Команды телефона не съедают голосовые вопросы бесплатного тарифа. */
    @Test
    fun `command checks have their own bucket`() = runBlocking {
        val usage = InMemoryUsageRepository()
        repeat(15) { usage.record(record("acct-1", "command_ai")) }
        val gate = PlanQuotaGate(usage, clock)

        assertTrue(gate.check(client("free"), PlanFeature.VOICE_AI) is PlanQuotaGate.Verdict.Allowed)
        assertTrue(gate.check(client("free"), PlanFeature.COMMAND_AI) is PlanQuotaGate.Verdict.Limited)
        assertTrue(gate.check(client("pro"), PlanFeature.COMMAND_AI) is PlanQuotaGate.Verdict.Allowed)
    }

    @Test
    fun `free voice quota limits at boundary`() = runBlocking {
        val usage = InMemoryUsageRepository()
        repeat(10) { usage.record(record("acct-1", "voice_ai")) }
        val gate = PlanQuotaGate(usage, clock)

        val verdict = gate.check(client("free"), PlanFeature.VOICE_AI)
        assertTrue(verdict is PlanQuotaGate.Verdict.Limited)
        val limited = verdict as PlanQuotaGate.Verdict.Limited
        assertEquals(10, limited.limit)
        assertEquals(10, limited.used)
        assertTrue(limited.retryAfterSeconds > 0)
    }

    @Test
    fun `buckets are independent per feature`() = runBlocking {
        val usage = InMemoryUsageRepository()
        repeat(30) { usage.record(record("acct-1", "voice_ai")) }
        val gate = PlanQuotaGate(usage, clock)

        // Голос исчерпан, чат свободен.
        assertTrue(gate.check(client("free"), PlanFeature.BASE_AI) is PlanQuotaGate.Verdict.Allowed)
    }

    @Test
    fun `failed requests do not consume quota`() = runBlocking {
        val usage = InMemoryUsageRepository()
        repeat(100) { usage.record(record("acct-1", "voice_ai", success = false)) }
        val gate = PlanQuotaGate(usage, clock)

        assertTrue(gate.check(client("free"), PlanFeature.VOICE_AI) is PlanQuotaGate.Verdict.Allowed)
    }

    @Test
    fun `legacy rows without feature count conservatively`() = runBlocking {
        val usage = InMemoryUsageRepository()
        repeat(10) { usage.record(record("acct-1", null)) }
        val gate = PlanQuotaGate(usage, clock)

        // Строки без feature засчитываются в КАЖДУЮ корзину: обе исчерпаны.
        assertTrue(gate.check(client("free"), PlanFeature.VOICE_AI) is PlanQuotaGate.Verdict.Limited)
        assertTrue(gate.check(client("free"), PlanFeature.BASE_AI) is PlanQuotaGate.Verdict.Limited)
        // Платный тариф с большей квотой те же строки не исчерпывают.
        assertTrue(gate.check(client("pro"), PlanFeature.BASE_AI) is PlanQuotaGate.Verdict.Allowed)
    }

    @Test
    fun `pro quota is larger than free`() = runBlocking {
        val usage = InMemoryUsageRepository()
        repeat(100) { usage.record(record("acct-1", "voice_ai")) }
        val gate = PlanQuotaGate(usage, clock)

        assertTrue(gate.check(client("pro"), PlanFeature.VOICE_AI) is PlanQuotaGate.Verdict.Allowed)
        assertTrue(gate.check(client("free"), PlanFeature.VOICE_AI) is PlanQuotaGate.Verdict.Limited)
    }

    @Test
    fun `unknown plan falls back to free limits`() = runBlocking {
        val usage = InMemoryUsageRepository()
        repeat(30) { usage.record(record("acct-1", "voice_ai")) }
        val gate = PlanQuotaGate(usage, clock)

        assertTrue(
            gate.check(client("earclip-monthly"), PlanFeature.VOICE_AI)
                is PlanQuotaGate.Verdict.Limited
        )
    }

    @Test
    fun `static operator tokens bypass quotas`() = runBlocking {
        val usage = InMemoryUsageRepository()
        repeat(5000) { usage.record(record("ops", "voice_ai")) }
        val gate = PlanQuotaGate(usage, clock)
        val ops = AuthenticatedClient(
            clientId = "ops",
            tier = ClientTier.INTERNAL,
            authSource = AuthSource.STATIC,
            planId = null
        )

        assertTrue(gate.check(ops, PlanFeature.VOICE_AI) is PlanQuotaGate.Verdict.Allowed)
    }

    @Test
    fun `static free token is still quota-capped`() = runBlocking {
        val usage = InMemoryUsageRepository()
        repeat(30) { usage.record(record("test-free", "voice_ai")) }
        val gate = PlanQuotaGate(usage, clock)
        val free = AuthenticatedClient(
            clientId = "test-free",
            tier = ClientTier.FREE,
            authSource = AuthSource.STATIC,
            planId = null
        )

        assertTrue(gate.check(free, PlanFeature.VOICE_AI) is PlanQuotaGate.Verdict.Limited)
    }

    @Test
    fun `yesterday usage does not count`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val yesterday = LocalDate.now(clock).minusDays(1)
            .atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(3600)
        repeat(100) { usage.record(record("acct-1", "voice_ai", at = yesterday)) }
        val gate = PlanQuotaGate(usage, clock)

        assertTrue(gate.check(client("free"), PlanFeature.VOICE_AI) is PlanQuotaGate.Verdict.Allowed)
    }

    @Test
    fun `parallel requests cannot pass the quota before their usage is recorded`() = runBlocking {
        // Аудит 13.12: при used = 9 из 10 вся пачка параллельных запросов видела 9 и проходила.
        val usage = InMemoryUsageRepository()
        repeat(9) { usage.record(record("acct-1", "voice_ai")) }
        val gate = PlanQuotaGate(usage, clock)
        val verdicts = (1..5).map { gate.acquire(client("free"), PlanFeature.VOICE_AI) }
        assertEquals(1, verdicts.count { it is PlanQuotaGate.Verdict.Allowed })
        assertTrue(verdicts.drop(1).all { it is PlanQuotaGate.Verdict.Limited })
    }

    @Test
    fun `released reservation frees the place again`() = runBlocking {
        val usage = InMemoryUsageRepository()
        repeat(9) { usage.record(record("acct-1", "voice_ai")) }
        val gate = PlanQuotaGate(usage, clock)
        assertTrue(gate.acquire(client("free"), PlanFeature.VOICE_AI) is PlanQuotaGate.Verdict.Allowed)
        // Запрос упал у провайдера: в usage успеха нет, место возвращается.
        gate.release(client("free"), PlanFeature.VOICE_AI)
        assertTrue(gate.acquire(client("free"), PlanFeature.VOICE_AI) is PlanQuotaGate.Verdict.Allowed)
        // Лишний release не уводит счётчик в минус и не даёт обойти лимит.
        gate.release(client("free"), PlanFeature.VOICE_AI)
        gate.release(client("free"), PlanFeature.VOICE_AI)
        assertTrue(gate.acquire(client("free"), PlanFeature.VOICE_AI) is PlanQuotaGate.Verdict.Allowed)
        assertTrue(gate.acquire(client("free"), PlanFeature.VOICE_AI) is PlanQuotaGate.Verdict.Limited)
    }

    /** Проверки команд идут из того же денежного бюджета: на чат должно остаться не меньше 70%. */
    @Test
    fun `command checks never take more than a third of the ai budget`() {
        val checkUsd = AiPrices().costUsd(listOf(ModelTokens("GROQ", "openai/gpt-oss-20b", 503, 43)))
        listOf(PlanCatalog.FREE, PlanCatalog.PRO, PlanCatalog.OMNIX).forEach { plan ->
            val limits = PlanCatalog.forPlanId(plan)
            assertTrue(plan, limits.dailyCommandAi * 7 * checkUsd < limits.weeklyAiBudgetUsd / 3)
        }
    }
}
