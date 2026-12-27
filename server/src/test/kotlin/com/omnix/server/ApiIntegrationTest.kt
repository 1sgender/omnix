package com.omnix.server

import com.omnix.server.api.ApiErrorCode
import com.omnix.server.api.ApiErrorResponse
import com.omnix.server.api.AiExecutionResponse
import com.omnix.server.auth.ClientTier
import com.omnix.server.auth.TierAuthorizer
import com.omnix.server.auth.TokenAuthenticator
import com.omnix.server.config.CircuitBreakerConfig
import com.omnix.server.config.ExecutionPolicyConfig
import com.omnix.server.config.AiGenerationConfig
import com.omnix.server.config.PrivacyPolicyConfig
import com.omnix.server.config.ProviderConfig
import com.omnix.server.config.RateLimitConfig
import com.omnix.server.config.ValidationConfig
import com.omnix.server.cost.RequestCostEstimator
import com.omnix.server.http.HttpRequestContext
import com.omnix.server.http.OmnixApiHandler
import com.omnix.server.observability.ConsoleStructuredLogger
import com.omnix.server.observability.Metrics
import com.omnix.server.provider.AiProvider
import com.omnix.server.provider.DefaultProviderSelectionPolicy
import com.omnix.server.provider.ProviderCapabilities
import com.omnix.server.provider.ProviderFailureKind
import com.omnix.server.provider.ProviderResult
import com.omnix.server.provider.ProviderHealthTracker
import com.omnix.server.provider.ProviderId
import com.omnix.server.provider.ProviderManager
import com.omnix.server.privacy.PrivacyClassification
import com.omnix.server.privacy.PrivacyReason
import com.omnix.server.privacy.ServerPrivacyClassifier
import com.omnix.server.ratelimit.SlidingWindowRateLimiter
import com.omnix.server.router.AiRouter
import com.omnix.server.usage.InMemoryUsageRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Integration-тесты полного конвейера (пункт 33 ТЗ):
 *
 * ```
 * HTTP → Authentication → Authorization → Rate Limit → AI Router
 *      → Provider Manager → FakeProvider → Response
 * ```
 *
 * Реальные провайдеры не используются.
 */
class ApiIntegrationTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val validToken = "test-token-abcdef"
    private val adminToken = "admin-token-abcdef"

    private class Harness(
        val handler: OmnixApiHandler,
        val usage: InMemoryUsageRepository,
        val metrics: Metrics,
        val providers: List<FakeAiProvider>
    )

    private fun cfg(id: ProviderId, priority: Int) = ProviderConfig(
        id = id, enabled = true, priority = priority, apiKey = "k",
        model = "test-model", baseUrl = "https://example.invalid",
        connectTimeoutMs = 1000, requestTimeoutMs = 2000
    )

    private fun harness(
        providers: List<FakeAiProvider> = listOf(FakeAiProvider.ok(ProviderId.GROQ, "Квантовая запутанность — это...")),
        rateLimit: RateLimitConfig = RateLimitConfig(perMinute = 100, perDay = 1000),
        translatorRateLimit: RateLimitConfig = rateLimit,
        privacy: PrivacyPolicyConfig = PrivacyPolicyConfig(),
        validation: ValidationConfig = ValidationConfig(),
        entitlementAllowed: Boolean = true,
        privacyClassifier: ServerPrivacyClassifier =
            com.omnix.server.privacy.PromptPrivacyClassifier,
        speechToText: com.omnix.server.stt.SpeechToText? = null
    ): Harness {
        val configs = providers.associate { it.id to cfg(it.id, it.id.ordinal + 1) }
        val health = ProviderHealthTracker(CircuitBreakerConfig())
        val metrics = Metrics()
        val logger = ConsoleStructuredLogger(sink = {})

        val manager = ProviderManager(
            providers = providers as List<AiProvider>,
            configs = configs,
            health = health,
            policy = ExecutionPolicyConfig(maxRetriesPerProvider = 0),
            selectionPolicy = DefaultProviderSelectionPolicy(configs, health),
            logger = logger,
            metrics = metrics
        )

        val usage = InMemoryUsageRepository()

        val router = AiRouter(
            providerManager = manager,
            usageRepository = usage,
            validation = validation,
            privacyPolicy = privacy,
            generation = AiGenerationConfig(),
            logger = logger,
            metrics = metrics,
            privacyClassifier = privacyClassifier
        )

        val handler = OmnixApiHandler(
            authenticator = TokenAuthenticator(
                mapOf(validToken to "android-1", adminToken to "admin-1")
            ) { clientId -> if (clientId == "admin-1") ClientTier.ADMIN else ClientTier.FREE },
            authorizer = TierAuthorizer(),
            rateLimiter = SlidingWindowRateLimiter(rateLimit),
            router = router,
            validation = validation,
            logger = logger,
            metrics = metrics,
            json = json,
            entitlementChecker = { entitlementAllowed },
            speechToText = speechToText,
            translatorRateLimiter = SlidingWindowRateLimiter(translatorRateLimit)
        )

        return Harness(handler, usage, metrics, providers)
    }

    private fun post(
        body: String,
        token: String? = validToken,
        path: String = OmnixApiHandler.PATH_EXECUTE
    ) = HttpRequestContext(
        method = "POST",
        path = path,
        authorizationHeader = token?.let { "Bearer $it" },
        body = body,
        contentLength = body.length.toLong()
    )

    private fun requestBody(
        text: String = "Объясни квантовую запутанность",
        privacy: String = "NORMAL",
        requiresWeb: Boolean = false,
        history: String? = null
    ): String {
        val base = StringBuilder()
        base.append("""{"text":"$text","source":"VOICE","privacyLevel":"$privacy","requiresWeb":$requiresWeb""")
        if (history != null) {
            base.append(""","history":$history""")
        }
        base.append("}")
        return base.toString()
    }

    private fun errorOf(body: String): ApiErrorResponse =
        json.decodeFromString(ApiErrorResponse.serializer(), body)

    // ------------------------------------------------------------------ tests

    /** Полный happy-path: Android → API → Router → Provider → ответ. */
    @Test
    fun `valid request returns cloud answer`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(post(requestBody()))

        assertEquals(200, response.status)
        val parsed = json.decodeFromString(AiExecutionResponse.serializer(), response.body)
        assertTrue(parsed.success)
        assertEquals("Квантовая запутанность — это...", parsed.text)
        assertTrue("requestId обязателен", parsed.requestId.isNotBlank())
        // Провайдер клиенту не раскрывается.
        assertFalse("provider не должен утекать", response.body.contains("GROQ", ignoreCase = true))
    }

    /** Нет токена → 401. */
    @Test
    fun `missing token returns 401`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(post(requestBody(), token = null))

        assertEquals(401, response.status)
        assertEquals(ApiErrorCode.UNAUTHORIZED.name, errorOf(response.body).error.code)
        assertEquals("провайдер не должен вызываться", 0, h.providers[0].calls.get())
    }

    /** Неизвестный токен → 401. */
    @Test
    fun `invalid token returns 401`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(post(requestBody(), token = "wrong-token"))

        assertEquals(401, response.status)
    }

    @Test
    fun `authenticated client without server entitlement cannot execute AI`() = runBlocking {
        val h = harness(entitlementAllowed = false)

        val response = h.handler.handle(post(requestBody()))

        assertEquals(402, response.status)
        assertEquals(ApiErrorCode.PAYMENT_REQUIRED.name, errorOf(response.body).error.code)
        assertEquals(0, h.providers[0].calls.get())
    }

    /** Нет прав на админ-эндпоинт → 403. */
    @Test
    fun `forbidden client cannot access admin metrics`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(
            HttpRequestContext("GET", OmnixApiHandler.PATH_ADMIN_METRICS, "Bearer $validToken", "", 0)
        )

        assertEquals(403, response.status)
        assertEquals(ApiErrorCode.FORBIDDEN.name, errorOf(response.body).error.code)
    }

    /** ADMIN-клиент получает доступ к метрикам. */
    @Test
    fun `admin client can access metrics`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(
            HttpRequestContext("GET", OmnixApiHandler.PATH_ADMIN_METRICS, "Bearer $adminToken", "", 0)
        )

        assertEquals(200, response.status)
    }

    /** Превышение лимита → 429 + Retry-After. */
    @Test
    fun `rate limit exceeded returns 429 with retry after`() = runBlocking {
        val h = harness(rateLimit = RateLimitConfig(perMinute = 2, perDay = 100))

        h.handler.handle(post(requestBody()))
        h.handler.handle(post(requestBody()))
        val third = h.handler.handle(post(requestBody()))

        assertEquals(429, third.status)
        assertEquals(ApiErrorCode.RATE_LIMITED.name, errorOf(third.body).error.code)
        assertNotNull("Retry-After обязателен", third.headers["Retry-After"])
        assertEquals(2, h.providers[0].calls.get())
    }

    /** S24, 26.12: при речи без пауз переводчик глох через 40 секунд — фразы упирались в предел чата. */
    @Test
    fun `speech and translation have their own minute and do not take it from the chat`() = runBlocking {
        val stt = object : com.omnix.server.stt.SpeechToText {
            override suspend fun transcribe(audio: ByteArray, languageHint: String?) =
                com.omnix.server.stt.SttOutcome.Success("hello", "en")
        }
        val h = harness(
            rateLimit = RateLimitConfig(perMinute = 1, perDay = 100),
            translatorRateLimit = RateLimitConfig(perMinute = 4, perDay = 100),
            speechToText = stt
        )
        val phrase = """{"text":"How are you?","source":"TRANSLATE","privacyLevel":"NORMAL","requiresWeb":false}"""

        repeat(2) {
            assertEquals(200, h.handler.handle(post(sttBody(shortWav()), path = OmnixApiHandler.PATH_STT)).status)
            assertEquals(200, h.handler.handle(post(phrase)).status)
        }
        assertEquals("у переводчика тоже есть предел", 429, h.handler.handle(post(phrase)).status)
        assertEquals("минута чата не потрачена", 200, h.handler.handle(post(requestBody())).status)
        assertEquals(429, h.handler.handle(post(requestBody())).status)
    }

    @Test
    fun `AI responses are never cacheable`() = runBlocking {
        val h = harness()

        val success = h.handler.handle(post(requestBody()))
        val blocked = h.handler.handle(post(requestBody(privacy = "SENSITIVE")))

        assertEquals("no-store", success.headers["Cache-Control"])
        assertEquals("no-store", blocked.headers["Cache-Control"])
    }

    /** SENSITIVE не уходит провайдеру. */
    @Test
    fun `sensitive request is blocked by privacy policy`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(post(requestBody(privacy = "SENSITIVE")))

        assertEquals(403, response.status)
        assertEquals(
            ApiErrorCode.PRIVACY_POLICY_VIOLATION.name,
            errorOf(response.body).error.code
        )
        assertEquals("провайдер не должен вызываться", 0, h.providers[0].calls.get())
    }

    @Test
    fun `normal-labelled credential is detected and blocked server side`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(
            post(requestBody(text = "мой пароль от банка: 4821-secret", privacy = "NORMAL"))
        )

        assertEquals(403, response.status)
        assertEquals(ApiErrorCode.PRIVACY_POLICY_VIOLATION.name, errorOf(response.body).error.code)
        assertEquals(0, h.providers[0].calls.get())
    }

    @Test
    fun `sensitive system context is blocked before provider`() = runBlocking {
        val h = harness()
        val body = """{"text":"ordinary request","source":"CHAT","privacyLevel":"NORMAL","systemContext":"password=context-secret"}"""

        val response = h.handler.handle(post(body))

        assertEquals(403, response.status)
        assertEquals(ApiErrorCode.PRIVACY_POLICY_VIOLATION.name, errorOf(response.body).error.code)
        assertEquals(0, h.providers[0].calls.get())
    }

    @Test
    fun `classifier exception is unknown and fails closed before all fallback providers`() = runBlocking {
        val providers = listOf(
            FakeAiProvider.ok(ProviderId.GROQ, "must not run"),
            FakeAiProvider.ok(ProviderId.GEMINI, "must not run")
        )
        val h = harness(
            providers = providers,
            privacyClassifier = ServerPrivacyClassifier { throw IllegalStateException("classifier down") }
        )

        val response = h.handler.handle(post(requestBody(privacy = "NORMAL")))

        assertEquals(403, response.status)
        assertEquals(ApiErrorCode.PRIVACY_POLICY_VIOLATION.name, errorOf(response.body).error.code)
        assertTrue(h.providers.all { it.calls.get() == 0 })
    }

    @Test
    fun `classifier unknown result is not treated as normal`() = runBlocking {
        val h = harness(
            privacyClassifier = ServerPrivacyClassifier {
                PrivacyClassification.unknown(PrivacyReason.NOT_CLASSIFIED)
            }
        )

        val response = h.handler.handle(post(requestBody(privacy = "NORMAL")))

        assertEquals(403, response.status)
        assertEquals(0, h.providers[0].calls.get())
    }

    @Test
    fun `missing client privacy metadata requires successful server classification`() = runBlocking {
        val normal = harness()
        val normalBody = """{"text":"ordinary astronomy question","source":"CHAT"}"""
        assertEquals(200, normal.handler.handle(post(normalBody)).status)
        assertEquals(1, normal.providers[0].calls.get())

        val failed = harness(
            privacyClassifier = ServerPrivacyClassifier { throw IllegalStateException("down") }
        )
        assertEquals(403, failed.handler.handle(post(normalBody)).status)
        assertEquals(0, failed.providers[0].calls.get())
    }

    @Test
    fun `educational password question is not a privacy false positive`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(
            post(requestBody(text = "как безопасно сменить пароль", privacy = "NORMAL"))
        )

        assertEquals(200, response.status)
        assertEquals(1, h.providers[0].calls.get())
    }

    @Test
    fun `restricted cloud requires explicit per-request consent`() = runBlocking {
        val h = harness()
        val body = """{"text":"password=actual-secret","source":"CHAT","privacyLevel":"NORMAL","cloudExplicitlyAllowed":true}"""

        val response = h.handler.handle(post(body))

        assertEquals(200, response.status)
        assertEquals(1, h.providers[0].calls.get())
    }

    @Test
    fun `explicit consent never overrides unknown classifier failure`() = runBlocking {
        val providers = listOf(
            FakeAiProvider.ok(ProviderId.GROQ, "must not run"),
            FakeAiProvider.ok(ProviderId.GEMINI, "must not run")
        )
        val h = harness(
            providers = providers,
            privacyClassifier = ServerPrivacyClassifier { throw IllegalStateException("down") }
        )
        val body = """{"text":"ordinary request","privacyLevel":"SENSITIVE","cloudExplicitlyAllowed":true}"""

        val response = h.handler.handle(post(body))

        assertEquals(403, response.status)
        assertTrue(h.providers.all { it.calls.get() == 0 })
    }

    /** PRIVATE тоже блокируется политикой по умолчанию. */
    @Test
    fun `private request is blocked by default policy`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(post(requestBody(privacy = "PRIVATE")))

        assertEquals(403, response.status)
        assertEquals(0, h.providers[0].calls.get())
    }

    /** Явное разрешение в конфиге допускает PRIVATE. */
    @Test
    fun `private request allowed when policy permits`() = runBlocking {
        val h = harness(privacy = PrivacyPolicyConfig(allowPrivate = true))

        val response = h.handler.handle(post(requestBody(privacy = "PRIVATE")))

        assertEquals(200, response.status)
        assertEquals(1, h.providers[0].calls.get())
    }

    /** Fallback виден на уровне API: primary упал, ответ всё равно 200. */
    @Test
    fun `primary provider failure falls back and still returns 200`() = runBlocking {
        val h = harness(
            providers = listOf(
                FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.SERVER_ERROR, 500),
                FakeAiProvider.ok(ProviderId.GEMINI, "ответ резервного провайдера")
            )
        )

        val response = h.handler.handle(post(requestBody()))

        assertEquals(200, response.status)
        val parsed = json.decodeFromString(AiExecutionResponse.serializer(), response.body)
        assertEquals("ответ резервного провайдера", parsed.text)
    }

    /** Все провайдеры недоступны → ALL_PROVIDERS_UNAVAILABLE, без деталей. */
    @Test
    fun `all providers down returns normalized error`() = runBlocking {
        val h = harness(
            providers = listOf(
                FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.SERVER_ERROR, 500),
                FakeAiProvider.failing(ProviderId.GEMINI, ProviderFailureKind.TIMEOUT),
                FakeAiProvider.failing(ProviderId.OPENROUTER, ProviderFailureKind.CONNECTION)
            )
        )

        val response = h.handler.handle(post(requestBody()))

        assertEquals(503, response.status)
        val error = errorOf(response.body).error
        assertEquals(ApiErrorCode.ALL_PROVIDERS_UNAVAILABLE.name, error.code)
        // Никаких внутренних деталей наружу. Проверяем user-facing message,
        // а не случайный UUID requestId, который законно может содержать "500".
        assertFalse(error.message.contains("500"))
        assertFalse(error.message.contains("TIMEOUT"))
        assertFalse(error.message.lowercase().contains("exception"))
    }

    /** Единственный упавший провайдер маппится в конкретный код. */
    @Test
    fun `single provider timeout maps to provider timeout`() = runBlocking {
        val h = harness(
            providers = listOf(FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.TIMEOUT))
        )

        val response = h.handler.handle(post(requestBody()))

        assertEquals(504, response.status)
        assertEquals(ApiErrorCode.PROVIDER_TIMEOUT.name, errorOf(response.body).error.code)
    }

    /** Вопрос пришёл, когда времени на ответ уже нет: виновата связь, а не «перегруженный ИИ». */
    @Test
    fun `request that arrives too late is a timeout and not an overload`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(post(requestBody()).copy(deadlineEpochMs = System.currentTimeMillis()))

        assertEquals(504, response.status)
        assertEquals(ApiErrorCode.PROVIDER_TIMEOUT.name, errorOf(response.body).error.code)
        assertEquals(0, h.providers[0].calls.get())
    }

    /** Пустой текст → INVALID_REQUEST. */
    @Test
    fun `empty text is rejected`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(post(requestBody(text = "")))

        assertEquals(400, response.status)
        assertEquals(ApiErrorCode.INVALID_REQUEST.name, errorOf(response.body).error.code)
        assertEquals(0, h.providers[0].calls.get())
    }

    /** Слишком длинный текст → 413 PAYLOAD_TOO_LARGE (приложение говорит «Запрос слишком длинный»). */
    @Test
    fun `oversized text is rejected`() = runBlocking {
        val h = harness(validation = ValidationConfig(maxTextLength = 50, maxBodyBytes = 100_000))

        val response = h.handler.handle(post(requestBody(text = "а".repeat(200))))

        assertEquals(413, response.status)
        assertEquals(0, h.providers[0].calls.get())
    }

    /** Телефон присылает инструменты и память: до 9000 символов сервер принимает, больше — нет. */
    @Test
    fun `system context has its own limit`() = runBlocking {
        fun body(chars: Int) =
            """{"text":"привет","source":"CHAT","privacyLevel":"NORMAL","systemContext":"${"а".repeat(chars)}"}"""

        assertEquals(200, harness().handler.handle(post(body(8_600))).status)
        assertEquals(413, harness().handler.handle(post(body(9_001))).status)
    }

    /** Слишком большое тело → 413. */
    @Test
    fun `oversized body is rejected`() = runBlocking {
        val h = harness(validation = ValidationConfig(maxTextLength = 10_000, maxBodyBytes = 100))

        val response = h.handler.handle(post(requestBody(text = "а".repeat(500))))

        assertEquals(413, response.status)
        assertEquals(ApiErrorCode.PAYLOAD_TOO_LARGE.name, errorOf(response.body).error.code)
    }

    private fun imageBody(
        mime: String = "image/jpeg",
        bytes: ByteArray = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(40_000)
    ): String {
        val data = java.util.Base64.getEncoder().encodeToString(bytes)
        return """{"text":"что на фото?","source":"CHAT","privacyLevel":"NORMAL","requiresWeb":false,""" +
            """"images":[{"mimeType":"$mime","data":"$data"}]}"""
    }

    /** Картинка идёт только провайдеру с vision, тело больше 32 КБ допустимо. */
    @Test
    fun `image request goes to vision provider and may exceed text body limit`() = runBlocking {
        val text = FakeAiProvider.ok(ProviderId.GROQ, "без vision")
        val vision = FakeAiProvider(
            ProviderId.GEMINI,
            listOf(com.omnix.server.provider.ProviderResult.Success("на фото кот", "m", 1, 1, 2)),
            capabilities = com.omnix.server.provider.ProviderCapabilities(supportsVision = true)
        )
        val h = harness(providers = listOf(text, vision))

        val response = h.handler.handle(post(imageBody()))

        assertEquals(200, response.status)
        assertEquals(0, text.calls.get())
        assertEquals(1, vision.calls.get())
        assertEquals(1, vision.lastRequest!!.images.size)
    }

    @Test
    fun `image request without vision provider fails`() = runBlocking {
        val text = FakeAiProvider.ok(ProviderId.GROQ, "без vision")
        val h = harness(providers = listOf(text))

        val response = h.handler.handle(post(imageBody()))

        assertTrue(response.status >= 400)
        assertEquals(0, text.calls.get())
    }

    @Test
    fun `image with wrong type is rejected before any provider`() = runBlocking {
        val p = FakeAiProvider(
            ProviderId.GEMINI,
            listOf(com.omnix.server.provider.ProviderResult.Success("x", "m")),
            capabilities = com.omnix.server.provider.ProviderCapabilities(supportsVision = true)
        )
        val h = harness(providers = listOf(p))

        val response = h.handler.handle(post(imageBody(mime = "image/gif")))

        assertEquals(400, response.status)
        assertEquals(0, p.calls.get())
    }

    /** Текст файла больше обычного предела тела (32 КБ) принимается и доходит до провайдера. */
    @Test
    fun `long text attachment is accepted and reaches provider`() = runBlocking {
        val p = FakeAiProvider.ok(ProviderId.GROQ, "ответ по файлу")
        val h = harness(providers = listOf(p))
        val text = "строка файла ".repeat(2_500)
        val body = """{"text":"О чём файл?","source":"CHAT","privacyLevel":"NORMAL","requiresWeb":false,""" +
            """"attachments":[{"name":"a.docx","text":"$text","kind":"docx"}]}"""

        val response = h.handler.handle(post(body))

        assertEquals(200, response.status)
        assertEquals(1, p.lastRequest!!.attachments.size)
        assertEquals("a.docx", p.lastRequest!!.attachments[0].name)
    }

    /** Переводчик получает роль переводчика, а не ассистента, и не урезанный бюджет ответа. */
    @Test
    fun `translate request uses interpreter role not assistant`() = runBlocking {
        val p = FakeAiProvider.ok(ProviderId.GROQ, "Как дела?")
        val h = harness(providers = listOf(p))
        val body = """{"text":"How are you?","source":"TRANSLATE","privacyLevel":"NORMAL","requiresWeb":false,""" +
            """"systemContext":"Source language: English. Target language: Russian."}"""

        val response = h.handler.handle(post(body))

        assertEquals(200, response.status)
        val sent = p.lastRequest!!
        assertTrue(sent.systemPrompt.startsWith("You are a professional conference and diplomatic interpreter"))
        assertTrue(sent.systemPrompt.endsWith("Source language: English. Target language: Russian."))
        assertFalse("роль ассистента не должна попадать в перевод", sent.systemPrompt.contains("Ты OMNIX"))
        assertEquals(AiGenerationConfig().translateMaxTokens, sent.maxTokens)
        assertEquals(0.2, sent.temperature, 1e-9)
        assertEquals("low", sent.reasoningEffort)
    }

    /** Перевод не тратит суточный лимит Groq: первым идёт Gemini Flash-Lite. */
    @Test
    fun `translate goes to gemini lite first and groq stays a fallback`() = runBlocking {
        val groq = FakeAiProvider.ok(ProviderId.GROQ, "groq")
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI, "Как дела?")
        val h = harness(providers = listOf(groq, gemini))
        val body = """{"text":"How are you?","source":"TRANSLATE","privacyLevel":"NORMAL","requiresWeb":false}"""

        val response = h.handler.handle(post(body))

        assertEquals(200, response.status)
        assertEquals(0, groq.calls.get())
        assertEquals(AiGenerationConfig().freeTierGeminiModel, gemini.lastRequest!!.modelOverride)
    }

    /** Проверка команды: свои правила, быстрая модель Groq и никогда не Claude. */
    @Test
    fun `command check goes to the small groq model and never to pro`() = runBlocking {
        val groq = FakeAiProvider.ok(ProviderId.GROQ, "{\"ok\":true}")
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI, "gemini")
        val claude = FakeAiProvider.ok(ProviderId.ANTHROPIC, "claude")
        val h = harness(providers = listOf(claude, gemini, groq))
        val body = """{"text":"включи фонарик","source":"COMMAND","privacyLevel":"NORMAL","requiresWeb":false,""" +
            """"tier":"pro","systemContext":"Предложенное действие: фонарик"}"""

        val response = h.handler.handle(post(body))

        assertEquals(200, response.status)
        assertTrue(response.body, response.body.contains("ok"))
        assertEquals(0, claude.calls.get())
        assertEquals(0, gemini.calls.get())
        val sent = groq.lastRequest!!
        assertEquals(AiGenerationConfig.DEFAULT_COMMAND_GROQ_MODEL, sent.smallGroqModel)
        assertTrue(sent.systemPrompt.startsWith("Ты проверяешь команды голосового помощника"))
        assertTrue(sent.systemPrompt.endsWith("Предложенное действие: фонарик"))
        assertEquals(AiGenerationConfig().commandMaxTokens, sent.maxTokens)
        assertEquals(0.0, sent.temperature, 1e-9)
        assertEquals("low", sent.reasoningEffort)
    }

    /** Groq не ответил — проверяет Gemini Flash-Lite, а не медленная основная модель. */
    @Test
    fun `command check falls back to gemini lite`() = runBlocking {
        val groq = FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.RATE_LIMITED, 429)
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI, "{\"ok\":false}")
        val h = harness(providers = listOf(groq, gemini))
        val body = """{"text":"не включай фонарик","source":"COMMAND","privacyLevel":"NORMAL","requiresWeb":false}"""

        assertEquals(200, h.handler.handle(post(body)).status)
        assertEquals(1, gemini.calls.get())
        assertEquals(AiGenerationConfig().freeTierGeminiModel, gemini.lastRequest!!.modelOverride)
    }

    /** «Забудь мой адрес»: своя инструкция, Flash-Lite и никогда не Claude. */
    @Test
    fun `memory request goes to its own groq model and never to pro`() = runBlocking {
        val groq = FakeAiProvider.ok(ProviderId.GROQ, "groq")
        val gemini = FakeAiProvider.ok(ProviderId.GEMINI, "{\"kind\":\"forget\"}")
        val claude = FakeAiProvider.ok(ProviderId.ANTHROPIC, "claude")
        val h = harness(providers = listOf(claude, groq, gemini))
        val body = """{"text":"1: я живу на Парахате\\n\\nRequest: забудь мой адрес","source":"MEMORY",""" +
            """"privacyLevel":"NORMAL","requiresWeb":false,"tier":"pro"}"""

        assertEquals(200, h.handler.handle(post(body)).status)
        assertEquals(0, claude.calls.get())
        assertEquals(0, gemini.calls.get())
        val sent = groq.lastRequest!!
        assertEquals(AiGenerationConfig.DEFAULT_MEMORY_GROQ_MODEL, sent.smallGroqModel)
        assertTrue(sent.systemPrompt.startsWith("You maintain the memory of a personal assistant"))
        assertEquals(AiGenerationConfig().memoryMaxTokens, sent.maxTokens)
        assertEquals(0.0, sent.temperature, 1e-9)
    }

    /** PDF без текста (скан) уходит только модели, которая читает документы. */
    @Test
    fun `scanned pdf goes only to document provider`() = runBlocking {
        val plain = FakeAiProvider.ok(ProviderId.GROQ, "не читает pdf")
        val reader = FakeAiProvider(
            ProviderId.GEMINI,
            listOf(com.omnix.server.provider.ProviderResult.Success("в pdf договор", "m", 1, 1, 2)),
            capabilities = com.omnix.server.provider.ProviderCapabilities(supportsDocuments = true)
        )
        val h = harness(providers = listOf(plain, reader))
        val data = java.util.Base64.getEncoder().encodeToString("%PDF-1.4\n".toByteArray() + ByteArray(50_000))
        val body = """{"text":"Что в документе?","source":"CHAT","privacyLevel":"NORMAL","requiresWeb":false,""" +
            """"documents":[{"mimeType":"application/pdf","data":"$data","name":"скан.pdf"}]}"""

        val response = h.handler.handle(post(body))

        assertEquals(200, response.status)
        assertEquals(0, plain.calls.get())
        assertEquals(1, reader.lastRequest!!.documents.size)
    }

    @Test
    fun `fake pdf is rejected`() = runBlocking {
        val p = FakeAiProvider.ok(ProviderId.GROQ)
        val h = harness(providers = listOf(p))
        val data = java.util.Base64.getEncoder().encodeToString("not a pdf".toByteArray())
        val body = """{"text":"Что в документе?","source":"CHAT","privacyLevel":"NORMAL","requiresWeb":false,""" +
            """"documents":[{"mimeType":"application/pdf","data":"$data","name":"x.pdf","fallbackText":"x"}]}"""

        val response = h.handler.handle(post(body))

        assertEquals(400, response.status)
        assertEquals(0, p.calls.get())
    }

    @Test
    fun `big body without images is still rejected`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(post(requestBody(text = "а".repeat(7_000) + " ").let {
            it.dropLast(1) + ""","history":[{"role":"user","content":"${"б".repeat(7_000)}"},{"role":"assistant","content":"${"в".repeat(7_000)}"}]}"""
        }))

        assertEquals(413, response.status)
    }

    /** Некорректный JSON → INVALID_REQUEST без утечки деталей парсера. */
    @Test
    fun `malformed json returns invalid request`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(post("{not json"))

        assertEquals(400, response.status)
        assertFalse(response.body.lowercase().contains("serializ"))
    }

    /** Клиент НЕ может выбрать провайдера — поле игнорируется. */
    @Test
    fun `client cannot choose provider`() = runBlocking {
        val h = harness(
            providers = listOf(
                FakeAiProvider.ok(ProviderId.GROQ, "от groq"),
                FakeAiProvider.ok(ProviderId.GEMINI, "от gemini")
            )
        )

        val body = """{"text":"тест","source":"CHAT","privacyLevel":"NORMAL",""" +
            """"requiresWeb":false,"provider":"groq"}"""
        val response = h.handler.handle(post(body))

        assertEquals(200, response.status)
        val parsed = json.decodeFromString(AiExecutionResponse.serializer(), response.body)
        // Выбор остался за сервером: бесплатному тарифу отвечает Gemini.
        assertEquals("от gemini", parsed.text)
    }

    /** requestId клиента прокидывается сквозь весь конвейер. */
    @Test
    fun `client request id is propagated`() = runBlocking {
        val h = harness()
        val body = """{"text":"тест","source":"CHAT","privacyLevel":"NORMAL",""" +
            """"requiresWeb":false,"requestId":"client-req-42"}"""

        val response = h.handler.handle(post(body))

        val parsed = json.decodeFromString(AiExecutionResponse.serializer(), response.body)
        assertEquals("client-req-42", parsed.requestId)
        assertEquals("client-req-42", h.usage.all().first().requestId)
    }

    /** Usage пишется и на успех, и на ошибку. */
    @Test
    fun `usage is recorded for success and failure`() = runBlocking {
        val h = harness(
            providers = listOf(FakeAiProvider.failing(ProviderId.GROQ, ProviderFailureKind.TIMEOUT))
        )
        h.handler.handle(post(requestBody()))

        val records = h.usage.all()
        assertEquals(1, records.size)
        val record = records.first()
        assertFalse(record.success)
        assertEquals(ApiErrorCode.PROVIDER_TIMEOUT.name, record.errorCode)
        assertEquals("android-1", record.clientId)

        val ok = harness()
        ok.handler.handle(post(requestBody()))
        val okRecord = ok.usage.all().first()
        assertTrue(okRecord.success)
        assertEquals(30L, okRecord.totalTokens)
        assertEquals("GROQ", okRecord.provider)
    }

    /** Usage НЕ хранит текст промпта — только его длину (privacy). */
    @Test
    fun `usage does not store prompt text`() = runBlocking {
        val h = harness()
        val secret = "мой секретный вопрос про здоровье"
        h.handler.handle(post(requestBody(text = secret)))

        val record = h.usage.all().first()
        assertEquals(secret.length, record.promptChars)
        // В записи нет ни одного поля с самим текстом.
        assertFalse(record.toString().contains("секретный"))
    }

    /** Метрики считают запросы и ошибки. */
    @Test
    fun `metrics track requests`() = runBlocking {
        val h = harness()
        h.handler.handle(post(requestBody()))
        h.handler.handle(post(requestBody(privacy = "SENSITIVE")))

        val snapshot = h.metrics.snapshot()
        assertEquals(2L, snapshot["requests_total"])
        assertEquals(1L, snapshot["requests_success"])
        assertEquals(1L, snapshot["privacy_blocked_total"])
    }

    /** Health-эндпоинт доступен без авторизации. */
    @Test
    fun `health endpoint is public`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(
            HttpRequestContext("GET", OmnixApiHandler.PATH_HEALTH, null, "", 0)
        )

        assertEquals(200, response.status)
    }

    /** Неизвестный путь → 404, без раскрытия структуры. */
    @Test
    fun `unknown path returns 404`() = runBlocking {
        val h = harness()

        val response = h.handler.handle(
            HttpRequestContext("GET", "/v1/secret", "Bearer $validToken", "", 0)
        )

        assertEquals(404, response.status)
    }

    @Test
    fun `known endpoint with wrong method returns 405`() = runBlocking {
        val h = harness()
        for ((method, path) in listOf(
            "POST" to OmnixApiHandler.PATH_HEALTH,
            "GET" to OmnixApiHandler.PATH_EXECUTE,
            "POST" to OmnixApiHandler.PATH_ADMIN_METRICS
        )) {
            val response = h.handler.handle(HttpRequestContext(method, path, null, "", 0))
            assertEquals("$method $path", 405, response.status)
        }
    }

    @Test
    fun `UTF-8 byte size is enforced even when supplied content length is wrong`() = runBlocking {
        val h = harness(validation = ValidationConfig(maxTextLength = 100, maxBodyBytes = 50))
        val body = requestBody(text = "😀".repeat(20))

        // Direct handler callers must not be able to bypass byte limit by
        // reporting a fake Content-Length or relying on UTF-16 String.length.
        val response = h.handler.handle(
            HttpRequestContext("POST", OmnixApiHandler.PATH_EXECUTE, "Bearer $validToken", body, 1)
        )

        assertEquals(413, response.status)
        assertEquals(0, h.providers[0].calls.get())
    }

    @Test
    fun `blank and overlong request ids are replaced rather than reflected`() = runBlocking {
        val h = harness()
        for (badId in listOf("", "x".repeat(65))) {
            val body = """{"text":"test","requestId":"$badId"}"""
            val response = h.handler.handle(post(body))
            val parsed = json.decodeFromString(AiExecutionResponse.serializer(), response.body)
            assertTrue(parsed.requestId.isNotBlank())
            assertTrue(parsed.requestId.length <= 64)
            assertTrue(parsed.requestId != badId)
        }
    }

    @Test
    fun `malformed requests consume rate budget but never reach provider`() = runBlocking {
        val h = harness(rateLimit = RateLimitConfig(perMinute = 1, perDay = 10))

        val malformed = h.handler.handle(post("{bad"))
        val next = h.handler.handle(post(requestBody()))

        assertEquals(400, malformed.status)
        assertEquals(429, next.status)
        assertEquals(0, h.providers[0].calls.get())
    }

    /** CR-03: клиентская история доходит до провайдера как ProviderRequest.history. */
    @Test
    fun `history flows end-to-end from DTO to provider`() = runBlocking {
        val groq = FakeAiProvider.ok(ProviderId.GROQ, "ok")
        val h = harness(providers = listOf(groq))
        val body = requestBody(
            text = "а теперь подробнее?",
            history = """[{"role":"user","content":"привет"},{"role":"assistant","content":"здравствуйте"},{"role":"MODEL","content":"чем могу помочь"}]"""
        )
        val response = h.handler.handle(post(body))
        assertEquals(200, response.status)
        val req = groq.lastRequest!!
        assertEquals("а теперь подробнее?", req.prompt)
        // "MODEL" должен быть нормализован в "assistant".
        val roles = req.history.map { it.role }
        assertEquals(listOf("user", "assistant", "assistant"), roles)
        assertEquals("здравствуйте", req.history[1].content)
    }

    private fun sttBody(audio: ByteArray, hint: String? = null): String {
        val b64 = java.util.Base64.getEncoder().encodeToString(audio)
        return if (hint == null) """{"audio":"$b64"}""" else """{"audio":"$b64","languageHint":"$hint"}"""
    }

    private fun shortWav(): ByteArray = ByteArray(44 + 16_000).also {
        "RIFF".toByteArray().copyInto(it, 0)
        "WAVE".toByteArray().copyInto(it, 8)
    }

    /** Переводчик «по наушнику на каждого»: фраза → текст и язык. */
    @Test
    fun `stt returns text and detected language`() = runBlocking {
        var hint: String? = "unset"
        val stt = object : com.omnix.server.stt.SpeechToText {
            override suspend fun transcribe(wav: ByteArray, languageHint: String?): com.omnix.server.stt.SttOutcome {
                hint = languageHint
                return com.omnix.server.stt.SttOutcome.Success("Salam", "tk")
            }
        }
        val h = harness(speechToText = stt)
        val response = h.handler.handle(post(sttBody(shortWav()), path = OmnixApiHandler.PATH_STT))
        assertEquals(200, response.status)
        val body = json.decodeFromString(com.omnix.server.api.SttResponse.serializer(), response.body)
        assertEquals("Salam", body.text)
        assertEquals("tk", body.language)
        assertEquals(null, hint)
    }

    @Test
    fun `stt requires a token and valid audio`() = runBlocking {
        val stt = object : com.omnix.server.stt.SpeechToText {
            override suspend fun transcribe(wav: ByteArray, languageHint: String?) =
                com.omnix.server.stt.SttOutcome.Success("x", "ru")
        }
        val h = harness(speechToText = stt)
        assertEquals(401, h.handler.handle(post(sttBody(shortWav()), token = null, path = OmnixApiHandler.PATH_STT)).status)
        assertEquals(400, h.handler.handle(post("""{"audio":"%%%"}""", path = OmnixApiHandler.PATH_STT)).status)
        assertEquals(400, h.handler.handle(post(sttBody(ByteArray(200)), path = OmnixApiHandler.PATH_STT)).status)
    }

    @Test
    fun `stt without a configured recogniser is unavailable, not a crash`() = runBlocking {
        val response = harness().handler.handle(post(sttBody(shortWav()), path = OmnixApiHandler.PATH_STT))
        assertEquals(503, response.status)
    }

    /** Чат получает свои правила (развёрнуто, markdown) и бюджет; голос — короткие. */
    @Test
    fun `chat and voice get their own answer rules`() = runBlocking {
        val groq = FakeAiProvider.ok(ProviderId.GROQ, "ok")
        val h = harness(providers = listOf(groq))

        assertEquals(200, h.handler.handle(post("""{"text":"Объясни, как работает ИИ","source":"CHAT"}""")).status)
        val chat = groq.lastRequest!!
        assertTrue(chat.systemPrompt.startsWith(AiGenerationConfig.DEFAULT_CHAT_SYSTEM_PROMPT))
        assertEquals(RequestCostEstimator.CHAT_SIMPLE_MAX_OUTPUT_TOKENS, chat.maxTokens)

        assertEquals(200, h.handler.handle(post(requestBody(text = "Объясни, как работает память"))).status)
        val voice = groq.lastRequest!!
        assertTrue(voice.systemPrompt.startsWith(AiGenerationConfig.DEFAULT_SYSTEM_PROMPT))
        assertEquals(RequestCostEstimator.SIMPLE_MAX_OUTPUT_TOKENS, voice.maxTokens)
    }

    /** CR-03: пустая история работает как раньше — в ProviderRequest.history пусто. */
    @Test
    fun `empty history behaves like pre-CR-03`() = runBlocking {
        val groq = FakeAiProvider.ok(ProviderId.GROQ, "ok")
        val h = harness(providers = listOf(groq))
        val response = h.handler.handle(post(requestBody()))
        assertEquals(200, response.status)
        assertTrue(groq.lastRequest!!.history.isEmpty())
    }

    /**
     * Неизвестная роль и пустой текст в истории не валят запрос: такие
     * сообщения отбрасываются. В v344 клиентская роль "error" (красный пузырь
     * ошибки) превращала каждый следующий ответ в INVALID_REQUEST.
     */
    @Test
    fun `unknown history roles and blank messages are dropped, not rejected`() = runBlocking {
        val groq = FakeAiProvider.ok(ProviderId.GROQ, "ok")
        val h = harness(providers = listOf(groq))
        val body = requestBody(
            history = """[{"role":"user","content":"открой ютуб"},{"role":"error","content":"Приложение не установлено"},""" +
                """{"role":"assistant","content":" "},{"role":"potato","content":"test"},{"role":"assistant","content":"Открываю"}]"""
        )
        val response = h.handler.handle(post(body))
        assertEquals(200, response.status)
        assertEquals(listOf("user", "assistant"), groq.lastRequest!!.history.map { it.role })
        assertEquals("Открываю", groq.lastRequest!!.history[1].content)
    }

    /** CR-03: гигантское сообщение истории не уходит провайдеру целиком, но и не ломает разговор. */
    @Test
    fun `overlong history message is truncated instead of failing the conversation`() = runBlocking {
        val h = harness(validation = ValidationConfig(maxTextLength = 50, maxBodyBytes = 100_000))
        val body = requestBody(history = """[{"role":"user","content":"${"x".repeat(2_000)}"}]""")
        val response = h.handler.handle(post(body))
        assertEquals(200, response.status)
        assertEquals(50, h.providers[0].lastRequest!!.history.single().content.length)
    }

    /** CR-16: запрос с requiresWeb=true доходит до Gemini web-capable провайдера. */
    @Test
    fun `requiresWeb request reaches web-capable provider`() = runBlocking {
        val groqNoWeb = FakeAiProvider.ok(ProviderId.GROQ, "groq")
        val geminiWeb = FakeAiProvider(
            id = ProviderId.GEMINI,
            script = listOf(ProviderResult.Success("из сети", "gemini-test", 1, 2, 3)),
            capabilities = ProviderCapabilities(supportsChat = true, supportsWeb = true)
        )
        val h = harness(providers = listOf(groqNoWeb, geminiWeb))
        val response = h.handler.handle(post(requestBody(requiresWeb = true)))
        assertEquals(200, response.status)
        val parsed = json.decodeFromString(AiExecutionResponse.serializer(), response.body)
        assertEquals("из сети", parsed.text)
        assertEquals(0, groqNoWeb.calls.get())
        assertEquals(1, geminiWeb.calls.get())
        // requiresWeb должен дойти до провайдерного запроса.
        assertEquals(true, geminiWeb.lastRequest!!.requiresWeb)
    }
}
