package com.omnix.server.http

import com.omnix.server.api.ApiErrorCode
import com.omnix.server.api.ApiErrorResponse
import com.omnix.server.api.ApiPrivacyLevel
import com.omnix.server.api.MusicLinkRequest
import com.omnix.server.api.MusicLinkResponse
import com.omnix.server.api.MusicSearchRequest
import com.omnix.server.api.MusicSearchResponse
import com.omnix.server.api.MusicTrackDto
import com.omnix.server.auth.AuthResult
import com.omnix.server.auth.AuthenticatedClient
import com.omnix.server.auth.Authenticator
import com.omnix.server.auth.Authorizer
import com.omnix.server.auth.ClientTier
import com.omnix.server.auth.Permission
import com.omnix.server.config.ValidationConfig
import com.omnix.server.music.MusicCatalog
import com.omnix.server.music.MusicFailureKind
import com.omnix.server.music.MusicOutcome
import com.omnix.server.music.YandexMusicProtocol
import com.omnix.server.observability.Metrics
import com.omnix.server.observability.StructuredLogger
import com.omnix.server.privacy.PrivacyContent
import com.omnix.server.privacy.PromptPrivacyClassifier
import com.omnix.server.ratelimit.RateLimitDecision
import com.omnix.server.ratelimit.RateLimiter
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Музыка для телефона: POST /v1/music/search — список песен, POST /v1/music/link — временная ссылка
 * на одну. Проверка доступа та же, что у остальных /v1. Название песни приходит в теле, а не в
 * адресе: адреса запросов прокси пишет в свой журнал.
 */
class MusicHttpHandler(
    private val authenticator: Authenticator,
    private val authorizer: Authorizer,
    private val rateLimiter: RateLimiter,
    private val validation: ValidationConfig,
    private val logger: StructuredLogger,
    private val metrics: Metrics,
    private val json: Json,
    private val entitlementChecker: (AuthenticatedClient) -> Boolean,
    /** null — ключа на сервере нет, музыка выключена. */
    private val catalog: MusicCatalog?
) {
    suspend fun search(request: HttpRequestContext): HttpResponseContext {
        val parsed = parse(request, MusicSearchRequest.serializer())
        val requestId = requestIdOf(parsed?.requestId)
        return withCatalog(request, requestId) { catalog ->
            val query = parsed?.query?.trim().orEmpty()
            if (query.isEmpty() || query.length > MAX_QUERY_CHARS) return@withCatalog invalid(requestId)
            val privacy = PromptPrivacyClassifier.classifySafely(PrivacyContent(query), PromptPrivacyClassifier)
            if (privacy.level != ApiPrivacyLevel.NORMAL) {
                logger.warn("music search blocked by privacy", "requestId" to requestId, "level" to privacy.level.name)
                return@withCatalog error(ApiErrorCode.PRIVACY_POLICY_VIOLATION, requestId)
            }
            when (val outcome = catalog.search(query)) {
                is MusicOutcome.Failed -> failed(outcome.kind, requestId)
                is MusicOutcome.Ok -> HttpResponseContext(
                    status = 200,
                    body = json.encodeToString(
                        MusicSearchResponse.serializer(),
                        MusicSearchResponse(
                            tracks = outcome.value.map {
                                MusicTrackDto(it.id, it.title, it.artists, it.durationMs, it.coverUrl, it.thumbUrl)
                            },
                            requestId = requestId
                        )
                    )
                )
            }
        }
    }

    suspend fun link(request: HttpRequestContext): HttpResponseContext {
        val parsed = parse(request, MusicLinkRequest.serializer())
        val requestId = requestIdOf(parsed?.requestId)
        return withCatalog(request, requestId) { catalog ->
            val trackId = parsed?.trackId?.takeIf(YandexMusicProtocol::isTrackId)
                ?: return@withCatalog invalid(requestId)
            when (val outcome = catalog.link(trackId)) {
                is MusicOutcome.Failed -> failed(outcome.kind, requestId)
                is MusicOutcome.Ok -> HttpResponseContext(
                    status = 200,
                    body = json.encodeToString(
                        MusicLinkResponse.serializer(),
                        MusicLinkResponse(outcome.value.url, outcome.value.soundMs, requestId = requestId)
                    )
                )
            }
        }
    }

    /** Кто это, что ему можно, есть ли ключ, не слишком ли часто — и только потом [action]. */
    private suspend fun withCatalog(
        request: HttpRequestContext,
        requestId: String,
        action: suspend (MusicCatalog) -> HttpResponseContext
    ): HttpResponseContext {
        if (isTooLarge(request)) return error(ApiErrorCode.PAYLOAD_TOO_LARGE, requestId)
        val deviceId = request.header(OmnixApiHandler.HEADER_DEVICE_ID)?.trim()?.takeIf { it.isNotEmpty() }
        val auth = authenticator.authenticate(request.authorizationHeader, deviceId)
        if (auth !is AuthResult.Success) {
            metrics.recordUnauthorized()
            logger.warn("unauthorized request", "requestId" to requestId, "path" to request.path)
            return error(ApiErrorCode.UNAUTHORIZED, requestId)
        }
        val client = auth.client
        if (!authorizer.isAllowed(client, Permission.EXECUTE_AI)) return error(ApiErrorCode.FORBIDDEN, requestId)
        if (client.tier !in setOf(ClientTier.ADMIN, ClientTier.INTERNAL) && !entitlementChecker(client)) {
            return error(ApiErrorCode.PAYMENT_REQUIRED, requestId)
        }
        val available = catalog ?: return error(ApiErrorCode.MUSIC_DISABLED, requestId)
        val decision = rateLimiter.check(client.clientId)
        if (decision is RateLimitDecision.Limited) {
            metrics.recordRateLimited()
            return error(ApiErrorCode.RATE_LIMITED, requestId, decision.retryAfterSeconds)
        }
        return action(available)
    }

    /** Большое тело даже не разбираем. */
    private fun <T> parse(request: HttpRequestContext, serializer: kotlinx.serialization.KSerializer<T>): T? =
        if (isTooLarge(request)) null else runCatching { json.decodeFromString(serializer, request.body) }.getOrNull()

    private fun isTooLarge(request: HttpRequestContext): Boolean =
        maxOf(request.contentLength, request.body.length.toLong()) > validation.maxBodyBytes

    private fun requestIdOf(sent: String?): String =
        sent?.takeIf { it.isNotBlank() && it.length <= MAX_REQUEST_ID } ?: UUID.randomUUID().toString()

    private fun invalid(requestId: String): HttpResponseContext {
        logger.warn("malformed music request", "requestId" to requestId)
        return error(ApiErrorCode.INVALID_REQUEST, requestId)
    }

    private fun failed(kind: MusicFailureKind, requestId: String): HttpResponseContext {
        logger.warn("music request failed", "requestId" to requestId, "kind" to kind.name)
        return error(
            when (kind) {
                MusicFailureKind.REGION_BLOCKED -> ApiErrorCode.MUSIC_REGION_BLOCKED
                MusicFailureKind.TRACK_UNAVAILABLE -> ApiErrorCode.MUSIC_TRACK_UNAVAILABLE
                MusicFailureKind.PREVIEW_ONLY -> ApiErrorCode.MUSIC_PREVIEW_ONLY
                MusicFailureKind.KEY_REJECTED, MusicFailureKind.UNAVAILABLE -> ApiErrorCode.MUSIC_UNAVAILABLE
            },
            requestId
        )
    }

    private fun error(code: ApiErrorCode, requestId: String, retryAfterSeconds: Long? = null) = HttpResponseContext(
        status = code.httpStatus,
        body = json.encodeToString(
            ApiErrorResponse.serializer(),
            code.toResponse(requestId, retryAfterSeconds = retryAfterSeconds?.toInt())
        ),
        headers = buildMap {
            put("Cache-Control", "no-store")
            retryAfterSeconds?.let { put("Retry-After", it.toString()) }
        }
    )

    companion object {
        /** Название с исполнителем; длиннее — уже не песня. */
        const val MAX_QUERY_CHARS = 200
        private const val MAX_REQUEST_ID = 64
    }
}
