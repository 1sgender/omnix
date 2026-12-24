package com.omnix.server.admin

import com.omnix.server.http.HttpRequestContext
import com.omnix.server.http.HttpResponseContext
import com.omnix.server.privacy.DeletionRequest
import com.omnix.server.privacy.DeletionRequestRepository
import com.omnix.server.privacy.DeletionResolveResult
import com.omnix.server.privacy.DeletionStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.Clock
import java.util.UUID

/**
 * Админка: запросы пользователей на удаление памяти и истории (страница «Удаление»).
 * Права проверяет [AdminHttpHandler]: просмотр — USERS_READ, решение — DELETIONS_APPROVE.
 */
class DeletionAdminApi(
    private val requests: DeletionRequestRepository,
    private val audit: AdminAuditLog,
    private val clock: Clock = Clock.systemUTC()
) {
    fun list(status: String?, limit: Int, offset: Long): HttpResponseContext {
        val wanted = status?.uppercase()?.takeIf { it.isNotBlank() }
        val filter = wanted?.let { name ->
            DeletionStatus.entries.firstOrNull { it.name == name } ?: return failure(400, "unknown status filter")
        }
        val rows = requests.list(filter, limit, offset)
        return response(200, buildJsonObject { putJsonArray("requests") { rows.forEach { add(rowJson(it)) } } })
    }

    fun resolve(principal: AdminPrincipal, request: HttpRequestContext, id: String, approve: Boolean): HttpResponseContext {
        val requestId = runCatching { UUID.fromString(id) }.getOrNull() ?: return failure(404, "not_found")
        return when (val result = requests.resolve(requestId, approve, principal.actor, clock.instant())) {
            is DeletionResolveResult.Resolved -> {
                audit.append(
                    actor = principal.actor, action = if (approve) "deletion.approve" else "deletion.reject",
                    entityType = "DELETION_REQUEST", entityId = requestId.toString(),
                    oldValue = buildJsonObject { put("status", DeletionStatus.PENDING.name) }.toString(),
                    newValue = buildJsonObject {
                        put("status", result.request.status.name)
                        put("kind", result.request.kind.name)
                        put("accountId", result.request.accountId.toString())
                    }.toString(),
                    remoteAddress = request.remoteAddress, sessionId = principal.sessionId, requestId = null
                )
                response(200, buildJsonObject { put("request", rowJson(result.request)) })
            }
            DeletionResolveResult.NotFound -> failure(404, "not_found")
            is DeletionResolveResult.NotPending -> failure(409, "already_resolved", result.status.name)
        }
    }

    private fun rowJson(row: DeletionRequest) = buildJsonObject {
        put("id", row.id.toString())
        put("accountId", row.accountId.toString())
        put("accountRef", row.accountRef)
        put("kind", row.kind.name)
        put("status", row.status.name)
        put("createdAt", row.createdAt.toString())
        put("resolvedAt", row.resolvedAt?.toString())
        put("resolvedBy", row.resolvedBy)
        put("doneAt", row.doneAt?.toString())
    }

    private fun failure(status: Int, error: String, detail: String? = null) =
        response(status, buildJsonObject { put("error", error); detail?.let { put("status", it) } })

    private fun response(status: Int, body: JsonObject) = HttpResponseContext(
        status, body.toString(),
        mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff")
    )
}
