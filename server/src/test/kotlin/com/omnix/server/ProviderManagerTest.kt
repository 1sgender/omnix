package com.omnix.server

import com.omnix.server.config.CircuitBreakerConfig
import com.omnix.server.config.ExecutionPolicyConfig
import com.omnix.server.config.ProviderConfig
import com.omnix.server.observability.ConsoleStructuredLogger
import com.omnix.server.observability.Metrics
import com.omnix.server.provider.CircuitState
import com.omnix.server.provider.DefaultProviderSelectionPolicy
import com.omnix.server.provider.HealthStatus
import com.omnix.server.provider.ManagerOutcome
import com.omnix.server.provider.ProviderCapabilities
import com.omnix.server.provider.ProviderFailureKind
import com.omnix.server.provider.ProviderHealthTracker
import com.omnix.server.provider.ProviderId
import com.omnix.server.provider.ProviderManager
import com.omnix.server.provider.ProviderRequest
import com.omnix.server.provider.ProviderRequirements
import com.omnix.server.provider.ProviderResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Provider selection, health, retry, fallback и circuit breaker.
 */
class ProviderManagerTest {

    private fun cfg(id: ProviderId, priority: Int, enabled: Boolean = true) = ProviderConfig(
        id = id,
        enabled = enabled,
        priority = priority,
        apiKey = "test-key",
        model = "test-model",
        baseUrl = "https://example.invalid",
        connectTimeoutMs = 1000,
        requestTimeoutMs = 2000
    )

    private val configs = mapOf(
        ProviderId.GROQ to cfg(ProviderId.GROQ, 1),
        ProviderId.GEMINI to cfg(ProviderId.GEMINI, 2),
        ProviderId.OPENROUTER to cfg(ProviderId.OPENROUTER, 3)
    )

    private fun manager(
        providers: List<com.omnix.server.provider.AiProvider>,
        health: ProviderHealthTracker = ProviderHealthTracker(CircuitBreakerConfig()),
        policy: ExecutionPolicyConfig = ExecutionPolicyConfig(maxRetriesPerProvider = 0),
        configs: Map<ProviderId, ProviderConfig> = this.configs,
        clock: () -> Long = System::currentTimeMillis
    ): ProviderManager = ProviderManager(
        providers = providers,
        configs = configs,
        health = health,
        policy = policy,
        selectionPolicy = DefaultProviderSelectionPolicy(configs, health),
        logger = ConsoleStructuredLogger(sink = {}),
        metrics = Metrics(),
        clock = clock
    )

    private fun request() = ProviderRequest(
        requestId = "req-1",
        prompt = "тест",
        systemPrompt = "system",
        maxTokens = 100,
        temperature = 0.5
    )

    /** Сбои маленькой модели Groq (проверка команд) не выключают основную. */
    @Test
    fun `small model failures do not open the breaker of the main one`() = runBlocking {
        val health = ProviderHealthTracker(CircuitBreakerConfig())
        val groq = FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.RATE_LIMITED, 429)
        val manager = manager(listOf(groq), health)

        repeat(20) { manager.execute(request().copy(smallGroqModel = "small"), ProviderRequirements()) }
        assertEquals(20, groq.calls.get())
        assertTrue(health.tryAcquire(ProviderId.GROQ))

        val broken = manager(listOf(groq), health)
        repeat(20) { broken.execute(request(), ProviderRequirements()) }
        assertFalse("основная модель после своих сбоев отдыхает", health.tryAcquire(ProviderId.GROQ))
    }

    /** Здоровый primary выбирается по приоритету. */
    @Test
    fun `healthy primary is selected`() = runBlocking {
        val groq = FakeAiProvider.ok(ProviderId.GROQ, "от groq")
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI, "от gemini")

        val outcome = manager(listOf(gemini, groq)).execute(request(), ProviderRequirements())

        assertTrue(outcome is ManagerOutcome.Success)
        assertEquals(ProviderId.GROQ, (outcome as ManagerOutcome.Success).providerId)
        assertEquals(1, groq.calls.get())
        assertEquals("fallback не нужен", 0, gemini.calls.get())
    }

    /** Тест моделей админом: закреплён Gemini — отвечает Gemini, хотя Groq выше по приоритету. */
    @Test
    fun `admin pinned provider answers instead of the priority one`() = runBlocking {
        val groq = FakeAiProvider.ok(ProviderId.GROQ, "от groq")
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI, "от gemini")

        val outcome = manager(listOf(groq, gemini))
            .execute(request(), ProviderRequirements(pinnedProvider = ProviderId.GEMINI))

        assertTrue(outcome is ManagerOutcome.Success)
        assertEquals(ProviderId.GEMINI, (outcome as ManagerOutcome.Success).providerId)
        assertEquals(0, groq.calls.get())
    }

    /** Закреплённый провайдер упал — без fallback: ответ «модели X» не придёт от модели Y. */
    @Test
    fun `admin pinned provider never falls back to another`() = runBlocking {
        val groq = FakeAiProvider.ok(ProviderId.GROQ, "от groq")
        val gemini = FakeAiProvider.failing(ProviderId.GEMINI, ProviderFailureKind.SERVER_ERROR, 500)

        val outcome = manager(listOf(groq, gemini))
            .execute(request(), ProviderRequirements(pinnedProvider = ProviderId.GEMINI))

        assertTrue(outcome is ManagerOutcome.Failure)
        assertEquals(0, groq.calls.get())
        assertEquals(1, gemini.calls.get())
    }

    /** Primary недоступен → идём во вторичный. */
    @Test
    fun `primary failure falls back to secondary`() = runBlocking {
        val groq = FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.SERVER_ERROR, 500)
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI, "от gemini")

        val outcome = manager(listOf(groq, gemini)).execute(request(), ProviderRequirements())

        assertTrue(outcome is ManagerOutcome.Success)
        assertEquals(ProviderId.GEMINI, (outcome as ManagerOutcome.Success).providerId)
        assertEquals(1, groq.calls.get())
        assertEquals(1, gemini.calls.get())
    }

    private fun emptyThen(vararg next: ProviderResult) = FakeAiProvider(
        ProviderId.GROQ,
        listOf<ProviderResult>(ProviderResult.Failure(ProviderFailureKind.UNKNOWN, detail = "empty completion")) + next
    )

    /** 23.12: Groq ответил пустотой, запасной не успел за 10 с — человек прочёл «ИИ перегружен». */
    @Test
    fun `an empty answer is asked again before the fallback`() = runBlocking {
        val groq = emptyThen(ProviderResult.Success("со второго раза", "m", null, null, null))
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI, "от gemini")

        val outcome = manager(listOf(groq, gemini)).execute(request(), ProviderRequirements())

        assertEquals("со второго раза", (outcome as ManagerOutcome.Success).text)
        assertEquals("low", groq.lastRequest!!.reasoningEffort)
        assertEquals(2, groq.calls.get())
        assertEquals(0, gemini.calls.get())
    }

    @Test
    fun `two empty answers go to the fallback`() = runBlocking {
        val groq = emptyThen()
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI, "от gemini")

        val outcome = manager(listOf(groq, gemini)).execute(request(), ProviderRequirements())

        assertEquals(ProviderId.GEMINI, (outcome as ManagerOutcome.Success).providerId)
        assertEquals(2, groq.calls.get())
    }

    /** 23.12: запасным стоял gemini-3.8-flash, который молчал дольше 40 с, — ответа не было ни разу. */
    @Test
    fun `the fallback answers on the quick model`() = runBlocking {
        val groq = FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.TIMEOUT)
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI)

        manager(listOf(groq, gemini)).execute(request().copy(quickModel = "lite"), ProviderRequirements())

        assertEquals("lite", gemini.lastRequest!!.modelOverride)
    }

    /** Фото и PDF идут сразу в Gemini: если его основная модель молчит, отвечает быстрая. */
    @Test
    fun `a silent main model is replaced and rests for a while`() = runBlocking {
        val gemini = FakeAiProvider.failThenOk(ProviderId.GEMINI, ProviderFailureKind.TIMEOUT, failures = 1)
        val asked = manager(listOf(gemini))
        val question = request().copy(quickModel = "lite")

        assertTrue(asked.execute(question, ProviderRequirements()) is ManagerOutcome.Success)
        assertEquals("lite", gemini.lastRequest!!.modelOverride)
        assertEquals(2, gemini.calls.get())

        assertTrue(asked.execute(question, ProviderRequirements()) is ManagerOutcome.Success)
        assertEquals("lite", gemini.lastRequest!!.modelOverride)
        assertEquals("основную модель больше не ждём", 3, gemini.calls.get())
    }

    /** 24.12: каждое первое фото после десяти минут ждало молчащую модель ещё 10 с. */
    @Test
    fun `a main model that stays silent rests longer each time`() = runBlocking {
        val silent = ProviderResult.Failure(ProviderFailureKind.TIMEOUT, "TIMEOUT")
        val ok = ProviderResult.Success("ответ", "lite", null, null, null)
        val gemini = FakeAiProvider(ProviderId.GEMINI, listOf(silent, ok, silent, ok, ok))
        var minute = 0L
        val asked = manager(listOf(gemini), clock = { minute * 60_000 })
        val question = request().copy(quickModel = "lite")

        asked.execute(question, ProviderRequirements())
        minute = 11
        asked.execute(question, ProviderRequirements())
        assertEquals("через 10 минут основную пробуем снова", 4, gemini.calls.get())
        minute = 22
        asked.execute(question, ProviderRequirements())
        assertEquals("второй отдых — 20 минут", 5, gemini.calls.get())
    }

    @Test
    fun `a healthy main model is not replaced`() = runBlocking {
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI)

        manager(listOf(gemini)).execute(request().copy(quickModel = "lite"), ProviderRequirements())

        assertEquals(null, gemini.lastRequest!!.modelOverride)
    }

    /** Timeout primary → fallback. */
    @Test
    fun `timeout triggers fallback`() = runBlocking {
        val groq = FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.TIMEOUT)
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI)

        val outcome = manager(listOf(groq, gemini)).execute(request(), ProviderRequirements())

        assertEquals(
            ProviderId.GEMINI,
            (outcome as ManagerOutcome.Success).providerId
        )
    }

    /** Все провайдеры недоступны → Failure со списком попыток. */
    @Test
    fun `all providers unavailable`() = runBlocking {
        val providers = listOf(
            FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.SERVER_ERROR, 500),
            FakeAiProvider.failing(ProviderId.GEMINI, ProviderFailureKind.CONNECTION),
            FakeAiProvider.failing(ProviderId.OPENROUTER, ProviderFailureKind.TIMEOUT)
        )

        // Явно разрешаем опробовать всех троих: дефолт maxProviderAttempts=2
        // (бюджетная защита) проверяется отдельным тестом
        // `fallback chain respects max provider attempts`.
        val mgr = manager(
            providers,
            policy = ExecutionPolicyConfig(maxProviderAttempts = 3, maxRetriesPerProvider = 0)
        )
        val outcome = mgr.execute(request(), ProviderRequirements())

        assertTrue(outcome is ManagerOutcome.Failure)
        assertEquals(3, (outcome as ManagerOutcome.Failure).attempted.size)
    }

    /** Неверный ключ — постоянный сбой: провайдер выводится из ротации. */
    @Test
    fun `invalid api key disables provider without pointless retries`() = runBlocking {
        val health = ProviderHealthTracker(CircuitBreakerConfig())
        val groq = FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.AUTH, 401)
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI)
        val mgr = manager(
            listOf(groq, gemini),
            health,
            ExecutionPolicyConfig(maxRetriesPerProvider = 2)
        )

        mgr.execute(request(), ProviderRequirements())

        // AUTH не ретраится: ровно одна попытка, несмотря на maxRetries=2.
        assertEquals("AUTH не должен ретраиться", 1, groq.calls.get())
        assertEquals(HealthStatus.UNAVAILABLE, health.status(ProviderId.GROQ))
        assertFalse(health.isAvailable(ProviderId.GROQ))

        // Второй запрос вообще не идёт в сломанный провайдер.
        mgr.execute(request(), ProviderRequirements())
        assertEquals("провайдер выведен из ротации", 1, groq.calls.get())
    }

    /** Transient-сбой ретраится у того же провайдера. */
    @Test
    fun `transient failure is retried on same provider`() = runBlocking {
        val groq = FakeAiProvider.failThenOk(ProviderId.GROQ, ProviderFailureKind.SERVER_ERROR, 1)
        val mgr = manager(
            listOf(groq),
            policy = ExecutionPolicyConfig(maxRetriesPerProvider = 1, retryBackoffMs = 1)
        )

        val outcome = mgr.execute(request(), ProviderRequirements())

        assertTrue(outcome is ManagerOutcome.Success)
        assertEquals(2, groq.calls.get())
    }

    /** RATE_LIMITED не ретраится у того же провайдера, но допускает fallback. */
    @Test
    fun `rate limited provider is not retried but falls back`() = runBlocking {
        val groq = FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.RATE_LIMITED, 429)
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI)
        val mgr = manager(
            listOf(groq, gemini),
            policy = ExecutionPolicyConfig(maxRetriesPerProvider = 2, retryBackoffMs = 1)
        )

        val outcome = mgr.execute(request(), ProviderRequirements())

        assertEquals(1, groq.calls.get())
        assertEquals(ProviderId.GEMINI, (outcome as ManagerOutcome.Success).providerId)
    }

    /** Circuit breaker: после N сбоев провайдер уходит в OPEN. */
    @Test
    fun `circuit opens after repeated failures and recovers after cooldown`() = runBlocking {
        var now = 1000L
        val health = ProviderHealthTracker(
            CircuitBreakerConfig(failureThreshold = 2, openCooldownMs = 5_000),
            clock = { now }
        )
        val groq = FakeAiProvider(
            ProviderId.GROQ,
            listOf(
                com.omnix.server.provider.ProviderResult.Failure(ProviderFailureKind.SERVER_ERROR, "500"),
                com.omnix.server.provider.ProviderResult.Failure(ProviderFailureKind.SERVER_ERROR, "500"),
                com.omnix.server.provider.ProviderResult.Success("ожил", "test-model")
            )
        )
        val mgr = manager(listOf(groq), health)

        mgr.execute(request(), ProviderRequirements())
        mgr.execute(request(), ProviderRequirements())

        assertEquals(CircuitState.OPEN, health.circuitState(ProviderId.GROQ))
        assertFalse(health.isAvailable(ProviderId.GROQ))

        // Пока cooldown не истёк — запросы не идут.
        val blocked = mgr.execute(request(), ProviderRequirements())
        assertTrue((blocked as ManagerOutcome.Failure).noCandidates)
        assertEquals(2, groq.calls.get())

        // После cooldown — HALF_OPEN, пробная попытка, успех → CLOSED.
        now += 6_000
        val recovered = mgr.execute(request(), ProviderRequirements())
        assertTrue(recovered is ManagerOutcome.Success)
        assertEquals(CircuitState.CLOSED, health.circuitState(ProviderId.GROQ))
    }

    /** requiresWeb: провайдеры без web-возможности не выбираются. */
    @Test
    fun `web requirement filters providers without web capability`() = runBlocking {
        val noWeb = FakeAiProvider.ok(ProviderId.GROQ)
        val withWeb = FakeAiProvider(
            ProviderId.GEMINI,
            listOf(com.omnix.server.provider.ProviderResult.Success("web ответ", "m")),
            capabilities = ProviderCapabilities(supportsWeb = true)
        )

        val outcome = manager(listOf(noWeb, withWeb))
            .execute(request(), ProviderRequirements(requiresWeb = true))

        assertEquals(ProviderId.GEMINI, (outcome as ManagerOutcome.Success).providerId)
        assertEquals(0, noWeb.calls.get())
    }

    /** Отключённый в конфиге провайдер не используется. */
    @Test
    fun `disabled provider is skipped`() = runBlocking {
        val disabledConfigs = configs.toMutableMap().apply {
            put(ProviderId.GROQ, cfg(ProviderId.GROQ, 1, enabled = false))
        }
        val groq = FakeAiProvider.ok(ProviderId.GROQ)
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI)

        val outcome = manager(listOf(groq, gemini), configs = disabledConfigs)
            .execute(request(), ProviderRequirements())

        assertEquals(ProviderId.GEMINI, (outcome as ManagerOutcome.Success).providerId)
        assertEquals(0, groq.calls.get())
    }

    /**
     * CR-16: когда требуется веб-поиск (requiresWeb=true), роутер обязан
     * выбрать провайдера с supportsWeb=true; провайдеры без такой
     * возможности должны быть отфильтрованы (в реальной конфигурации это
     * только Gemini с Google Search grounding).
     */
    @Test
    fun `requiresWeb routes only to web-capable providers`() = runBlocking {
        val groqNoWeb = FakeAiProvider.ok(ProviderId.GROQ, "groq")
        val openRouterNoWeb = FakeAiProvider.ok(ProviderId.OPENROUTER, "openrouter")
        val geminiWeb = FakeAiProvider(
            id = ProviderId.GEMINI,
            script = listOf(ProviderResult.Success("gemini-web", "gemini-test", 1, 2, 3)),
            capabilities = ProviderCapabilities(supportsWeb = true, supportsChat = true)
        )

        val outcome = manager(listOf(groqNoWeb, openRouterNoWeb, geminiWeb))
            .execute(request(), ProviderRequirements(requiresWeb = true))

        assertTrue(outcome is ManagerOutcome.Success)
        assertEquals(ProviderId.GEMINI, (outcome as ManagerOutcome.Success).providerId)
        assertEquals("gemini-web", outcome.text)
        assertEquals(0, groqNoWeb.calls.get())
        assertEquals(0, openRouterNoWeb.calls.get())
        assertEquals(1, geminiWeb.calls.get())
    }

    /** CR-16: если ни один провайдер не поддерживает web, возвращается no-candidates failure. */
    @Test
    fun `requiresWeb with no web-capable provider returns no-candidates failure`() = runBlocking {
        val groqNoWeb = FakeAiProvider.ok(ProviderId.GROQ, "groq")
        val outcome = manager(listOf(groqNoWeb))
            .execute(request(), ProviderRequirements(requiresWeb = true))

        assertTrue(outcome is ManagerOutcome.Failure)
        assertTrue((outcome as ManagerOutcome.Failure).noCandidates)
        assertEquals(0, groqNoWeb.calls.get())
    }

    /** Платный тариф: сначала Claude, остальные — в обычном порядке; без Claude ничего не меняется. */
    @Test
    fun `preferred provider goes first and the rest keep their order`() = runBlocking {
        val groq = FakeAiProvider.ok(ProviderId.GROQ, "groq")
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI, "gemini")
        val mgr = manager(listOf(groq, gemini))

        val preferred = mgr.execute(request(), ProviderRequirements(preferred = ProviderId.GEMINI))
        assertEquals("gemini", (preferred as ManagerOutcome.Success).text)
        val absent = mgr.execute(request(), ProviderRequirements(preferred = ProviderId.ANTHROPIC))
        assertEquals("groq", (absent as ManagerOutcome.Success).text)
    }

    /** maxProviderAttempts ограничивает длину цепочки fallback. */
    @Test
    fun `fallback chain respects max provider attempts`() = runBlocking {
        val providers = listOf(
            FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.SERVER_ERROR),
            FakeAiProvider.failing(ProviderId.GEMINI, ProviderFailureKind.SERVER_ERROR),
            FakeAiProvider.failing(ProviderId.OPENROUTER, ProviderFailureKind.SERVER_ERROR)
        )
        val mgr = manager(
            providers,
            policy = ExecutionPolicyConfig(maxProviderAttempts = 2, maxRetriesPerProvider = 0)
        )

        val outcome = mgr.execute(request(), ProviderRequirements())

        assertEquals(2, (outcome as ManagerOutcome.Failure).attempted.size)
        assertEquals(0, providers[2].calls.get())
    }

    // ------------------------------------------------------------------ CR-06

    /** CR-06: если общий deadline уже истёк — менеджер не запускает провайдеров. */
    @Test
    fun `deadline already expired skips provider call`() = runBlocking {
        val groq = FakeAiProvider.ok(ProviderId.GROQ, "should-never-run")
        val mgr = manager(listOf(groq))
        val now = System.currentTimeMillis()
        val req = request().copy(deadlineEpochMs = now - 1) // истёк 1 мс назад

        val outcome = mgr.execute(req, ProviderRequirements())

        assertTrue(outcome is ManagerOutcome.Failure)
        assertEquals(ProviderFailureKind.TIMEOUT, (outcome as ManagerOutcome.Failure).lastKind)
        assertEquals(0, groq.calls.get())
    }

    /** CR-06: оставшийся budget меньше per-provider timeout — early-out. */
    @Test
    fun `remaining budget smaller than provider timeout fails fast without call`() = runBlocking {
        val groq = FakeAiProvider.ok(ProviderId.GROQ, "should-never-run")
        val mgr = manager(listOf(groq))
        // Ставим deadline через 50мс — у провайдера 2000мс timeout, попытка
        // гарантированно истечёт по общему budget раньше, поэтому early-out.
        val req = request().copy(deadlineEpochMs = System.currentTimeMillis() + 50)

        val outcome = mgr.execute(req, ProviderRequirements())

        assertTrue(outcome is ManagerOutcome.Failure)
        assertEquals(ProviderFailureKind.TIMEOUT, (outcome as ManagerOutcome.Failure).lastKind)
        assertEquals(0, groq.calls.get())
    }

    /** 23.12: осталось 5 с при таймауте 10 с — запасной ИИ всё равно пробуем. */
    @Test
    fun `fallback runs when enough time is left for a normal answer`() = runBlocking {
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI, "ответ")
        val mgr = manager(
            listOf(gemini),
            configs = mapOf(ProviderId.GEMINI to cfg(ProviderId.GEMINI, 1).copy(requestTimeoutMs = 10_000))
        )

        val outcome = mgr.execute(request().copy(deadlineEpochMs = System.currentTimeMillis() + 5_000), ProviderRequirements())

        assertTrue("expected success, got $outcome", outcome is ManagerOutcome.Success)
        assertEquals(1, gemini.calls.get())
    }

    /** CR-06: per-provider timeout режется remaining budget (не запускаем
     *  вызов, который провайдер никогда не успеет закончить). */
    @Test
    fun `provider timeout clamped to remaining budget finishes faster than native timeout`() = runBlocking {
        // Провайдер висит 2000мс; per-provider timeout 100мс, budget 200мс —
        // попытка запускается (budget >= timeout), но withTimeout снимает её
        // за ~100мс, а не ждём нативные 2000мс.
        val slow = FakeAiProvider(
            ProviderId.GROQ,
            listOf(com.omnix.server.provider.ProviderResult.Success("too-late", "m")),
            delayMs = 2_000
        )
        val mgr = manager(
            listOf(slow),
            policy = ExecutionPolicyConfig(maxRetriesPerProvider = 0),
            configs = mapOf(
                ProviderId.GROQ to cfg(ProviderId.GROQ, 1).copy(requestTimeoutMs = 100)
            )
        )
        val req = request().copy(deadlineEpochMs = System.currentTimeMillis() + 200)

        val start = System.nanoTime()
        val outcome = mgr.execute(req, ProviderRequirements())
        val elapsedMs = (System.nanoTime() - start) / 1_000_000

        assertTrue("expected failure, got $outcome", outcome is ManagerOutcome.Failure)
        assertEquals(
            ProviderFailureKind.TIMEOUT,
            (outcome as ManagerOutcome.Failure).lastKind
        )
        // Должен завершиться ~за 100мс (timeout budget), а не за 2000мс.
        assertTrue(
            "expected <500ms but took ${elapsedMs}ms",
            elapsedMs < 500
        )
        assertEquals(1, slow.calls.get())
    }

    /** CR-06: backoff не выполняется, если не влезает в оставшийся budget. */
    @Test
    fun `retry backoff skipped if budget insufficient`() = runBlocking {
        // Провайдер стабильно падает SERVER_ERROR (retriable); per-provider
        // timeout 20мс, budget 200мс (>= timeout, значит первая попытка
        // запускается), backoff 200мс. После первой неудачи остатка budget
        // (<= backoff + 100мс) не хватает на backoff — менеджер не должен
        // ждать 200мс, а сразу вернуть TIMEOUT.
        val flaky = FakeAiProvider(
            ProviderId.GROQ,
            List(5) { com.omnix.server.provider.ProviderResult.Failure(ProviderFailureKind.SERVER_ERROR, "boom") }
        )
        val mgr = manager(
            listOf(flaky),
            policy = ExecutionPolicyConfig(maxRetriesPerProvider = 3, retryBackoffMs = 200),
            configs = mapOf(
                ProviderId.GROQ to cfg(ProviderId.GROQ, 1).copy(requestTimeoutMs = 20)
            )
        )
        val req = request().copy(deadlineEpochMs = System.currentTimeMillis() + 200)

        val start = System.nanoTime()
        val outcome = mgr.execute(req, ProviderRequirements())
        val elapsedMs = (System.nanoTime() - start) / 1_000_000

        assertTrue(outcome is ManagerOutcome.Failure)
        assertEquals(
            "должен вернуться TIMEOUT, не дожидаясь backoff",
            ProviderFailureKind.TIMEOUT,
            (outcome as ManagerOutcome.Failure).lastKind
        )
        assertTrue(
            "backoff должен быть пропущен; фактически ${elapsedMs}мс",
            elapsedMs < 150
        )
        // Ровно одна попытка — вторая была скипнута.
        assertEquals(1, flaky.calls.get())
    }

    /** CR-05: отмена корутины менеджера прерывает in-flight провайдера
     *  (подвешенный через delay провайдер не висит после cancel). */
    @Test
    fun `cancelling manager coroutine cancels hanging provider promptly`() = runBlocking {
        val hang = FakeAiProvider(
            ProviderId.GROQ,
            listOf(com.omnix.server.provider.ProviderResult.Success("never", "m")),
            delayMs = 30_000
        )
        val mgr = manager(listOf(hang))
        val req = request()

        val job = launch {
            mgr.execute(req, ProviderRequirements())
        }
        // Даём провайдеру стартовать.
        delay(50)
        val start = System.nanoTime()
        job.cancel()
        job.join()
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        // Cancellation должна дойти до delay() внутри FakeAiProvider практически
        // мгновенно (structured concurrency), не за 30 секунд.
        assertTrue(
            "cancellation took ${elapsedMs}ms, expected <1000ms",
            elapsedMs < 1_000
        )
        assertEquals(1, hang.calls.get())
    }
    // ------------- Бюджет попыток: одна команда ≠ бесконечные платные вызовы -------------

    /**
     * Комбинированная граница: fallback (maxProviderAttempts=2) × retry
     * (maxRetriesPerProvider=1) на retryable-сбоях — ровно 2+2 вызова и СТОП.
     * Доказательство конечности: попытки не могут длиться бесконечно ни при
     * каком скрипте сбоев.
     */
    @Test
    fun `combined retry and fallback attempts are finite and capped`() = runBlocking {
        val groq = FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.TIMEOUT)
        val gemini = FakeAiProvider.failing(ProviderId.GEMINI, ProviderFailureKind.TIMEOUT)
        val mgr = manager(
            listOf(groq, gemini),
            policy = ExecutionPolicyConfig(maxProviderAttempts = 2, maxRetriesPerProvider = 1, retryBackoffMs = 1)
        )

        val outcome = mgr.execute(request(), ProviderRequirements())

        assertTrue(outcome is ManagerOutcome.Failure)
        // Ровно maxProviderAttempts × (1 + maxRetriesPerProvider) = 4 попытки.
        assertEquals(2, groq.calls.get())
        assertEquals(2, gemini.calls.get())
        assertEquals(2, (outcome as ManagerOutcome.Failure).attempted.size)
    }

    /**
     * SHIPPED DEFAULTS (maxProviderAttempts=2, maxRetriesPerProvider=0):
     * худший случай для ОДНОЙ команды пользователя — ровно 2 платных вызова,
     * третий провайдер не трогается (правило spec: max 2–3 attempts).
     */
    @Test
    fun `shipped defaults cap one user command at two paid attempts`() = runBlocking {
        val providers = listOf(
            FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.RATE_LIMITED, 429),
            FakeAiProvider.failing(ProviderId.GEMINI, ProviderFailureKind.TIMEOUT),
            FakeAiProvider.ok(ProviderId.OPENROUTER, "не должен вызваться")
        )
        val mgr = manager(providers) // дефолтная политика харнесса = продовая

        val outcome = mgr.execute(request(), ProviderRequirements())

        assertTrue(outcome is ManagerOutcome.Failure)
        assertEquals(1, providers[0].calls.get())
        assertEquals(1, providers[1].calls.get())
        assertEquals("третий провайдер вне дефолтного бюджета", 0, providers[2].calls.get())
    }

}
