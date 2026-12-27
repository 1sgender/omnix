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
 * Дневные квоты тарифа в штуках: проверки команд и простые ответы сверх порции.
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

    /** Вопросы ограничивают деньги ([AiBudgetGate]), а не их число. */
    @Test
    fun `questions are not counted by the piece`() = runBlocking {
        val usage = InMemoryUsageRepository()
        listOf("voice_ai", "base_ai", "pro_ai").forEach { feature ->
            repeat(500) { usage.record(record("acct-1", feature)) }
        }
        val gate = PlanQuotaGate(usage, clock)

        for (plan in listOf("free", "pro", "omnix")) {
            assertEquals(PlanQuotaGate.Verdict.Allowed, gate.check(client(plan), PlanFeature.VOICE_AI))
            assertEquals(PlanQuotaGate.Verdict.Allowed, gate.check(client(plan), PlanFeature.BASE_AI))
        }
        assertEquals(PlanQuotaGate.Verdict.Allowed, gate.check(client("pro"), PlanFeature.PRO_AI))
    }

    @Test
    fun `the strong model is not in the free plan`() = runBlocking {
        val verdict = PlanQuotaGate(InMemoryUsageRepository(), clock).check(client("free"), PlanFeature.PRO_AI)
        assertEquals(0, (verdict as PlanQuotaGate.Verdict.Limited).limit)
    }

    @Test
    fun `command checks end at the boundary of the plan`() = runBlocking {
        val usage = InMemoryUsageRepository()
        repeat(14) { usage.record(record("acct-1", "command_ai")) }
        val gate = PlanQuotaGate(usage, clock)
        assertEquals(PlanQuotaGate.Verdict.Allowed, gate.check(client("free"), PlanFeature.COMMAND_AI))

        usage.record(record("acct-1", "command_ai"))
        val limited = gate.check(client("free"), PlanFeature.COMMAND_AI) as PlanQuotaGate.Verdict.Limited
        assertEquals(15, limited.limit)
        assertEquals(15, limited.used)
        // До полуночи UTC: 14 часов.
        assertEquals(14L * 3_600, limited.retryAfterSeconds)
        assertEquals(PlanQuotaGate.Verdict.Allowed, gate.check(client("pro"), PlanFeature.COMMAND_AI))
        // Незнакомый тариф живёт по правилам бесплатного.
        assertTrue(gate.check(client("earclip-monthly"), PlanFeature.COMMAND_AI) is PlanQuotaGate.Verdict.Limited)
        // У простых ответов своя корзина.
        assertEquals(PlanQuotaGate.Verdict.Allowed, gate.check(client("free"), PlanFeature.BASIC_AI))
    }

    @Test
    fun `failed and yesterday's checks do not count, old rows without a mark do`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val yesterday = LocalDate.now(clock).minusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(3600)
        repeat(100) {
            usage.record(record("acct-1", "command_ai", success = false))
            usage.record(record("acct-1", "command_ai", at = yesterday))
        }
        val gate = PlanQuotaGate(usage, clock)
        assertEquals(PlanQuotaGate.Verdict.Allowed, gate.check(client("free"), PlanFeature.COMMAND_AI))
        repeat(15) { usage.record(record("acct-1", null)) }
        assertTrue(gate.check(client("free"), PlanFeature.COMMAND_AI) is PlanQuotaGate.Verdict.Limited)
    }

    @Test
    fun `operator tokens bypass quotas and a static free token does not`() = runBlocking {
        val usage = InMemoryUsageRepository()
        repeat(700) { usage.record(record("ops", "command_ai")) }
        val gate = PlanQuotaGate(usage, clock)
        fun static(tier: ClientTier) =
            AuthenticatedClient(clientId = "ops", tier = tier, authSource = AuthSource.STATIC, planId = null)

        assertEquals(PlanQuotaGate.Verdict.Allowed, gate.check(static(ClientTier.INTERNAL), PlanFeature.COMMAND_AI))
        assertTrue(gate.check(static(ClientTier.FREE), PlanFeature.COMMAND_AI) is PlanQuotaGate.Verdict.Limited)
    }

    @Test
    fun `parallel requests cannot pass the quota before their usage is recorded`() = runBlocking {
        // Аудит 13.12: при used = 14 из 15 вся пачка параллельных запросов видела 14 и проходила.
        val usage = InMemoryUsageRepository()
        repeat(14) { usage.record(record("acct-1", "command_ai")) }
        val gate = PlanQuotaGate(usage, clock)
        val verdicts = (1..5).map { gate.acquire(client("free"), PlanFeature.COMMAND_AI) }
        assertEquals(1, verdicts.count { it is PlanQuotaGate.Verdict.Allowed })
        assertTrue(verdicts.drop(1).all { it is PlanQuotaGate.Verdict.Limited })
    }

    @Test
    fun `released reservation frees the place again`() = runBlocking {
        val usage = InMemoryUsageRepository()
        repeat(14) { usage.record(record("acct-1", "command_ai")) }
        val gate = PlanQuotaGate(usage, clock)
        assertTrue(gate.acquire(client("free"), PlanFeature.COMMAND_AI) is PlanQuotaGate.Verdict.Allowed)
        // Запрос упал у провайдера: в usage успеха нет, место возвращается.
        gate.release(client("free"), PlanFeature.COMMAND_AI)
        assertTrue(gate.acquire(client("free"), PlanFeature.COMMAND_AI) is PlanQuotaGate.Verdict.Allowed)
        // Лишний release не уводит счётчик в минус и не даёт обойти лимит.
        gate.release(client("free"), PlanFeature.COMMAND_AI)
        gate.release(client("free"), PlanFeature.COMMAND_AI)
        assertTrue(gate.acquire(client("free"), PlanFeature.COMMAND_AI) is PlanQuotaGate.Verdict.Allowed)
        assertTrue(gate.acquire(client("free"), PlanFeature.COMMAND_AI) is PlanQuotaGate.Verdict.Limited)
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
