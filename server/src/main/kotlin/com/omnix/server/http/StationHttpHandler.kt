package com.omnix.server.http

import com.omnix.server.api.ApiErrorCode
import com.omnix.server.api.ApiErrorResponse
import com.omnix.server.auth.AuthResult
import com.omnix.server.auth.AuthenticatedClient
import com.omnix.server.auth.Authenticator
import com.omnix.server.auth.Authorizer
import com.omnix.server.auth.Permission
import com.omnix.server.config.ValidationConfig
import com.omnix.server.license.LicenseCrypto
import com.omnix.server.observability.StructuredLogger
import com.omnix.server.ratelimit.RateLimitDecision
import com.omnix.server.ratelimit.RateLimiter
import com.omnix.server.ratelimit.SourceKey
import com.omnix.server.station.Station
import com.omnix.server.station.StationConnectResult
import com.omnix.server.station.StationInviteResult
import com.omnix.server.station.StationRepository
import com.omnix.server.station.StationVoice
import com.omnix.server.station.VoiceOutcome
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class StationCodeRequest(@SerialName("name") val name: String = "")

@Serializable
data class StationCodeResponse(
    @SerialName("id") val id: String,
    @SerialName("code") val code: String,
    @SerialName("expires_at") val expiresAt: String
)

@Serializable
data class StationConnectRequest(
    @SerialName("code") val code: String,
    @SerialName("device_id") val deviceId: String
)

@Serializable
data class StationConnectResponse(@SerialName("access_token") val accessToken: String)

@Serializable
data class StationRemoveRequest(@SerialName("id") val id: String)

@Serializable
data class StationSpeakRequest(@SerialName("text") val text: String)

@Serializable
data class StationDto(
    @SerialName("id") val id: String,
    @SerialName("name") val name: String,
    @SerialName("connected_at") val connectedAt: String,
    @SerialName("last_used_at") val lastUsedAt: String? = null
)

@Serializable
data class StationListResponse(
    @SerialName("stations") val stations: List<StationDto>,
    @SerialName("limit") val limit: Int
)

/**
 * Колонка дома, подключённая к аккаунту человека.
 *
 * - POST /v1/station/code    — телефон просит код для новой колонки;
 * - POST /v1/station/connect — колонка меняет код на свой ключ;
 * - POST /v1/station/list    — телефон показывает свои колонки;
 * - POST /v1/station/remove  — телефон отключает колонку;
 * - POST /v1/station/speak   — колонка получает голос OMNIX: PCM16 моно 16 кГц.
 */
class StationHttpHandler(
    private val authenticator: Authenticator,
    private val authorizer: Authorizer,
    private val stations: StationRepository,
    private val crypto: LicenseCrypto,
    private val entitlementChecker: (AuthenticatedClient) -> Boolean,
    /** null — голос на сервере не включён: колонка говорит другим голосом. */
    private val voice: StationVoice?,
    private val connectRateLimiter: RateLimiter,
    private val accountRateLimiter: RateLimiter,
    private val voiceRateLimiter: RateLimiter,
    private val validation: ValidationConfig,
    private val logger: StructuredLogger,
    private val json: Json,
    private val clock: Clock = Clock.systemUTC()
) {
    companion object {
        const val PATH_CODE = "/v1/station/code"
        const val PATH_CONNECT = "/v1/station/connect"
        const val PATH_LIST = "/v1/station/list"
        const val PATH_REMOVE = "/v1/station/remove"
        const val PATH_SPEAK = "/v1/station/speak"
        private const val DEFAULT_NAME = "Колонка"
        private const val VOICE_RETRY_SECONDS = 3
    }

    suspend fun handle(request: HttpRequestContext): HttpResponseContext? {
        val action: suspend (HttpRequestContext, String) -> HttpResponseContext = when (request.path) {
            PATH_CODE -> ::invite
            PATH_CONNECT -> ::connect
            PATH_LIST -> ::list
            PATH_REMOVE -> ::remove
            PATH_SPEAK -> ::speak
            else -> return null
        }
        val requestId = UUID.randomUUID().toString()
        if (request.method != "POST") return error(ApiErrorCode.INVALID_REQUEST, requestId, 405)
        if (request.contentLength > validation.maxBodyBytes ||
            request.body.toByteArray(Charsets.UTF_8).size > validation.maxBodyBytes
        ) {
            return error(ApiErrorCode.PAYLOAD_TOO_LARGE, requestId)
        }
        return try {
            action(request, requestId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (RequestBulkheads.isDatabaseOverload(failure)) throw failure
            logger.error(
                "station request failed",
                "path" to request.path, "requestId" to requestId, "error" to failure.javaClass.simpleName
            )
            error(ApiErrorCode.INTERNAL_ERROR, requestId)
        }
    }

    private suspend fun invite(request: HttpRequestContext, requestId: String): HttpResponseContext =
        withAccount(request, requestId) { client, accountId ->
            val dto = decode(request.body, StationCodeRequest.serializer())
                ?: return@withAccount error(ApiErrorCode.INVALID_REQUEST, requestId)
            if (!entitlementChecker(client)) return@withAccount error(ApiErrorCode.PAYMENT_REQUIRED, requestId)
            when (val result = stations.invite(accountId, cleanName(dto.name), clock.instant())) {
                StationInviteResult.NoAccount -> error(ApiErrorCode.FORBIDDEN, requestId)
                StationInviteResult.LimitReached -> error(ApiErrorCode.STATION_LIMIT, requestId)
                is StationInviteResult.Created -> {
                    logger.info("station invited", "requestId" to requestId)
                    ok(
                        201, StationCodeResponse.serializer(),
                        StationCodeResponse(result.invite.id.toString(), result.invite.code, result.invite.expiresAt.toString())
                    )
                }
            }
        }

    /** Ключа у колонки ещё нет: доказательство — одноразовый код, поэтому предел стоит на адрес. */
    private suspend fun connect(request: HttpRequestContext, requestId: String): HttpResponseContext {
        limited(connectRateLimiter, "station:${SourceKey.of(request.remoteAddress)}", requestId)?.let { return it }
        val dto = decode(request.body, StationConnectRequest.serializer())
        val code = dto?.code?.let(crypto::normalizeLicenseCode)?.takeIf { it.length == LicenseCrypto.BOX_CODE_LENGTH }
        if (dto == null || code == null || !StationRepository.DEVICE_ID.matches(dto.deviceId)) {
            return error(ApiErrorCode.INVALID_REQUEST, requestId)
        }
        val result = stations.connect(code, dto.deviceId, requestId, request.remoteAddress, clock.instant())
        logger.info("station connect", "requestId" to requestId, "outcome" to result.javaClass.simpleName)
        return when (result) {
            is StationConnectResult.Connected ->
                ok(200, StationConnectResponse.serializer(), StationConnectResponse(result.accessToken))
            StationConnectResult.UnknownCode -> error(ApiErrorCode.LICENSE_NOT_REDEEMABLE, requestId)
            StationConnectResult.Expired -> error(ApiErrorCode.LICENSE_EXPIRED, requestId)
            StationConnectResult.UsedByAnother -> error(ApiErrorCode.LICENSE_WRONG_DEVICE, requestId)
            StationConnectResult.NoEntitlement -> error(ApiErrorCode.PAYMENT_REQUIRED, requestId)
            StationConnectResult.LimitReached -> error(ApiErrorCode.STATION_LIMIT, requestId)
        }
    }

    private suspend fun list(request: HttpRequestContext, requestId: String): HttpResponseContext =
        withAccount(request, requestId) { _, accountId -> listed(accountId) }

    private suspend fun remove(request: HttpRequestContext, requestId: String): HttpResponseContext =
        withAccount(request, requestId) { _, accountId ->
            val id = decode(request.body, StationRemoveRequest.serializer())
                ?.let { runCatching { UUID.fromString(it.id) }.getOrNull() }
                ?: return@withAccount error(ApiErrorCode.INVALID_REQUEST, requestId)
            // Повторное отключение — не ошибка: человек видит колонку уже без неё в списке.
            val removed = stations.remove(accountId, id, requestId, request.remoteAddress, clock.instant())
            logger.info("station removed", "requestId" to requestId, "found" to removed.toString())
            listed(accountId)
        }

    private suspend fun speak(request: HttpRequestContext, requestId: String): HttpResponseContext {
        // Устройство обязательно: ключ колонки работает только у неё самой.
        val client = authenticated(request, request.header(OmnixApiHandler.HEADER_DEVICE_ID)?.trim().orEmpty())
            ?: return error(ApiErrorCode.UNAUTHORIZED, requestId)
        if (!authorizer.isAllowed(client, Permission.EXECUTE_AI)) return error(ApiErrorCode.FORBIDDEN, requestId)
        if (!entitlementChecker(client)) return error(ApiErrorCode.PAYMENT_REQUIRED, requestId)
        limited(voiceRateLimiter, client.clientId, requestId)?.let { return it }
        val text = decode(request.body, StationSpeakRequest.serializer())?.text?.trim().orEmpty()
        if (text.isEmpty() || text.length > StationVoice.MAX_TEXT) return error(ApiErrorCode.INVALID_REQUEST, requestId)

        val outcome = voice?.speak(text) ?: VoiceOutcome.Unavailable
        logger.info(
            "station voice", "requestId" to requestId, "chars" to text.length.toString(),
            "outcome" to outcome.javaClass.simpleName
        )
        return when (outcome) {
            is VoiceOutcome.Sound -> HttpResponseContext(
                status = 200,
                body = "",
                headers = mapOf("Content-Type" to "application/octet-stream", "Cache-Control" to "no-store"),
                bytes = outcome.pcm
            )
            VoiceOutcome.Silent -> error(ApiErrorCode.INVALID_REQUEST, requestId)
            VoiceOutcome.Busy -> error(
                ApiErrorCode.SERVER_BUSY, requestId,
                headers = mapOf("Retry-After" to VOICE_RETRY_SECONDS.toString())
            )
            VoiceOutcome.Unavailable -> error(ApiErrorCode.PROVIDER_UNAVAILABLE, requestId)
        }
    }

    private suspend fun withAccount(
        request: HttpRequestContext,
        requestId: String,
        block: suspend (AuthenticatedClient, UUID) -> HttpResponseContext
    ): HttpResponseContext {
        val client = authenticated(request, deviceId = null) ?: return error(ApiErrorCode.UNAUTHORIZED, requestId)
        val accountId = client.accountId ?: return error(ApiErrorCode.FORBIDDEN, requestId)
        limited(accountRateLimiter, "station:$accountId", requestId)?.let { return it }
        return block(client, accountId)
    }

    private fun authenticated(request: HttpRequestContext, deviceId: String?): AuthenticatedClient? {
        val result = if (deviceId == null) authenticator.authenticate(request.authorizationHeader)
        else authenticator.authenticate(request.authorizationHeader, deviceId)
        return (result as? AuthResult.Success)?.client
    }

    private fun limited(limiter: RateLimiter, key: String, requestId: String): HttpResponseContext? {
        val decision = limiter.check(key) as? RateLimitDecision.Limited ?: return null
        return error(
            ApiErrorCode.RATE_LIMITED, requestId,
            headers = mapOf("Retry-After" to decision.retryAfterSeconds.toString())
        )
    }

    private fun listed(accountId: UUID): HttpResponseContext = ok(
        200, StationListResponse.serializer(),
        StationListResponse(stations.list(accountId).map(::dto), StationRepository.MAX_STATIONS)
    )

    private fun dto(station: Station) = StationDto(
        id = station.id.toString(),
        name = station.name,
        connectedAt = station.connectedAt.toString(),
        lastUsedAt = station.lastUsedAt?.toString()
    )

    /** Имя придумывает колонка (её модель): убираем служебные символы и лишнюю длину. */
    private fun cleanName(raw: String): String = raw
        .map { if (it.isISOControl()) ' ' else it }.joinToString("")
        .replace(Regex("\\s+"), " ").trim()
        .take(StationRepository.MAX_NAME).trim()
        .ifEmpty { DEFAULT_NAME }

    private fun <T> decode(body: String, serializer: KSerializer<T>): T? =
        runCatching { json.decodeFromString(serializer, body) }.getOrNull()

    private fun <T> ok(status: Int, serializer: KSerializer<T>, value: T) =
        HttpResponseContext(status, json.encodeToString(serializer, value), mapOf("Cache-Control" to "no-store"))

    private fun error(
        code: ApiErrorCode,
        requestId: String,
        statusOverride: Int? = null,
        headers: Map<String, String> = emptyMap()
    ) = HttpResponseContext(
        statusOverride ?: code.httpStatus,
        json.encodeToString(
            ApiErrorResponse.serializer(),
            code.toResponse(requestId, retryAfterSeconds = headers["Retry-After"]?.toIntOrNull())
        ),
        mapOf("Cache-Control" to "no-store") + headers
    )
}
