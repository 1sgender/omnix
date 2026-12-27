package com.omnix.server.station

import com.omnix.server.license.LicenseCrypto
import com.omnix.server.persistence.getInstant
import com.omnix.server.persistence.setInstant
import java.sql.Connection
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/** Подключённая колонка. [lastUsedAt] — когда она последний раз обращалась к серверу. */
data class Station(val id: UUID, val name: String, val connectedAt: Instant, val lastUsedAt: Instant?)

/** Приглашение: код телефон сам передаёт колонке, человек его не видит. */
data class StationInvite(val id: UUID, val code: String, val expiresAt: Instant)

sealed interface StationInviteResult {
    data class Created(val invite: StationInvite) : StationInviteResult
    data object LimitReached : StationInviteResult
    data object NoAccount : StationInviteResult
}

sealed interface StationConnectResult {
    data class Connected(val accountId: UUID, val accessToken: String) : StationConnectResult
    data object UnknownCode : StationConnectResult
    data object Expired : StationConnectResult
    data object UsedByAnother : StationConnectResult
    data object NoEntitlement : StationConnectResult
    data object LimitReached : StationConnectResult
}

/**
 * Колонки аккаунта (V016). Колонка получает свой ключ на аккаунт хозяина, поэтому отдельная
 * подписка ей не нужна, а запас ответов у неё общий с телефоном.
 */
class StationRepository(
    private val dataSource: DataSource,
    private val crypto: LicenseCrypto,
    private val hasEntitlement: (accountId: UUID, now: Instant) -> Boolean
) {
    companion object {
        const val MAX_STATIONS = 5
        const val MAX_NAME = 60
        val CODE_TTL: Duration = Duration.ofMinutes(60)

        /** Номер, который колонка придумывает себе сама. С номером телефона он не совпадёт. */
        val DEVICE_ID = Regex("^station-[0-9a-f]{32}$")
        private val NO_STATION = UUID(0, 0)
    }

    fun invite(accountId: UUID, name: String, now: Instant): StationInviteResult {
        val code = crypto.generateBoxCode()
        val id = UUID.randomUUID()
        val expiresAt = now.plus(CODE_TTL)
        return transaction { connection ->
            if (!lockAccount(connection, accountId)) return@transaction StationInviteResult.NoAccount
            if (connectedCount(connection, accountId) >= MAX_STATIONS) return@transaction StationInviteResult.LimitReached
            // Открытое приглашение одно: новое отменяет прежнее, иначе старые коды копились бы.
            connection.prepareStatement("DELETE FROM stations WHERE account_id = ? AND status = 'INVITED'").use {
                it.setObject(1, accountId)
                it.executeUpdate()
            }
            connection.prepareStatement(
                """
                INSERT INTO stations(id, account_id, code_hash, name, status, requires_pair, created_at, code_expires_at)
                VALUES (?, ?, ?, ?, 'INVITED',
                        EXISTS(SELECT 1 FROM clip_devices WHERE owner_account_id = ? AND status = 'ACTIVE'), ?, ?)
                """.trimIndent()
            ).use {
                it.setObject(1, id)
                it.setObject(2, accountId)
                it.setBytes(3, crypto.stationCodeHash(code))
                it.setString(4, name)
                it.setObject(5, accountId)
                it.setInstant(6, now)
                it.setInstant(7, expiresAt)
                it.executeUpdate()
            }
            StationInviteResult.Created(StationInvite(id, code, expiresAt))
        }
    }

    /**
     * Меняет код на ключ колонки. Повтор с той же колонки безопасен: ответ мог потеряться
     * по дороге, поэтому прежний ключ отзывается и выдаётся новый.
     */
    fun connect(code: String, deviceId: String, requestId: String, remoteAddress: String?, now: Instant): StationConnectResult {
        val deviceHash = crypto.deviceHash(deviceId)
        val found = transaction { find(it, code) } ?: return StationConnectResult.UnknownCode
        val entitled = hasEntitlement(found.accountId, now)
        return transaction { connection ->
            lockAccount(connection, found.accountId)
            val station = find(connection, code) ?: return@transaction StationConnectResult.UnknownCode
            if (station.status == "REMOVED") return@transaction StationConnectResult.UnknownCode
            if (station.deviceHash != null && !crypto.constantTimeEquals(station.deviceHash, deviceHash)) {
                return@transaction StationConnectResult.UsedByAnother
            }
            if (!station.codeExpiresAt.isAfter(now)) return@transaction StationConnectResult.Expired
            if (!entitled) return@transaction StationConnectResult.NoEntitlement

            if (connectedCount(connection, station.accountId, except = deviceHash) >= MAX_STATIONS) {
                return@transaction StationConnectResult.LimitReached
            }
            // Та же колонка под прежним кодом или у прежнего хозяина: старый ключ больше не нужен.
            forgetDevice(connection, deviceHash, now, keep = station.id)
            connection.prepareStatement(
                "UPDATE stations SET status = 'CONNECTED', device_hash = ?, connected_at = COALESCE(connected_at, ?) WHERE id = ?"
            ).use {
                it.setBytes(1, deviceHash)
                it.setInstant(2, now)
                it.setObject(3, station.id)
                it.executeUpdate()
            }
            val token = crypto.generateAccessToken()
            connection.prepareStatement(
                """
                INSERT INTO api_tokens(id, account_id, token_hash, status, issued_at, expires_at, created_at,
                                       device_hash, requires_pair)
                VALUES (?, ?, ?, 'ACTIVE', ?, NULL, ?, ?, ?)
                """.trimIndent()
            ).use {
                it.setObject(1, UUID.randomUUID())
                it.setObject(2, station.accountId)
                it.setBytes(3, crypto.accessTokenHash(token))
                it.setInstant(4, now)
                it.setInstant(5, now)
                it.setBytes(6, deviceHash)
                it.setBoolean(7, station.requiresPair)
                it.executeUpdate()
            }
            audit(connection, "DEVICE", "STATION_CONNECTED", station.id, requestId, remoteAddress, now)
            StationConnectResult.Connected(station.accountId, token)
        }
    }

    fun list(accountId: UUID): List<Station> = dataSource.connection.use { connection ->
        connection.prepareStatement(
            """
            SELECT s.id, s.name, s.connected_at,
                   (SELECT MAX(t.last_used_at) FROM api_tokens t
                    WHERE t.account_id = s.account_id AND t.device_hash = s.device_hash AND t.status = 'ACTIVE') AS last_used_at
            FROM stations s
            WHERE s.account_id = ? AND s.status = 'CONNECTED'
            ORDER BY s.connected_at, s.id
            """.trimIndent()
        ).use {
            it.setObject(1, accountId)
            it.executeQuery().use { rows ->
                buildList {
                    while (rows.next()) {
                        add(
                            Station(
                                id = rows.getObject("id", UUID::class.java),
                                name = rows.getString("name"),
                                connectedAt = checkNotNull(rows.getInstant("connected_at")),
                                lastUsedAt = rows.getInstant("last_used_at")
                            )
                        )
                    }
                }
            }
        }
    }

    /** Отключает колонку: её ключ перестаёт работать сразу. false — такой колонки у аккаунта нет. */
    fun remove(accountId: UUID, id: UUID, requestId: String, remoteAddress: String?, now: Instant): Boolean =
        transaction { connection ->
            lockAccount(connection, accountId)
            val deviceHash = connection.prepareStatement(
                "SELECT device_hash FROM stations WHERE id = ? AND account_id = ? AND status = 'CONNECTED'"
            ).use {
                it.setObject(1, id)
                it.setObject(2, accountId)
                it.executeQuery().use { rows -> if (rows.next()) rows.getBytes(1) else null }
            } ?: return@transaction false
            forgetDevice(connection, deviceHash, now)
            audit(connection, "ACCOUNT", "STATION_REMOVED", id, requestId, remoteAddress, now)
            true
        }

    private class StationRow(
        val id: UUID,
        val accountId: UUID,
        val status: String,
        val requiresPair: Boolean,
        val codeExpiresAt: Instant,
        val deviceHash: ByteArray?
    )

    private fun find(connection: Connection, code: String): StationRow? = connection.prepareStatement(
        """
        SELECT s.id, s.account_id, s.status, s.requires_pair, s.code_expires_at, s.device_hash
        FROM stations s JOIN accounts a ON a.id = s.account_id
        WHERE s.code_hash = ? AND a.status = 'ACTIVE'
        """.trimIndent()
    ).use {
        it.setBytes(1, crypto.stationCodeHash(code))
        it.executeQuery().use { rows ->
            if (!rows.next()) return@use null
            StationRow(
                id = rows.getObject("id", UUID::class.java),
                accountId = rows.getObject("account_id", UUID::class.java),
                status = rows.getString("status"),
                requiresPair = rows.getBoolean("requires_pair"),
                codeExpiresAt = checkNotNull(rows.getInstant("code_expires_at")),
                deviceHash = rows.getBytes("device_hash")
            )
        }
    }

    /** Отзывает ключи колонки и закрывает её записи, кроме [keep]. */
    private fun forgetDevice(connection: Connection, deviceHash: ByteArray, now: Instant, keep: UUID = NO_STATION) {
        connection.prepareStatement(
            "UPDATE api_tokens SET status = 'REVOKED', revoked_at = ? WHERE device_hash = ? AND status = 'ACTIVE'"
        ).use {
            it.setInstant(1, now)
            it.setBytes(2, deviceHash)
            it.executeUpdate()
        }
        connection.prepareStatement(
            "UPDATE stations SET status = 'REMOVED', removed_at = ? " +
                "WHERE device_hash = ? AND status = 'CONNECTED' AND id <> ?"
        ).use {
            it.setInstant(1, now)
            it.setBytes(2, deviceHash)
            it.setObject(3, keep)
            it.executeUpdate()
        }
    }

    /** Приглашения и подключения одного аккаунта идут по очереди: иначе лимит колонок можно обойти. */
    private fun lockAccount(connection: Connection, accountId: UUID): Boolean = connection.prepareStatement(
        "SELECT 1 FROM accounts WHERE id = ? AND status = 'ACTIVE' FOR UPDATE"
    ).use {
        it.setObject(1, accountId)
        it.executeQuery().use { rows -> rows.next() }
    }

    private fun connectedCount(
        connection: Connection,
        accountId: UUID,
        except: ByteArray = ByteArray(0)
    ): Int = connection.prepareStatement(
        "SELECT COUNT(*) FROM stations WHERE account_id = ? AND status = 'CONNECTED' AND device_hash <> ?"
    ).use {
        it.setObject(1, accountId)
        it.setBytes(2, except)
        it.executeQuery().use { rows -> rows.next(); rows.getInt(1) }
    }

    private fun audit(
        connection: Connection,
        actorType: String,
        action: String,
        stationId: UUID,
        requestId: String,
        remoteAddress: String?,
        now: Instant
    ) {
        connection.prepareStatement(
            """
            INSERT INTO license_audit_log(
                id, occurred_at, actor_type, actor_id, action, entity_type,
                entity_id, request_id, remote_address, metadata
            ) VALUES (?, ?, ?, NULL, ?, 'STATION', ?, ?, ?, '{}'::jsonb)
            """.trimIndent()
        ).use {
            it.setObject(1, UUID.randomUUID())
            it.setInstant(2, now)
            it.setString(3, actorType)
            it.setString(4, action)
            it.setObject(5, stationId)
            it.setString(6, requestId.take(64))
            it.setString(7, remoteAddress?.take(64))
            it.executeUpdate()
        }
    }

    private fun <T> transaction(block: (Connection) -> T): T = dataSource.connection.use { connection ->
        val previous = connection.autoCommit
        connection.autoCommit = false
        try {
            block(connection).also { connection.commit() }
        } catch (failure: Throwable) {
            connection.rollback()
            throw failure
        } finally {
            connection.autoCommit = previous
        }
    }
}
