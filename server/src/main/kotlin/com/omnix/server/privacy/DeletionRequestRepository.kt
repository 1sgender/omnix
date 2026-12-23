package com.omnix.server.privacy

import com.omnix.server.persistence.getInstant
import com.omnix.server.persistence.setInstant
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/** Что человек просит удалить на своём телефоне. */
enum class DeletionKind { MEMORY, CHAT_HISTORY }

enum class DeletionStatus {
    PENDING,

    /** Админ разрешил; телефон удалит при следующей проверке и сообщит [DONE]. */
    APPROVED,
    REJECTED,

    /** Человек передумал до удаления. */
    CANCELED,
    DONE
}

/** Запрос на удаление. Содержимого памяти и переписки сервер не получает. */
data class DeletionRequest(
    val id: UUID,
    val accountId: UUID,
    val accountRef: String?,
    val kind: DeletionKind,
    val status: DeletionStatus,
    val createdAt: Instant,
    val resolvedAt: Instant?,
    val resolvedBy: String?,
    val doneAt: Instant?
)

sealed interface DeletionResolveResult {
    data class Resolved(val request: DeletionRequest) : DeletionResolveResult
    data object NotFound : DeletionResolveResult
    data class NotPending(val status: DeletionStatus) : DeletionResolveResult
}

class DeletionRequestRepository(private val dataSource: DataSource) {
    companion object {
        /** Больше открытых запросов одному аккаунту не нужно: видов всего два, телефонов единицы. */
        const val MAX_OPEN = 20

        private const val SELECT =
            "SELECT r.id, r.account_id, a.external_ref, r.kind, r.status, r.created_at, r.resolved_at, r.resolved_by, r.done_at " +
                "FROM deletion_requests r JOIN accounts a ON a.id = r.account_id "
    }

    /** null — у аккаунта уже слишком много открытых запросов. */
    fun create(accountId: UUID, kind: DeletionKind, now: Instant): DeletionRequest? {
        val id = UUID.randomUUID()
        val inserted = dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
                INSERT INTO deletion_requests (id, account_id, kind, status, created_at)
                SELECT ?, ?, ?, 'PENDING', ?
                WHERE (SELECT COUNT(*) FROM deletion_requests WHERE account_id = ? AND status = 'PENDING') < ?
                """.trimIndent()
            ).use {
                it.setObject(1, id)
                it.setObject(2, accountId)
                it.setString(3, kind.name)
                it.setInstant(4, now)
                it.setObject(5, accountId)
                it.setInt(6, MAX_OPEN)
                it.executeUpdate()
            }
        }
        return if (inserted == 1) find(id) else null
    }

    fun find(id: UUID): DeletionRequest? = dataSource.connection.use { connection ->
        connection.prepareStatement(SELECT + "WHERE r.id = ?").use {
            it.setObject(1, id)
            it.executeQuery().use { rows -> if (rows.next()) rows.toRequest() else null }
        }
    }

    /** Только свои запросы: чужие id молча пропускаются. */
    fun listOwn(accountId: UUID, ids: List<UUID>): List<DeletionRequest> {
        if (ids.isEmpty()) return emptyList()
        return dataSource.connection.use { connection ->
            connection.prepareStatement(SELECT + "WHERE r.account_id = ? AND r.id = ANY (?)").use {
                it.setObject(1, accountId)
                it.setArray(2, connection.createArrayOf("uuid", ids.toTypedArray()))
                it.executeQuery().use { rows -> rows.toList() }
            }
        }
    }

    /** Телефон удалил данные по разрешённому запросу. */
    fun markDone(accountId: UUID, ids: List<UUID>, now: Instant): Int =
        closeOwn("UPDATE deletion_requests SET status = 'DONE', done_at = ? WHERE status = 'APPROVED'", accountId, ids, now)

    /** Человек отозвал запрос, пока телефон ещё ничего не удалил. */
    fun cancel(accountId: UUID, ids: List<UUID>, now: Instant): Int =
        closeOwn("UPDATE deletion_requests SET status = 'CANCELED', done_at = ? WHERE status IN ('PENDING', 'APPROVED')", accountId, ids, now)

    private fun closeOwn(update: String, accountId: UUID, ids: List<UUID>, now: Instant): Int {
        if (ids.isEmpty()) return 0
        return dataSource.connection.use { connection ->
            connection.prepareStatement("$update AND account_id = ? AND id = ANY (?)").use {
                it.setInstant(1, now)
                it.setObject(2, accountId)
                it.setArray(3, connection.createArrayOf("uuid", ids.toTypedArray()))
                it.executeUpdate()
            }
        }
    }

    fun list(status: DeletionStatus?, limit: Int, offset: Long): List<DeletionRequest> =
        dataSource.connection.use { connection ->
            val where = if (status == null) "" else "WHERE r.status = ? "
            connection.prepareStatement(SELECT + where + "ORDER BY r.created_at DESC, r.id LIMIT ? OFFSET ?").use {
                var index = 1
                if (status != null) it.setString(index++, status.name)
                it.setInt(index++, limit)
                it.setLong(index, offset)
                it.executeQuery().use { rows -> rows.toList() }
            }
        }

    /** Решение админа. Условие в UPDATE: два админа одновременно не решат по-разному. */
    fun resolve(id: UUID, approve: Boolean, actor: String, now: Instant): DeletionResolveResult {
        val changed = dataSource.connection.use { connection ->
            connection.prepareStatement(
                "UPDATE deletion_requests SET status = ?, resolved_at = ?, resolved_by = ? WHERE id = ? AND status = 'PENDING'"
            ).use {
                it.setString(1, if (approve) DeletionStatus.APPROVED.name else DeletionStatus.REJECTED.name)
                it.setInstant(2, now)
                it.setString(3, actor)
                it.setObject(4, id)
                it.executeUpdate()
            }
        }
        val request = find(id) ?: return DeletionResolveResult.NotFound
        return if (changed == 1) DeletionResolveResult.Resolved(request) else DeletionResolveResult.NotPending(request.status)
    }

    private fun ResultSet.toList(): List<DeletionRequest> = buildList { while (next()) add(toRequest()) }

    private fun ResultSet.toRequest() = DeletionRequest(
        id = getObject("id", UUID::class.java),
        accountId = getObject("account_id", UUID::class.java),
        accountRef = getString("external_ref"),
        kind = DeletionKind.valueOf(getString("kind")),
        status = DeletionStatus.valueOf(getString("status")),
        createdAt = checkNotNull(getInstant("created_at")),
        resolvedAt = getInstant("resolved_at"),
        resolvedBy = getString("resolved_by"),
        doneAt = getInstant("done_at")
    )
}
