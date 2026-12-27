package com.omnix.server.http

import com.omnix.server.api.AiExecutionRequest
import com.omnix.server.api.AiExecutionResponse
import com.omnix.server.api.ApiErrorCode
import com.omnix.server.api.ApiRequestSource
import com.omnix.server.auth.AuthResult
import com.omnix.server.auth.Authenticator
import com.omnix.server.auth.Authorizer
import com.omnix.server.auth.Permission
import com.omnix.server.config.ValidationConfig
import com.omnix.server.observability.Metrics
import com.omnix.server.observability.StructuredLogger
import com.omnix.server.ratelimit.RateLimitDecision
import com.omnix.server.ratelimit.RateLimiter
import com.omnix.server.router.AiRouter
import com.omnix.server.router.RepeatedQuestions
import com.omnix.server.router.RouterResult
import kotlinx.serialization.json.Json
import kotlin.text.Charsets
import java.util.UUID
/** Входящий HTTP-запрос, независимый от конкретного HTTP-сервера. */
data class HttpRequestContext(
    val method: String,
    val path: String,
    val authorizationHeader: String?,
    val body: String,
    val contentLength: Long,
    val headers: Map<String, String> = emptyMap(),
    val remoteAddress: String? = null,
    /** Raw query string (после '?', без него). null = query отсутствует. */
    val rawQuery: String? = null,
    val scheme: String = "http",
    val host: String? = null,
    val viaTrustedProxy: Boolean = false,
    /**
     * CR-06: wall-clock deadline (epoch ms) до которого обработчик должен
     * завершиться. null — использовать серверный default. Провайдер-менеджер
     * использует это значение для early-out при исчерпании бюджета между
     * провайдерами/попытками.
     */
    val deadlineEpochMs: Long? = null
) {
    fun header(name: String): String? = headers.entries
        .firstOrNull { it.key.equals(name, ignoreCase = true) }
        ?.value
}

/** Ответ, готовый к сериализации. */
data class HttpResponseContext(
    val status: Int,
    val body: String,
    val headers: Map<String, String> = mapOf("Cache-Control" to "no-store"),
    /** Двоичный ответ (звук для колонки) вместо [body]. */
    val bytes: ByteArray? = null
)

/**
 * Обработчик OMNIX API.
 *
 * Порядок middleware строго соответствует ТЗ (пункт 6: auth ДО AI Router):
 *
 * ```
 * Request
 *   → размер тела
 *   → Authentication  (кто это)
 *   → Authorization   (что можно)
 *   → Rate Limit      (сколько можно)
 *   → AI Router
 * ```
 *
 * Выделен из транспортного слоя, чтобы весь конвейер тестировался без
 * поднятия реального сокета.
 */
class OmnixApiHandler(
    private val authenticator: Authenticator,
    private val authorizer: Authorizer,
    private val rateLimiter: RateLimiter,
    private val router: AiRouter,
    private val validation: ValidationConfig,
    private val logger: StructuredLogger,
    private val metrics: Metrics,
    private val json: Json,
    private val healthProvider: () -> String = { "{}" },
    private val metricsProvider: () -> String = { "{}" },
    /** P1-1: Prometheus text format для PATH_ADMIN_METRICS_PROMETHEUS. */
    private val prometheusMetricsProvider: () -> String = { "" },
    private val entitlementChecker: (com.omnix.server.auth.AuthenticatedClient) -> Boolean = { true },
    private val extensionHandler: suspend (HttpRequestContext) -> HttpResponseContext? = { null },
    /**
     * CR-15: внешняя ссылка на ту же health-лямбду, чтобы отдельный
     * health-kickoff в Main мог использовать её без DB/AI-пула. По умолчанию
     * совпадает с healthProvider (нужно для тестов, которые создают
     * OmnixApiHandler напрямую).
     */
    private val healthProviderFunc: (() -> String)? = null,
    /** Распознавание речи для переводчика; null — эндпоинт отвечает 503. */
    private val speechToText: com.omnix.server.stt.SpeechToText? = null,
    /** Веб-поиск; null — эндпоинт отвечает SEARCH_UNAVAILABLE. */
    private val searchProvider: com.omnix.server.search.SearchProvider? = null,
    /** Бюджет ИИ в деньгах: поиск тоже его тратит. null — без бюджета (тесты). */
    private val aiBudgetGate: com.omnix.server.license.AiBudgetGate? = null,
    /** Учёт цены поиска для бюджета. */
    private val usageRepository: com.omnix.server.usage.UsageRepository? = null,
    /** Речь и перевод (source = TRANSLATE): свой минутный предел, иначе переводчик глохнет через 40 секунд. */
    private val translatorRateLimiter: RateLimiter = rateLimiter,
    /** Каталог песен; null — ключа нет, эндпоинты музыки отвечают MUSIC_DISABLED. */
    private val musicCatalog: com.omnix.server.music.MusicCatalog? = null,
    /** Музыка ничего не стоит и запросы ИИ отнимать не должна: у неё свой предел. */
    private val musicRateLimiter: RateLimiter = rateLimiter
) {
    private val speechHandler = SpeechHttpHandler(
        authenticator = authenticator,
        authorizer = authorizer,
        rateLimiter = translatorRateLimiter,
        validation = validation,
        logger = logger,
        metrics = metrics,
        json = json,
        entitlementChecker = entitlementChecker,
        speechToText = speechToText,
        aiBudgetGate = aiBudgetGate,
        usageRepository = usageRepository
    )

    private val searchHandler = SearchHttpHandler(
        authenticator = authenticator,
        authorizer = authorizer,
        rateLimiter = rateLimiter,
        validation = validation,
        logger = logger,
        metrics = metrics,
        json = json,
        entitlementChecker = entitlementChecker,
        searchProvider = searchProvider,
        aiBudgetGate = aiBudgetGate,
        usageRepository = usageRepository
    )

    private val repeatedQuestions = RepeatedQuestions()

    private val musicHandler = MusicHttpHandler(
        authenticator = authenticator,
        authorizer = authorizer,
        rateLimiter = musicRateLimiter,
        validation = validation,
        logger = logger,
        metrics = metrics,
        json = json,
        entitlementChecker = entitlementChecker,
        catalog = musicCatalog
    )

    /** Внешний (main-kickoff) вход в health — то же самое, что и PATH_HEALTH. */
    fun healthSnapshot(): String = (healthProviderFunc ?: healthProvider)()
    companion object {
        const val PATH_EXECUTE = "/v1/ai/execute"
        const val PATH_STT = "/v1/stt/transcribe"
        const val PATH_SEARCH = "/v1/search"
        const val PATH_MUSIC_SEARCH = "/v1/music/search"
        const val PATH_MUSIC_LINK = "/v1/music/link"

        /** Заголовок идентификатора устройства для привязки токена (V007). */
        const val HEADER_DEVICE_ID = "X-Omnix-Device"
        const val PATH_HEALTH = "/v1/health"
        const val PATH_ADMIN_METRICS = "/v1/admin/metrics"
        const val PATH_ADMIN_METRICS_PROMETHEUS = "/v1/admin/metrics/prometheus"
        private const val PROVIDERS_RETRY_AFTER_SECONDS = 30
    }

    private fun HttpRequestContext.deviceIdHeader(): String? =
        headers.entries
            .firstOrNull { it.key.equals(HEADER_DEVICE_ID, ignoreCase = true) }
            ?.value?.trim()?.takeIf { it.isNotEmpty() }

    suspend fun handle(request: HttpRequestContext): HttpResponseContext {
        // Порядок middleware тот же, но для POST /v1/ai/execute парсим
        // тело ровно один раз (M-01): requestId берём из уже
        // распарсенного объекта, size-check идёт по body.length (строка
        // уже в памяти, вторая конвертация в ByteArray бессмысленна).
        val path = request.path
        val method = request.method

        return when {
            path == PATH_HEALTH && method == "GET" ->
                HttpResponseContext(200, healthProvider())

            path == PATH_ADMIN_METRICS && method == "GET" ->
                handleAdminMetrics(request, newRequestId())

            path == PATH_ADMIN_METRICS_PROMETHEUS && method == "GET" ->
                handleAdminMetricsPrometheus(request)

            path == PATH_EXECUTE && method == "POST" ->
                handleExecute(request)

            path == PATH_STT && method == "POST" ->
                speechHandler.handle(request)

            path == PATH_SEARCH && method == "POST" ->
                searchHandler.handle(request)

            path == PATH_MUSIC_SEARCH && method == "POST" ->
                musicHandler.search(request)

            path == PATH_MUSIC_LINK && method == "POST" ->
                musicHandler.link(request)

            path == PATH_STT ||
                path == PATH_SEARCH ||
                path == PATH_MUSIC_SEARCH ||
                path == PATH_MUSIC_LINK ||
                path == PATH_EXECUTE ||
                path == PATH_ADMIN_METRICS ||
                path == PATH_ADMIN_METRICS_PROMETHEUS ||
                path == PATH_HEALTH ->
                error(ApiErrorCode.INVALID_REQUEST, newRequestId(), 405)

            else -> extensionHandler(request)
                ?: error(ApiErrorCode.INVALID_REQUEST, newRequestId(), 404)
        }
    }

    private fun allowedBodyBytes(parsed: AiExecutionRequest?): Long = when {
        parsed == null -> validation.maxBodyBytes
        parsed.documents.isNotEmpty() -> maxOf(validation.maxBodyBytes, validation.maxDocumentBodyBytes)
        parsed.images.isNotEmpty() -> maxOf(validation.maxBodyBytes, validation.maxImageBodyBytes)
        parsed.attachments.isNotEmpty() -> maxOf(validation.maxBodyBytes, validation.maxAttachmentBodyBytes)
        else -> validation.maxBodyBytes
    }

    private suspend fun handleExecute(
        request: HttpRequestContext
    ): HttpResponseContext {
        // ------------------------------------------------- 0. Размер тела
        // M-01: content-length доверяем как upper-bound. Реальную проверку
        // делаем по UTF-8 байтам — String.length считает UTF-16 code units
        // (для CJK/кириллицы занижает размер в 2-3 раза), поэтому для
        // accurate size-check нужна разовая конвертация в UTF-8 byte count.
        // ByteArray создаётся один раз и отпускается; парсинг идёт
        // напрямую из строки без повторного выделения.
        val bodySize = request.body.toByteArray(Charsets.UTF_8).size.toLong()
        val overTextLimit = request.contentLength > validation.maxBodyBytes ||
            bodySize > validation.maxBodyBytes
        // Тело больше обычного допустимо только у запроса с картинками, PDF или
        // текстами файлов, каждому свой предел. Тяжёлое тело без таких полей
        // отклоняем ДО парсинга: парсить мегабайты до аутентификации незачем.
        val hardLimit = validation.maxExecuteBodyBytes()
        val mayCarryFiles = request.body.contains("\"images\"") ||
            request.body.contains("\"documents\"") ||
            request.body.contains("\"attachments\"")
        if (overTextLimit && (
                request.contentLength > hardLimit ||
                    bodySize > hardLimit ||
                    !mayCarryFiles
                )
        ) {
            return error(ApiErrorCode.PAYLOAD_TOO_LARGE, newRequestId())
        }

        // ------------------------------------------------- 1. Парсинг тела (M-01: ОДИН раз)
        // Anti-DoS: parse выполняется сразу, но 400 возвращается только ПОСЛЕ
        // rate limit — malformed-запросы расходуют бюджет клиента, а не
        // бесплатный parse-flood (тест: malformed requests consume rate
        // budget but never reach provider).
        var parseError: String? = null
        val parsed: AiExecutionRequest? = try {
            json.decodeFromString(AiExecutionRequest.serializer(), request.body)
        } catch (e: Exception) {
            parseError = e.javaClass.simpleName
            null
        }

        // Предел по тому, что реально пришло: без файлов — обычный, с PDF — самый большой.
        if (overTextLimit && maxOf(request.contentLength, bodySize) > allowedBodyBytes(parsed)) {
            return error(ApiErrorCode.PAYLOAD_TOO_LARGE, newRequestId())
        }

        // Сквозной requestId: клиентский (если валидный), либо свой.
        val requestId = parsed?.requestId
            ?.takeIf { it.isNotBlank() && it.length <= 64 }
            ?: newRequestId()

        // ------------------------------------------------- 2. Authentication
        // V007: enforcement-путь требует устройство — omx_-токен сверяется
        // с привязкой к X-Omnix-Device (клиент не источник истины).
        val client = when (
            val auth = authenticator.authenticate(
                request.authorizationHeader,
                request.deviceIdHeader()
            )
        ) {
            is AuthResult.Success -> auth.client
            AuthResult.MissingCredentials, AuthResult.InvalidCredentials -> {
                metrics.recordUnauthorized()
                logger.warn("unauthorized request", "requestId" to requestId, "path" to request.path)
                return error(ApiErrorCode.UNAUTHORIZED, requestId)
            }
        }

        // ------------------------------------------------- 3. Authorization
        if (!authorizer.isAllowed(client, Permission.EXECUTE_AI)) {
            logger.warn(
                "forbidden request",
                "requestId" to requestId,
                "clientId" to client.clientId,
                "tier" to client.tier.name
            )
            return error(ApiErrorCode.FORBIDDEN, requestId)
        }

        // Entitlement is server-side. Authentication alone never proves payment.
        if (client.tier !in setOf(
                com.omnix.server.auth.ClientTier.ADMIN,
                com.omnix.server.auth.ClientTier.INTERNAL
            ) && !entitlementChecker(client)
        ) {
            return error(ApiErrorCode.PAYMENT_REQUIRED, requestId)
        }

        // ------------------------------------------------- 4. Rate limit
        val limiter = if (parsed?.source == ApiRequestSource.TRANSLATE) translatorRateLimiter else rateLimiter
        when (val decision = limiter.check(client.clientId)) {
            is RateLimitDecision.Limited -> {
                metrics.recordRateLimited()
                logger.warn(
                    "rate limited",
                    "requestId" to requestId,
                    "clientId" to client.clientId,
                    "scope" to decision.scope
                )
                return error(
                    ApiErrorCode.RATE_LIMITED,
                    requestId,
                    headers = mapOf("Retry-After" to decision.retryAfterSeconds.toString())
                )
            }
            RateLimitDecision.Allowed -> Unit
        }

        // 400 отдаём только после rate limit (см. комментарий к парсингу выше).
        if (parsed == null) {
            logger.warn(
                "malformed request body",
                "requestId" to requestId,
                "error" to (parseError ?: "unknown")
            )
            return error(ApiErrorCode.INVALID_REQUEST, requestId)
        }

        // ------------------------------------------------- 5. AI Router
        // CR-06: прокидываем deadline из HttpRequestContext (выставлен
        // Main.kt на основании X-Request-Deadline / server default).
        val result = repeatedQuestions.answerOnce(client.clientId, parsed) {
            router.execute(parsed, client, requestId, request.deadlineEpochMs)
        }
        return when (result) {
            is RouterResult.Success -> {
                val payload = AiExecutionResponse(
                    text = result.text,
                    requestId = result.requestId,
                    provider = result.provider,
                    model = result.model,
                    tier = result.tier,
                    aiLeft = result.aiLeft?.let { com.omnix.server.api.AiLeftDto(it) }
                )
                HttpResponseContext(
                    status = 200,
                    body = json.encodeToString(AiExecutionResponse.serializer(), payload)
                )
            }

            is RouterResult.Failure -> error(result.code, result.requestId, headers = quotaHeaders(result))
        }
    }

    /** QUOTA_EXCEEDED: когда обновится и какая корзина кончилась — для понятного сообщения в приложении. */
    private fun quotaHeaders(result: RouterResult.Failure): Map<String, String> = buildMap {
        result.retryAfterSeconds?.let { put("Retry-After", it.toString()) }
        // Квоты облачных провайдеров исчерпаны/недоступны: подсказываем, когда пробовать снова.
        if (result.code == ApiErrorCode.ALL_PROVIDERS_UNAVAILABLE ||
            result.code == ApiErrorCode.PROVIDER_UNAVAILABLE
        ) {
            putIfAbsent("Retry-After", PROVIDERS_RETRY_AFTER_SECONDS.toString())
        }
        result.quotaScope?.let { put("X-Quota-Scope", it) }
    }

    private fun handleAdminMetrics(
        request: HttpRequestContext,
        requestId: String
    ): HttpResponseContext {
        val client = when (val auth = authenticator.authenticate(request.authorizationHeader)) {
            is AuthResult.Success -> auth.client
            else -> {
                metrics.recordUnauthorized()
                return error(ApiErrorCode.UNAUTHORIZED, requestId)
            }
        }

        if (!authorizer.isAllowed(client, Permission.VIEW_ADMIN)) {
            return error(ApiErrorCode.FORBIDDEN, requestId)
        }

        return HttpResponseContext(200, metricsProvider())
    }

    /**
     * P1-1: метрики в Prometheus text format. Тот же уровень защиты, что и
     * JSON-вариант: Bearer + VIEW_ADMIN. Content-Type задаётся явно —
     * Prometheus-парсер требует text/plain; version=0.0.4.
     */
    private fun handleAdminMetricsPrometheus(
        request: HttpRequestContext
    ): HttpResponseContext {
        val client = when (val auth = authenticator.authenticate(request.authorizationHeader)) {
            is AuthResult.Success -> auth.client
            else -> {
                metrics.recordUnauthorized()
                return error(ApiErrorCode.UNAUTHORIZED, newRequestId())
            }
        }

        if (!authorizer.isAllowed(client, Permission.VIEW_ADMIN)) {
            return error(ApiErrorCode.FORBIDDEN, newRequestId())
        }

        return HttpResponseContext(
            200,
            prometheusMetricsProvider(),
            headers = mapOf(
                "Cache-Control" to "no-store",
                "Content-Type" to "text/plain; version=0.0.4; charset=utf-8"
            )
        )
    }

    private fun newRequestId(): String = UUID.randomUUID().toString()

    private fun error(
        code: ApiErrorCode,
        requestId: String,
        statusOverride: Int? = null,
        headers: Map<String, String> = emptyMap()
    ): HttpResponseContext = HttpResponseContext(
        status = statusOverride ?: code.httpStatus,
        body = json.encodeToString(
            com.omnix.server.api.ApiErrorResponse.serializer(),
            code.toResponse(requestId, retryAfterSeconds = headers["Retry-After"]?.toIntOrNull())
        ),
        headers = mapOf("Cache-Control" to "no-store") + headers
    )
}
