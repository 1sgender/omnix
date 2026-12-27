package com.omnix.server.http

import com.omnix.server.admin.AdminModelAccess
import com.omnix.server.api.AiLeftDto
import com.omnix.server.api.ApiErrorCode
import com.omnix.server.api.BillingCheckoutRequest
import com.omnix.server.api.BillingCheckoutResponse
import com.omnix.server.api.BillingWebhookResponse
import com.omnix.server.api.ClipBindingDto
import com.omnix.server.api.LicenseIssueRequest
import com.omnix.server.api.LicenseIssueResponse
import com.omnix.server.api.LicenseRedeemRequest
import com.omnix.server.api.LicenseRedeemResponse
import com.omnix.server.api.LicenseRevokeRequest
import com.omnix.server.api.LicenseValidateRequest
import com.omnix.server.api.LicenseValidateResponse
import com.omnix.server.api.PlanUsageDto
import com.omnix.server.api.UsedMonthDto
import com.omnix.server.api.UsedTodayDto
import com.omnix.server.api.toDto
import com.omnix.server.auth.AuthResult
import com.omnix.server.auth.ClientTier
import com.omnix.server.auth.AuthenticatedClient
import com.omnix.server.auth.Authenticator
import com.omnix.server.auth.Authorizer
import com.omnix.server.auth.Permission
import com.omnix.server.billing.BillingEventApplyResult
import com.omnix.server.billing.BillingOrder
import com.omnix.server.billing.BillingProviderId
import com.omnix.server.billing.BillingService
import com.omnix.server.billing.CreateCheckoutOutcome
import com.omnix.server.billing.HeleketWebhookVerifier
import com.omnix.server.billing.PaddleWebhookVerifier
import com.omnix.server.billing.WebhookVerificationResult
import com.omnix.server.clip.JdbcClipDeviceRepository
import com.omnix.server.clip.toPairDto
import com.omnix.server.config.ValidationConfig
import com.omnix.server.license.BudgetWindow
import com.omnix.server.license.ClaudeAllowance
import com.omnix.server.license.IssueLicenseCommand
import com.omnix.server.license.LicenseCrypto
import com.omnix.server.license.LicenseService
import com.omnix.server.license.LicenseValidationOutcome
import com.omnix.server.license.PlanCatalog
import com.omnix.server.license.PlanFeature
import com.omnix.server.license.RedeemOutcome
import com.omnix.server.license.ValidationFailure
import com.omnix.server.observability.StructuredLogger
import com.omnix.server.ratelimit.RateLimitDecision
import com.omnix.server.ratelimit.RateLimiter
import com.omnix.server.ratelimit.SourceKey
import com.omnix.server.usage.UsageRepository
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

class LicenseBillingHttpHandler(
    private val authenticator: Authenticator,
    private val authorizer: Authorizer,
    private val licenseService: LicenseService,
    private val billingService: BillingService,
    private val paddleWebhookVerifier: PaddleWebhookVerifier,
    private val heleketWebhookVerifier: HeleketWebhookVerifier,
    private val redeemRateLimiter: RateLimiter,
    private val authenticatedRateLimiter: RateLimiter,
    private val webhookRateLimiter: RateLimiter,
    private val validation: ValidationConfig,
    private val logger: StructuredLogger,
    private val json: Json,
    /**
     * Репозиторий Clip для soft-привязки в validate-ответе.
     * null = не подключён (юнит-тесты) → поле clip=null (unknown).
     */
    private val clipDevices: JdbcClipDeviceRepository? = null,
    /** Тест моделей админом: validate сообщает админу, какие модели доступны. */
    private val adminAccess: AdminModelAccess? = null,
    /** V012: реестр пар OMNIX Clip (обязательность пары, лимит пар на аккаунт). */
    private val clipPairConfig: com.omnix.server.clip.ClipPairConfig = com.omnix.server.clip.ClipPairConfig(),
    /**
     * Учёт ответов ИИ для поля usage в validate-ответе (экран «Сегодня осталось»).
     * null = не подключён (юнит-тесты) → usage=null.
     */
    private val usageRepository: UsageRepository? = null,
    private val clock: Clock = Clock.systemUTC(),
    /** Цены моделей для «потрачено ИИ» по окнам — те же, что у AiBudgetGate. */
    private val aiPrices: com.omnix.server.license.AiPrices = com.omnix.server.license.AiPrices(),
    /** Отвечает ли сейчас сильная модель; null = общего предохранителя нет (юнит-тесты). */
    private val proBudgetGuard: com.omnix.server.license.ProBudgetGuard? = null
) {
    private val aiBudget = usageRepository?.let { com.omnix.server.license.AiBudgetGate(it, aiPrices, clock) }

    /**
     * Admin-сессии Control Plane для issue/revoke (см. authenticate).
     * Wire-up в Main ПОСЛЕ сборки admin-инфраструктуры: конструктор
     * LicenseBillingHttpHandler собирается раньше неё.
     */
    var adminAuthService: com.omnix.server.admin.AdminAuthService? = null

    companion object {
        const val PATH_ISSUE = "/v1/admin/licenses/issue"
        const val PATH_REVOKE = "/v1/admin/licenses/revoke"
        const val PATH_REDEEM = "/v1/license/redeem"
        const val PATH_VALIDATE = "/v1/license/validate"
        const val PATH_CHECKOUT = "/v1/billing/checkout"
        const val PATH_PADDLE_WEBHOOK = "/v1/billing/webhooks/paddle"
        const val PATH_HELEKET_WEBHOOK = "/v1/billing/webhooks/heleket"

        private const val DB_BUSY_RETRY_AFTER_SECONDS = 5

        private val PATHS = setOf(
            PATH_ISSUE, PATH_REVOKE, PATH_REDEEM, PATH_VALIDATE, PATH_CHECKOUT,
            PATH_PADDLE_WEBHOOK, PATH_HELEKET_WEBHOOK
        )
    }

    suspend fun handle(request: HttpRequestContext): HttpResponseContext? {
        if (request.path !in PATHS) return null
        val fallbackRequestId = UUID.randomUUID().toString()
        if (request.method != "POST") return error(ApiErrorCode.INVALID_REQUEST, fallbackRequestId, 405)
        if (request.contentLength > validation.maxBodyBytes ||
            request.body.toByteArray(StandardCharsets.UTF_8).size > validation.maxBodyBytes
        ) {
            return error(ApiErrorCode.PAYLOAD_TOO_LARGE, fallbackRequestId)
        }

        return try {
            when (request.path) {
                PATH_ISSUE -> issue(request, fallbackRequestId)
                PATH_REVOKE -> revoke(request, fallbackRequestId)
                PATH_REDEEM -> redeem(request, fallbackRequestId)
                PATH_VALIDATE -> validate(request, fallbackRequestId)
                PATH_CHECKOUT -> checkout(request, fallbackRequestId)
                PATH_PADDLE_WEBHOOK -> paddleWebhook(request)
                PATH_HELEKET_WEBHOOK -> heleketWebhook(request)
                else -> null
            }
        } catch (failure: Exception) {
            if (RequestBulkheads.isDatabaseOverload(failure)) {
                logger.warn("license/billing: database pool exhausted", "path" to request.path)
                return RequestBulkheads.busyResponse(DB_BUSY_RETRY_AFTER_SECONDS)
            }
            logger.error(
                "license/billing request failed",
                "path" to request.path,
                "requestId" to fallbackRequestId,
                "error" to failure.javaClass.simpleName
            )
            error(ApiErrorCode.INTERNAL_ERROR, fallbackRequestId)
        }
    }

    private fun issue(request: HttpRequestContext, fallbackRequestId: String): HttpResponseContext {
        val client = authenticate(request, fallbackRequestId) ?: return unauthorized(fallbackRequestId)
        if (!authorizer.isAllowed(client, Permission.MANAGE_LICENSES)) {
            return error(ApiErrorCode.FORBIDDEN, fallbackRequestId)
        }
        rateLimit(authenticatedRateLimiter, "admin:${client.clientId}", fallbackRequestId)?.let { return it }
        val parsed = decode(request.body, LicenseIssueRequest.serializer())
            ?: return error(ApiErrorCode.INVALID_REQUEST, fallbackRequestId)
        val requestId = validRequestId(parsed.requestId) ?: fallbackRequestId
        if (parsed.metadata.toString().toByteArray(StandardCharsets.UTF_8).size > 2_048) {
            return error(ApiErrorCode.INVALID_REQUEST, requestId)
        }
        val startsAt = parsed.startsAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val expiresAt = parsed.expiresAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
        if ((parsed.startsAt != null && startsAt == null) || (parsed.expiresAt != null && expiresAt == null)) {
            return error(ApiErrorCode.INVALID_REQUEST, requestId)
        }
        val issued = runCatching {
            licenseService.issue(
                IssueLicenseCommand(
                    planId = parsed.planId,
                    accountExternalRef = parsed.accountRef,
                    startsAt = startsAt,
                    expiresAt = expiresAt,
                    oneTime = parsed.oneTime,
                    metadataJson = parsed.metadata.toString(),
                    actorId = client.clientId,
                    requestId = requestId,
                    remoteAddress = request.remoteAddress
                )
            )
        }.getOrElse { return error(ApiErrorCode.INVALID_REQUEST, requestId) }
        return HttpResponseContext(
            201,
            json.encodeToString(
                LicenseIssueResponse.serializer(),
                LicenseIssueResponse(
                    licenseId = issued.licenseId.toString(),
                    code = issued.code,
                    status = issued.status.name,
                    planId = issued.planId,
                    issuedAt = issued.issuedAt.toString(),
                    expiresAt = issued.expiresAt?.toString(),
                    requestId = requestId
                )
            ),
            headers = mapOf("Cache-Control" to "no-store")
        )
    }

    private fun revoke(request: HttpRequestContext, fallbackRequestId: String): HttpResponseContext {
        val client = authenticate(request, fallbackRequestId) ?: return unauthorized(fallbackRequestId)
        if (!authorizer.isAllowed(client, Permission.MANAGE_LICENSES)) {
            return error(ApiErrorCode.FORBIDDEN, fallbackRequestId)
        }
        rateLimit(authenticatedRateLimiter, "admin:${client.clientId}", fallbackRequestId)?.let { return it }
        val parsed = decode(request.body, LicenseRevokeRequest.serializer())
            ?: return error(ApiErrorCode.INVALID_REQUEST, fallbackRequestId)
        val requestId = validRequestId(parsed.requestId) ?: fallbackRequestId
        val licenseId = runCatching { UUID.fromString(parsed.licenseId) }.getOrNull()
            ?: return error(ApiErrorCode.INVALID_REQUEST, requestId)
        if (parsed.reason.length !in 3..256) return error(ApiErrorCode.INVALID_REQUEST, requestId)
        return if (licenseService.revoke(
                licenseId, parsed.reason, client.clientId, requestId, request.remoteAddress
            )
        ) {
            HttpResponseContext(200, """{"success":true,"request_id":"$requestId"}""")
        } else {
            error(ApiErrorCode.LICENSE_NOT_REDEEMABLE, requestId)
        }
    }

    private fun redeem(request: HttpRequestContext, fallbackRequestId: String): HttpResponseContext {
        val rateKey = "redeem:${SourceKey.of(request.remoteAddress)}"
        rateLimit(redeemRateLimiter, rateKey, fallbackRequestId)?.let { return it }
        val parsed = decode(request.body, LicenseRedeemRequest.serializer())
            ?: return error(ApiErrorCode.INVALID_REQUEST, fallbackRequestId)
        val requestId = validRequestId(parsed.requestId) ?: fallbackRequestId
        // Короче LEGACY_BOX_CODE_LENGTH кодов не бывает; верхняя граница отсекает мусор.
        if (parsed.code.length !in LicenseCrypto.LEGACY_BOX_CODE_LENGTH..64 || parsed.deviceId.length !in 8..128) {
            return error(ApiErrorCode.INVALID_REQUEST, requestId)
        }
        // Наблюдаемость redeem: раньше попытки активации не оставляли никакого
        // следа в логах. Пишем только requestId + исход, без кода и устройства.
        return when (val outcome = licenseService.redeem(
            parsed.code, parsed.deviceId, requestId, request.remoteAddress
        )) {
            is RedeemOutcome.Success -> {
                logger.info("license redeemed", "requestId" to requestId)
                HttpResponseContext(
                    200,
                    json.encodeToString(
                        LicenseRedeemResponse.serializer(),
                        LicenseRedeemResponse(
                            accessToken = outcome.accessToken,
                            planId = outcome.planId,
                            productId = outcome.productId,
                            startsAt = outcome.startsAt.toString(),
                            expiresAt = outcome.expiresAt.toString(),
                            billingStatus = outcome.billingStatus.name,
                            requestId = requestId
                        )
                    ),
                    headers = mapOf("Cache-Control" to "no-store")
                )
            }
            RedeemOutcome.InvalidOrUnknown,
            RedeemOutcome.AlreadyRedeemed,
            RedeemOutcome.Expired,
            RedeemOutcome.RevokedOrDisabled,
            RedeemOutcome.InvalidPlan,
            RedeemOutcome.InvalidState -> {
                logger.info(
                    "license redeem rejected",
                    "requestId" to requestId,
                    "outcome" to outcome.javaClass.simpleName
                )
                error(ApiErrorCode.LICENSE_NOT_REDEEMABLE, requestId)
            }
        }
    }

    private suspend fun validate(request: HttpRequestContext, fallbackRequestId: String): HttpResponseContext {
        val client = authenticate(request, fallbackRequestId) ?: return unauthorized(fallbackRequestId)
        val accountId = client.accountId ?: return error(ApiErrorCode.FORBIDDEN, fallbackRequestId)
        rateLimit(authenticatedRateLimiter, "validate:$accountId", fallbackRequestId)?.let { return it }
        val parsed = decode(request.body, LicenseValidateRequest.serializer())
            ?: return error(ApiErrorCode.INVALID_REQUEST, fallbackRequestId)
        val requestId = validRequestId(parsed.requestId) ?: fallbackRequestId
        if (parsed.deviceId.length !in 8..128) return error(ApiErrorCode.INVALID_REQUEST, requestId)
        return when (val result = licenseService.validate(accountId, parsed.deviceId)) {
            is LicenseValidationOutcome.Valid -> {
                // V007 self-heal: device_id уже сверен с лицензией — привязываем
                // legacy-токен (до миграции) к устройству, чтобы enforcement-путь
                // (AI) начал его принимать. Одноразовая привязка (IS NULL).
                bearerLicenseToken(request)?.let { licenseService.bindTokenDevice(it, parsed.deviceId) }
                // Часть 2: entitlements тарифа + soft-привязка Clip для клиента.
                // Неизвестный planId → лимиты FREE (тот же fail-closed, что у гейта).
                val entitlements = PlanCatalog.forPlanId(result.planId).toDto()
                val clip = clipDevices?.let { repo ->
                    val count = repo.countActiveForAccount(accountId)
                    ClipBindingDto(
                        hasBoundClip = count > 0,
                        boundClipCount = count,
                        pairRequired = clipPairConfig.pairRequired,
                        pairs = repo.pairsForAccount(accountId).map { it.toPairDto() },
                        maxPairs = clipPairConfig.maxPairsPerAccount
                    )
                }
                val usage = usageFor(client.clientId, result.planId)
                HttpResponseContext(
                    200,
                    json.encodeToString(
                        LicenseValidateResponse.serializer(),
                        LicenseValidateResponse(
                            planId = result.planId,
                            productId = result.productId,
                            startsAt = result.startsAt.toString(),
                            expiresAt = result.expiresAt.toString(),
                            billingStatus = result.billingStatus.name,
                            requestId = requestId,
                            entitlements = entitlements,
                            clip = clip,
                            admin = adminAccess?.isAdmin(accountId) == true,
                            adminModels = adminAccess?.takeIf { it.isAdmin(accountId) }?.models(),
                            usage = usage
                        )
                    ),
                    headers = mapOf("Cache-Control" to "no-store")
                )
            }
            is LicenseValidationOutcome.Invalid -> error(mapValidationFailure(result.reason), requestId)
        }
    }

    /**
     * Остаток порции ИИ и использованные ответы (сутки и месяц UTC, для прежних версий приложения).
     * Сбой хранилища не ломает validate: лицензия важнее счётчика, клиент
     * просто не покажет остаток.
     */
    private suspend fun usageFor(clientId: String, planId: String?): PlanUsageDto? {
        val repo = usageRepository ?: return null
        val today = LocalDate.now(clock)
        val dayStart = today.atStartOfDay(ZoneOffset.UTC).toInstant()
        val monthStart = today.withDayOfMonth(1).atStartOfDay(ZoneOffset.UTC).toInstant()
        return try {
            PlanUsageDto(
                usedToday = UsedTodayDto(
                    voiceAi = repo.countSince(clientId, dayStart, PlanFeature.VOICE_AI.key),
                    baseAi = repo.countSince(clientId, dayStart, PlanFeature.BASE_AI.key),
                    proAi = repo.countSince(clientId, dayStart, PlanFeature.PRO_AI.key)
                ),
                usedMonth = UsedMonthDto(
                    proAi = repo.countSince(clientId, monthStart, PlanFeature.PRO_AI.key)
                )
            ).let { counts ->
                val allowance = aiBudget?.allowance(clientId, planId) ?: return@let counts
                val strongAvailable = (proBudgetGuard?.allowance() ?: ClaudeAllowance.FULL) == ClaudeAllowance.FULL
                counts.copy(
                    aiSpentMonthUsd = allowance.spentUsd(BudgetWindow.MONTH),
                    aiSpent5hUsd = allowance.spentUsd(BudgetWindow.FIVE_HOURS),
                    aiSpentWeekUsd = allowance.spentUsd(BudgetWindow.WEEK),
                    aiLeft = AiLeftDto(aiBudget.left(allowance, planId, strongAvailable))
                )
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.warn("validate usage unavailable", "error" to failure.javaClass.simpleName)
            null
        }
    }

    /** Сырой omx_-токен из заголовка (для одноразовой привязки устройства). */
    private fun bearerLicenseToken(request: HttpRequestContext): String? =
        request.authorizationHeader
            ?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }
            ?.substring("Bearer ".length)?.trim()
            ?.takeIf { it.startsWith("omx_") }

    private suspend fun checkout(request: HttpRequestContext, fallbackRequestId: String): HttpResponseContext {
        val client = authenticate(request, fallbackRequestId) ?: return unauthorized(fallbackRequestId)
        if (!authorizer.isAllowed(client, Permission.CREATE_BILLING_CHECKOUT)) {
            return error(ApiErrorCode.FORBIDDEN, fallbackRequestId)
        }
        val accountId = client.accountId ?: return error(ApiErrorCode.FORBIDDEN, fallbackRequestId)
        rateLimit(authenticatedRateLimiter, "checkout:$accountId", fallbackRequestId)?.let { return it }
        val parsed = decode(request.body, BillingCheckoutRequest.serializer())
            ?: return error(ApiErrorCode.INVALID_REQUEST, fallbackRequestId)
        val requestId = validRequestId(parsed.requestId) ?: fallbackRequestId
        val provider = runCatching { BillingProviderId.valueOf(parsed.provider.uppercase()) }.getOrNull()
            ?: return error(ApiErrorCode.INVALID_REQUEST, requestId)
        if (provider == BillingProviderId.LOCAL_TMT || provider == BillingProviderId.MANUAL) {
            return error(ApiErrorCode.BILLING_PROVIDER_UNAVAILABLE, requestId)
        }
        return when (val result = billingService.createCheckout(
            accountId, parsed.planId, provider, parsed.idempotencyKey
        )) {
            is CreateCheckoutOutcome.Success -> HttpResponseContext(
                if (result.order.status == com.omnix.server.billing.BillingOrderStatus.PAID) 200 else 201,
                json.encodeToString(
                    BillingCheckoutResponse.serializer(),
                    BillingCheckoutResponse(
                        orderId = result.order.id.toString(),
                        status = result.order.status.name,
                        provider = result.order.provider.name,
                        checkoutUrl = result.order.checkoutUrl,
                        requestId = requestId
                    )
                ),
                headers = mapOf("Cache-Control" to "no-store")
            )
            is CreateCheckoutOutcome.InProgress ->
                acceptedCheckout(result.order, "PROCESSING", requestId)
            is CreateCheckoutOutcome.ReconciliationRequired ->
                acceptedCheckout(result.order, "RECONCILIATION_REQUIRED", requestId)
            CreateCheckoutOutcome.ProviderUnavailable ->
                error(ApiErrorCode.BILLING_PROVIDER_UNAVAILABLE, requestId)
            CreateCheckoutOutcome.NoActiveLicense -> error(ApiErrorCode.LICENSE_NOT_REDEEMABLE, requestId)
            CreateCheckoutOutcome.UnknownPlan,
            CreateCheckoutOutcome.InvalidRequest -> error(ApiErrorCode.INVALID_REQUEST, requestId)
            CreateCheckoutOutcome.ProviderFailure -> error(ApiErrorCode.PROVIDER_ERROR, requestId)
        }
    }

    private fun acceptedCheckout(
        order: BillingOrder,
        status: String,
        requestId: String
    ) = HttpResponseContext(
        202,
        json.encodeToString(
            BillingCheckoutResponse.serializer(),
            BillingCheckoutResponse(
                orderId = order.id.toString(),
                status = status,
                provider = order.provider.name,
                checkoutUrl = null,
                requestId = requestId
            )
        ),
        headers = mapOf("Cache-Control" to "no-store")
    )

    private fun paddleWebhook(request: HttpRequestContext): HttpResponseContext {
        rateLimit(webhookRateLimiter, "paddle:${request.remoteAddress ?: "unknown"}", "-")?.let { return it }
        return applyWebhook(
            paddleWebhookVerifier.verify(request.body, request.header("Paddle-Signature"))
        )
    }

    private fun heleketWebhook(request: HttpRequestContext): HttpResponseContext {
        rateLimit(webhookRateLimiter, "heleket:${request.remoteAddress ?: "unknown"}", "-")?.let { return it }
        return applyWebhook(heleketWebhookVerifier.verify(request.body, request.remoteAddress))
    }

    private fun applyWebhook(result: WebhookVerificationResult): HttpResponseContext = when (result) {
        is WebhookVerificationResult.Invalid -> {
            val code = if (result.code == "PAYLOAD_TOO_LARGE") ApiErrorCode.PAYLOAD_TOO_LARGE
            else ApiErrorCode.BILLING_EVENT_INVALID
            error(code, "-")
        }
        is WebhookVerificationResult.Valid -> when (val applied = billingService.applyVerifiedEvent(result.event)) {
            BillingEventApplyResult.PROCESSED,
            BillingEventApplyResult.DUPLICATE,
            BillingEventApplyResult.UNKNOWN_ORDER -> HttpResponseContext(
                200,
                json.encodeToString(
                    BillingWebhookResponse.serializer(),
                    BillingWebhookResponse(result = applied.name)
                )
            )
            BillingEventApplyResult.INVALID_STATE -> {
                // A verified event that could not be applied may be a charged but
                // unfulfilled order; it is stored as FAILED and the order is flagged
                // for reconciliation, so make it loud in the logs as well.
                logger.error(
                    "verified billing event could not be applied",
                    "provider" to result.event.provider.name,
                    "eventType" to result.event.eventType,
                    "kind" to result.event.kind.name
                )
                error(ApiErrorCode.LICENSE_INVALID_STATE, "-")
            }
        }
    }

    private fun authenticate(request: HttpRequestContext, requestId: String): AuthenticatedClient? {
        // 1) Static client-токен (обратная совместимость, как раньше).
        when (val result = authenticator.authenticate(request.authorizationHeader)) {
            is AuthResult.Success -> return result.client
            AuthResult.InvalidCredentials, AuthResult.MissingCredentials -> Unit
        }
        // 2) Админ-сессия Control Plane: issue/revoke из панели (раньше —
        // только static-токен, из UI выдать лицензию было невозможно).
        // RBAC: роль должна иметь LICENSES_WRITE, иначе — как unauthorized.
        val header = request.authorizationHeader
        if (header != null && adminAuthService != null) {
            val admin = adminAuthService!!.authenticate(header, null)
            if (admin is com.omnix.server.admin.AdminAuthResult.Success &&
                com.omnix.server.admin.AdminRbac.can(
                    admin.principal.role,
                    com.omnix.server.admin.AdminPermission.LICENSES_WRITE
                )
            ) {
                return AuthenticatedClient(
                    clientId = admin.principal.actor,
                    tier = ClientTier.ADMIN
                )
            }
        }
        logger.warn("license/billing unauthorized", "path" to request.path, "requestId" to requestId)
        return null
    }

    private fun unauthorized(requestId: String) = error(ApiErrorCode.UNAUTHORIZED, requestId)

    private fun rateLimit(
        limiter: RateLimiter,
        key: String,
        requestId: String
    ): HttpResponseContext? = when (val result = limiter.check(key)) {
        RateLimitDecision.Allowed -> null
        is RateLimitDecision.Limited -> error(
            ApiErrorCode.RATE_LIMITED,
            requestId,
            headers = mapOf("Retry-After" to result.retryAfterSeconds.toString())
        )
    }

    private fun mapValidationFailure(failure: ValidationFailure): ApiErrorCode = when (failure) {
        ValidationFailure.NO_LICENSE -> ApiErrorCode.LICENSE_NOT_REDEEMABLE
        ValidationFailure.EXPIRED -> ApiErrorCode.LICENSE_EXPIRED
        ValidationFailure.REVOKED_OR_DISABLED,
        ValidationFailure.ACCOUNT_DISABLED -> ApiErrorCode.LICENSE_REVOKED
        ValidationFailure.WRONG_DEVICE -> ApiErrorCode.LICENSE_WRONG_DEVICE
        ValidationFailure.BILLING_INACTIVE -> ApiErrorCode.PAYMENT_REQUIRED
        ValidationFailure.INVALID_PLAN,
        ValidationFailure.INVALID_STATE -> ApiErrorCode.LICENSE_INVALID_STATE
    }

    private fun <T> decode(body: String, serializer: KSerializer<T>): T? =
        runCatching { json.decodeFromString(serializer, body) }.getOrNull()

    private fun validRequestId(value: String?): String? =
        value?.takeIf { it.isNotBlank() && it.length <= 64 && it.none(Char::isISOControl) }

    private fun error(
        code: ApiErrorCode,
        requestId: String,
        statusOverride: Int? = null,
        headers: Map<String, String> = emptyMap()
    ) = HttpResponseContext(
        statusOverride ?: code.httpStatus,
        json.encodeToString(
            com.omnix.server.api.ApiErrorResponse.serializer(),
            code.toResponse(requestId)
        ),
        headers
    )
}
