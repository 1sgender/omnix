package com.omnix.server.http

import com.omnix.server.api.ApiErrorCode
import com.omnix.server.api.ApiErrorResponse
import com.omnix.server.auth.AuthResult
import com.omnix.server.auth.Authenticator
import com.omnix.server.config.ValidationConfig
import com.omnix.server.observability.StructuredLogger
import com.omnix.server.privacy.DeletionKind
import com.omnix.server.privacy.DeletionRequest
import com.omnix.server.privacy.DeletionRequestRepository
import com.omnix.server.ratelimit.RateLimitDecision
import com.omnix.server.ratelimit.RateLimiter
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.util.UUID

@Serializable
data class DeletionCreateDto(@SerialName("kind") val kind: String)

@Serializable
data class DeletionSyncDto(
    /** Запросы, ответа на которые ждёт телефон. */
    @SerialName("ids") val ids: List<String> = emptyList(),
    /** Телефон уже удалил данные по этим запросам. */
    @SerialName("done") val done: List<String> = emptyList(),
    /** Человек передумал. */
    @SerialName("canceled") val canceled: List<String> = emptyList()
)

@Serializable
data class DeletionRequestDto(
    @SerialName("id") val id: String,
    @SerialName("kind") val kind: String,
    @SerialName("status") val status: String
)

@Serializable
data class DeletionResponseDto(@SerialName("requests") val requests: List<DeletionRequestDto>)

/**
 * Приложение: удаление памяти и истории вручную с разрешения админа.
 *
 * - POST /v1/privacy/deletion      — попросить удалить (вид: MEMORY или CHAT_HISTORY);
 * - POST /v1/privacy/deletion/sync — узнать решение, сообщить об удалении или отмене.
 *
 * Сам сервер на телефоне ничего не удаляет: телефон исполняет только запросы, которые
 * создал сам, поэтому чужое «разрешено» ничего не сотрёт.
 */
class DeletionRequestHttpHandler(
    private val authenticator: Authenticator,
    private val requests: DeletionRequestRepository,
    private val rateLimiter: RateLimiter,
    private val validation: ValidationConfig,
    private val logger: StructuredLogger,
    private val json: Json,
    private val clock: Clock = Clock.systemUTC()
) {
    companion object {
        const val PATH_CREATE = "/v1/privacy/deletion"
        const val PATH_SYNC = "/v1/privacy/deletion/sync"
        private const val MAX_IDS = 50
    }

    fun handle(request: HttpRequestContext): HttpResponseContext? {
        if (request.path != PATH_CREATE && request.path != PATH_SYNC) return null
        val requestId = UUID.randomUUID().toString()
        if (request.method != "POST") return error(ApiErrorCode.INVALID_REQUEST, requestId, 405)
        if (request.contentLength > validation.maxBodyBytes ||
            request.body.toByteArray(StandardCharsets.UTF_8).size > validation.maxBodyBytes
        ) {
            return error(ApiErrorCode.PAYLOAD_TOO_LARGE, requestId)
        }
        return try {
            val client = (authenticator.authenticate(request.authorizationHeader) as? AuthResult.Success)?.client
                ?: return error(ApiErrorCode.UNAUTHORIZED, requestId)
            val accountId = client.accountId ?: return error(ApiErrorCode.FORBIDDEN, requestId)
            val limit = rateLimiter.check("deletion:$accountId")
            if (limit is RateLimitDecision.Limited) {
                return error(
                    ApiErrorCode.RATE_LIMITED, requestId,
                    headers = mapOf("Retry-After" to limit.retryAfterSeconds.toString())
                )
            }
            if (request.path == PATH_CREATE) create(request.body, accountId, requestId) else sync(request.body, accountId, requestId)
        } catch (failure: Exception) {
            logger.error(
                "deletion request failed",
                "path" to request.path, "requestId" to requestId, "error" to failure.javaClass.simpleName
            )
            error(ApiErrorCode.INTERNAL_ERROR, requestId)
        }
    }

    private fun create(body: String, accountId: UUID, requestId: String): HttpResponseContext {
        val kind = decode(body, DeletionCreateDto.serializer())
            ?.let { dto -> DeletionKind.entries.firstOrNull { it.name == dto.kind } }
            ?: return error(ApiErrorCode.INVALID_REQUEST, requestId)
        val created = requests.create(accountId, kind, clock.instant()) ?: return error(ApiErrorCode.RATE_LIMITED, requestId)
        logger.info("deletion requested", "requestId" to requestId, "kind" to kind.name)
        return ok(201, listOf(created))
    }

    private fun sync(body: String, accountId: UUID, requestId: String): HttpResponseContext {
        val dto = decode(body, DeletionSyncDto.serializer()) ?: return error(ApiErrorCode.INVALID_REQUEST, requestId)
        if (listOf(dto.ids, dto.done, dto.canceled).any { it.size > MAX_IDS }) return error(ApiErrorCode.INVALID_REQUEST, requestId)
        val now = clock.instant()
        requests.markDone(accountId, uuids(dto.done), now)
        requests.cancel(accountId, uuids(dto.canceled), now)
        return ok(200, requests.listOwn(accountId, uuids(dto.ids)))
    }

    private fun uuids(ids: List<String>): List<UUID> = ids.mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }

    private fun <T> decode(body: String, serializer: KSerializer<T>): T? =
        runCatching { json.decodeFromString(serializer, body) }.getOrNull()

    private fun ok(status: Int, rows: List<DeletionRequest>) = HttpResponseContext(
        status,
        json.encodeToString(
            DeletionResponseDto.serializer(),
            DeletionResponseDto(rows.map { DeletionRequestDto(it.id.toString(), it.kind.name, it.status.name) })
        ),
        headers = mapOf("Cache-Control" to "no-store")
    )

    private fun error(
        code: ApiErrorCode,
        requestId: String,
        statusOverride: Int? = null,
        headers: Map<String, String> = emptyMap()
    ) = HttpResponseContext(
        statusOverride ?: code.httpStatus,
        json.encodeToString(ApiErrorResponse.serializer(), code.toResponse(requestId)),
        headers
    )
}
