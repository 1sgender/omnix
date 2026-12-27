package com.omnix.server.persistence

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.sql.Connection
import java.time.Instant
import javax.sql.DataSource

/** PostgreSQL connection settings. Secrets are supplied only through environment variables. */
data class DatabaseConfig(
    val jdbcUrl: String,
    val user: String,
    val password: String,
    val maxPoolSize: Int = 8,
    val connectionTimeoutMs: Long = 5_000
) {
    init {
        require(jdbcUrl.startsWith("jdbc:postgresql://")) { "DATABASE_URL must be a PostgreSQL JDBC URL" }
        require(user.isNotBlank()) { "DATABASE_USER must not be blank" }
        require(password.isNotEmpty()) { "DATABASE_PASSWORD must not be empty" }
        require(maxPoolSize in 1..64) { "database maxPoolSize must be in 1..64" }
        require(connectionTimeoutMs in 250..60_000) { "database connection timeout out of range" }
    }
}

object DatabaseFactory {
    fun create(config: DatabaseConfig): HikariDataSource = HikariDataSource(
        HikariConfig().apply {
            jdbcUrl = config.jdbcUrl
            username = config.user
            password = config.password
            maximumPoolSize = config.maxPoolSize
            minimumIdle = 1
            connectionTimeout = config.connectionTimeoutMs
            validationTimeout = minOf(2_000, config.connectionTimeoutMs)
            isAutoCommit = true
            transactionIsolation = "TRANSACTION_READ_COMMITTED"
            poolName = "omnix-postgres"
            addDataSourceProperty("ApplicationName", "omnix-server")
            addDataSourceProperty("tcpKeepAlive", "true")
        }
    )
}

/**
 * Minimal deterministic migration runner.
 *
 * Migrations are immutable classpath resources with SHA-256 checksums. A
 * PostgreSQL advisory lock serializes startup across multiple instances.
 */
class DatabaseMigrator(private val dataSource: DataSource) {
    private data class Migration(val version: Int, val description: String, val resource: String)

    private val migrations = listOf(
        Migration(1, "license core", "/db/migration/V001__license_core.sql"),
        Migration(2, "billing orders and events", "/db/migration/V002__billing_orders_events.sql"),
        Migration(3, "persistent license rate limits", "/db/migration/V003__persistent_license_rate_limits.sql"),
        Migration(4, "billing reconciliation guard", "/db/migration/V004__billing_reconciliation_guard.sql"),
        Migration(5, "shared AI usage", "/db/migration/V005__shared_ai_usage.sql"),
        Migration(6, "control plane", "/db/migration/V006__control_plane.sql"),
        Migration(7, "token device binding", "/db/migration/V007__token_device_binding.sql"),
        Migration(8, "clip device identity", "/db/migration/V008__clip_device_identity.sql"),
        Migration(9, "AI usage feature bucket", "/db/migration/V009__usage_feature.sql"),
        Migration(10, "usage record identity", "/db/migration/V010__usage_record_identity.sql"),
        Migration(11, "admin account notes", "/db/migration/V011__admin_account_notes.sql"),
        Migration(12, "clip MAC registry and model catalog", "/db/migration/V012__clip_mac_registry.sql"),
        Migration(13, "clip pair recovery and trial phones", "/db/migration/V013__clip_pair_recovery.sql"),
        Migration(14, "manual payments", "/db/migration/V014__manual_payments.sql"),
        Migration(15, "deletion requests", "/db/migration/V015__deletion_requests.sql"),
        Migration(16, "stations", "/db/migration/V016__stations.sql")
    )

    fun migrate() {
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("SELECT pg_advisory_lock(733611042)")
            }
            try {
                ensureMigrationTable(connection)
                migrations.forEach { applyMigration(connection, it) }
            } finally {
                connection.createStatement().use { it.execute("SELECT pg_advisory_unlock(733611042)") }
            }
        }
    }

    fun appliedVersions(): List<Int> = dataSource.connection.use { connection ->
        ensureMigrationTable(connection)
        connection.prepareStatement("SELECT version FROM schema_migrations ORDER BY version").use { statement ->
            statement.executeQuery().use { result ->
                buildList { while (result.next()) add(result.getInt(1)) }
            }
        }
    }

    private fun ensureMigrationTable(connection: Connection) {
        connection.createStatement().use {
            it.execute(
                """
                CREATE TABLE IF NOT EXISTS schema_migrations (
                    version INTEGER PRIMARY KEY,
                    description VARCHAR(200) NOT NULL,
                    checksum CHAR(64) NOT NULL,
                    installed_at TIMESTAMPTZ NOT NULL
                )
                """.trimIndent()
            )
        }
    }

    private fun applyMigration(connection: Connection, migration: Migration) {
        val sql = javaClass.getResourceAsStream(migration.resource)?.use {
            String(it.readBytes(), StandardCharsets.UTF_8)
        } ?: error("Missing migration resource ${migration.resource}")

        val existing = connection.prepareStatement(
            "SELECT checksum FROM schema_migrations WHERE version = ?"
        ).use { statement ->
            statement.setInt(1, migration.version)
            statement.executeQuery().use { result -> if (result.next()) result.getString(1) else null }
        }
        if (existing != null) {
            check(MigrationChecksum.matches(existing, sql)) {
                "Migration V${migration.version} checksum mismatch"
            }
            return
        }

        val previousAutoCommit = connection.autoCommit
        connection.autoCommit = false
        try {
            // Строки-комментарии не участвуют в разбиении на стейтменты:
            // ';' внутри комментария иначе разорвал бы SQL на куски
            // (V007/V008). Чексумма считается по исходному файлу выше.
            sql.lineSequence()
                .filterNot { it.trimStart().startsWith("--") }
                .joinToString("\n")
                .split(';')
                .map(String::trim)
                .filter(String::isNotEmpty)
                .forEach { statementSql ->
                    connection.createStatement().use { it.execute(statementSql) }
                }
            connection.prepareStatement(
                "INSERT INTO schema_migrations(version, description, checksum, installed_at) VALUES (?, ?, ?, ?)"
            ).use { statement ->
                statement.setInt(1, migration.version)
                statement.setString(2, migration.description)
                statement.setString(3, MigrationChecksum.of(sql))
                statement.setInstant(4, Instant.now())
                statement.executeUpdate()
            }
            connection.commit()
        } catch (failure: Throwable) {
            connection.rollback()
            throw failure
        } finally {
            connection.autoCommit = previousAutoCommit
        }
    }
}

/**
 * Контрольная сумма миграции не зависит от концов строк. Один и тот же файл, собранный на Windows
 * и на Linux, отличается только ими, и из-за этого сервер отказывался запускаться (26.12: V15 на
 * рабочей базе записана с CRLF). Любая другая правка применённой миграции по-прежнему останавливает запуск.
 */
internal object MigrationChecksum {

    fun of(sql: String): String = sha256(sql.replace("\r\n", "\n"))

    fun matches(stored: String, sql: String): Boolean {
        val unix = sql.replace("\r\n", "\n")
        return listOf(unix, unix.replace("\n", "\r\n")).any {
            MessageDigest.isEqual(stored.toByteArray(), sha256(it).toByteArray())
        }
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}
