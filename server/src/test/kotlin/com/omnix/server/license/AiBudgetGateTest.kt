package com.omnix.server.license

import com.omnix.server.auth.AuthSource
import com.omnix.server.auth.AuthenticatedClient
import com.omnix.server.auth.ClientTier
import com.omnix.server.cost.AnswerCostEstimator
import com.omnix.server.provider.ProviderId
import com.omnix.server.usage.AiUsageRecord
import com.omnix.server.usage.InMemoryUsageRepository
import com.omnix.server.usage.ModelTokens
import com.omnix.server.usage.TimedTokens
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
 * Бюджет ИИ в деньгах по окнам: порция (5 часов), сутки, неделя и месяц.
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
        clientId: String = "acct-1",
        feature: String = "voice_ai"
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
        feature = feature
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

    /** Миллион входных и миллион выходных: сумма двух цен модели. */
    private fun perMillion(provider: String, model: String, prices: AiPrices = AiPrices()): Double =
        prices.of(provider, model).let { it.inputPerMillion + it.outputPerMillion }

    @Test
    fun `every model has its own price`() {
        assertEquals(1.04, perMillion("GROQ", "openai/gpt-oss-120b"), 1e-9)
        assertEquals(0.53, perMillion("GROQ", "openai/gpt-oss-20b"), 1e-9)
        assertEquals(4.8, perMillion("GROQ", "qwen/qwen3.8-27b"), 1e-9)
        assertEquals(0.6, perMillion("ANTHROPIC", "claude-haiku-5-5"), 1e-9)
        assertEquals(6.0, perMillion("ANTHROPIC", "claude-haiku-4-5"), 1e-9)
        assertEquals(12.0, perMillion("ANTHROPIC", "claude-sonnet-5-5"), 1e-9)
        assertEquals(24.0, perMillion("ANTHROPIC", "claude-opus-5-6"), 1e-9)
    }

    @Test
    fun `a long prompt to haiku costs five times more`() {
        val prices = AiPrices()
        val short = TimedTokens(now, "ANTHROPIC", "claude-haiku-5-5", 100_000, 1_000)
        assertEquals(0.0105, prices.costUsd(short), 1e-12)
        assertEquals(0.0525025, prices.costUsd(short.copy(inputTokens = 100_005)), 1e-12)
        assertEquals(
            0.0525025,
            prices.costUsd(listOf(ModelTokens("ANTHROPIC", "claude-haiku-5-5", 100_005, 1_000, longPrompt = true))),
            1e-12
        )
    }

    @Test
    fun `answers on free keys cost nothing but the google search does`() {
        val prices = AiPrices(freeKeys = setOf(ProviderId.GEMINI))
        assertEquals(0.0, perMillion("GEMINI", "gemini-3.5-flash-lite", prices), 1e-12)
        assertEquals(1.04, perMillion("GROQ", "openai/gpt-oss-120b", prices), 1e-9)
        val grounded = TimedTokens(now, "GEMINI", AiPrices.withSearch("gemini-3.8-flash"), 2_000, 400)
        assertEquals(AiPrices.GROUNDING_FEE, prices.costUsd(grounded), 1e-12)
    }

    @Test
    fun `window budgets come from the monthly one`() {
        val pro = PlanCatalog.forPlanId(PlanCatalog.PRO)
        assertEquals(2.5, pro.monthlyAiBudgetUsd, 1e-9)
        assertEquals(2.5 * 7 / 30, pro.weeklyAiBudgetUsd, 1e-9)
        assertEquals(2.5 / 30, pro.fiveHourAiBudgetUsd, 1e-9)
        assertEquals(2.5 / 30 * 2, pro.aiBudgets.getValue(BudgetWindow.DAY), 1e-9)
    }

    /** Экран тарифов не обещает больше, чем оплачено: обещанного хватает на каждый день месяца. */
    @Test
    fun `the answers promised on the plan screen fit its money`() {
        val prices = AiPrices()
        val ordinary = prices.costUsd(TimedTokens(now, "ANTHROPIC", "claude-haiku-5-5", 3_200, 230))
        val strong = AnswerCostEstimator.typicalStrongUsd(prices.strong)
        for (plan in listOf(PlanCatalog.FREE, PlanCatalog.PRO, PlanCatalog.OMNIX)) {
            val limits = PlanCatalog.forPlanId(plan)
            val dayUsd = limits.aboutAnswersPerDay * ordinary + limits.aboutStrongPerDay * strong
            assertTrue("$plan: $dayUsd", dayUsd <= limits.monthlyAiBudgetUsd / 30)
            assertEquals(plan, limits.strongModel, limits.aboutStrongPerDay > 0)
        }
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

        val spent = gate.allowance("acct-1", null)!!
        BudgetWindow.entries.forEach { assertEquals(it.key, 0.012, spent.spentUsd(it), 1e-9) }
    }

    @Test
    fun `week window closes a steady heavy user until the oldest day leaves`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val gate = gate(usage)
        // Pro: неделя = $0.583, сутки = $0.167. По $0.13 в день 5 дней — каждые сутки в норме.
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
        listOf("2026-12-01T10:00:00Z", "2026-12-02T10:00:00Z").forEach {
            usage.record(record("ANTHROPIC", "claude-sonnet-5-5", 1_000_000, 125_000, at = Instant.parse(it)))
        }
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
        assertEquals(0.0, gate.allowance("acct-1", PlanCatalog.PRO)!!.spentUsd(BudgetWindow.MONTH), 1e-9)
        assertEquals(AiBudgetGate.Verdict.Allowed, gate.check(client(PlanCatalog.PRO)))

        usage.record(record("ANTHROPIC", "claude", 1_000_000, 100_000))
        assertEquals(AiBudgetGate.Verdict.Allowed, gate.check(client(null, AuthSource.STATIC, ClientTier.ADMIN)))
    }

    @Test
    fun `web search is charged by who answered`() {
        val prices = AiPrices()
        fun search(servedBy: String?) = TimedTokens(now, AiPrices.SEARCH_PROVIDER, servedBy, 0, 0)
        assertEquals(0.001, prices.costUsd(search("serper")), 1e-12)
        assertEquals(0.005, prices.costUsd(search("brave")), 1e-12)
        assertEquals(0.016, prices.costUsd(search("gemini")), 1e-12)
        // Неизвестно, кто ответил, — считаем как самый дорогой.
        assertEquals(0.016, prices.costUsd(search(null)), 1e-12)
    }

    @Test
    fun `grounded gemini answer pays tokens plus the google search`() {
        val prices = AiPrices()
        val plain = TimedTokens(now, "GEMINI", "gemini-3.5-flash-lite", 2_000, 400)
        val grounded = plain.copy(model = AiPrices.withSearch("gemini-3.5-flash-lite"))
        // Lite: 2 000 × 0.3 + 400 × 2.5 (за 1 млн) = $0.0016, цена по модели без метки.
        assertEquals(0.0016, prices.costUsd(plain), 1e-12)
        assertEquals(0.0016 + AiPrices.GROUNDING_FEE, prices.costUsd(grounded), 1e-12)
    }

    @Test
    fun `searches eat the same per-person windows`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val gate = gate(usage)
        // Free: 5 часов = $0.00875. Один поиск Serper ($0.001) окно не закрывает.
        usage.record(searchRecord("serper", now.minus(Duration.ofHours(2))))
        assertEquals(AiBudgetGate.Verdict.Allowed, gate.check(client(null)))
        // Ещё один поиск через Gemini с Google ($0.016) — окно закрыто.
        usage.record(searchRecord("gemini", now.minus(Duration.ofHours(1))))
        val verdict = gate.check(client(null)) as AiBudgetGate.Verdict.Exhausted
        assertEquals(BudgetWindow.FIVE_HOURS, verdict.window)
        assertEquals(0.017, verdict.spentUsd, 1e-9)
    }

    /** Ответы Free нам ничего не стоят, но без списания лимита у тарифа не было бы совсем. */
    @Test
    fun `free answers are charged as cheap claude and paid plans get free keys for nothing`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val gate = AiBudgetGate(usage, AiPrices(freeKeys = setOf(ProviderId.GEMINI, ProviderId.GROQ)), clock)
        // Обычный ответ: 3 200 × 0.1 + 230 × 0.5 (за 1 млн) = $0.000435, в порцию входит 20.
        repeat(20) { usage.record(record("GEMINI", "gemini-3.5-flash-lite", 3_200, 230)) }
        assertEquals(AiBudgetGate.Verdict.Allowed, gate.check(client(null)))
        usage.record(record("GEMINI", "gemini-3.5-flash-lite", 3_200, 230))
        assertEquals(BudgetWindow.FIVE_HOURS, (gate.check(client(null)) as AiBudgetGate.Verdict.Exhausted).window)
        assertEquals(100, gate.allowance("acct-1", PlanCatalog.PRO)!!.percentLeft)
    }

    /** Команды и простые ответы сверх порции считаются штуками: порцию на бесплатных ключах они не трогают. */
    @Test
    fun `commands, answers over the portion and hearing do not touch the free portion`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val gate = AiBudgetGate(usage, AiPrices(freeKeys = setOf(ProviderId.GEMINI, ProviderId.GROQ)), clock)
        listOf("command_ai", "basic_ai").forEach {
            usage.record(record("GROQ", "openai/gpt-oss-20b", 1_000_000, 1_000_000, feature = it))
        }
        usage.record(record("GROQ", AiPrices.SPEECH_MODEL, 1_000_000, 0, feature = "stt"))
        assertEquals(100, gate.allowance("acct-1", null)!!.percentLeft)
    }

    @Test
    fun `hearing works after the portion ends and stops with the week`() = runBlocking {
        val usage = InMemoryUsageRepository()
        val gate = gate(usage)
        usage.record(claude013(now))
        assertTrue(gate.check(client(PlanCatalog.PRO)) is AiBudgetGate.Verdict.Exhausted)
        assertEquals(AiBudgetGate.Verdict.Allowed, gate.check(client(PlanCatalog.PRO), BudgetWindow.LONG))
        repeat(4) { usage.record(claude013(now)) }
        val verdict = gate.check(client(PlanCatalog.PRO), BudgetWindow.LONG) as AiBudgetGate.Verdict.Exhausted
        assertEquals(BudgetWindow.WEEK, verdict.window)
    }

    /** Деньги откладываются до ответа: пачка одновременных вопросов не тратит одну порцию несколько раз. */
    @Test
    fun `money held for one answer is not available to another`() = runBlocking {
        val gate = gate(InMemoryUsageRepository())
        val person = client(PlanCatalog.PRO)
        val first = gate.hold(person).apply { keep(0.05) }
        val second = gate.hold(person)
        val portion = PlanCatalog.forPlanId(PlanCatalog.PRO).fiveHourAiBudgetUsd

        assertEquals(portion, first.allowance()!!.leftUsd, 1e-9)
        assertEquals(portion - 0.05, second.allowance()!!.leftUsd, 1e-9)
        first.keep(0.01)
        assertEquals(portion - 0.01, second.allowance()!!.leftUsd, 1e-9)
        first.release()
        first.release()
        assertEquals(portion, second.allowance()!!.leftUsd, 1e-9)
    }

    @Test
    fun `the app learns whether a strong answer still fits`() = runBlocking {
        val gate = gate(InMemoryUsageRepository())
        val pro = gate.allowance("acct-1", PlanCatalog.PRO)!!
        assertEquals(AiLeft(100, 0, strong = true), gate.left(pro, PlanCatalog.PRO, strongAvailable = true))
        assertEquals(false, gate.left(pro, PlanCatalog.PRO, strongAvailable = false).strong)
        assertEquals(false, gate.left(pro.after(0.05), PlanCatalog.PRO, strongAvailable = true).strong)
        val free = gate.allowance("acct-1", null)!!
        assertEquals(false, gate.left(free, null, strongAvailable = true).strong)
        assertEquals(null, gate.hold(client(null, AuthSource.STATIC, ClientTier.ADMIN)).allowance())
    }

    private fun searchRecord(servedBy: String, at: Instant) = AiUsageRecord(
        requestId = UUID.randomUUID().toString(),
        clientId = "acct-1",
        provider = AiPrices.SEARCH_PROVIDER,
        model = servedBy,
        latencyMs = 0,
        inputTokens = 0,
        outputTokens = 0,
        totalTokens = 0,
        success = true,
        errorCode = null,
        promptChars = 10,
        responseChars = 0,
        timestamp = at,
        feature = "web_search"
    )
}
