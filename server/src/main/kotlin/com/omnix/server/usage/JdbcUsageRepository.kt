package com.omnix.server.usage

import com.omnix.server.license.AiPrices
import com.omnix.server.persistence.getInstant
import com.omnix.server.persistence.setInstant
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Types
import java.time.Clock
import java.time.Duration
import java.time.Instant
import javax.sql.DataSource

/**
 * PostgreSQL-backed, multi-instance-safe AI usage ledger.
 *
 * `record_id` (server-generated, V010) makes a redelivered record harmless. `request_id` is
 * client-supplied and may repeat, so it is NOT a uniqueness key: each request counts.
 * Retention cleanup is eventual and atomic with each insert transaction. A store
 * outage propagates to the request handler instead of silently losing accounting.
 */
class JdbcUsageRepository(
    private val dataSource: DataSource,
    // Месячные квоты считают с 1-го числа: 30 дней в конце 31-дневного месяца стирали
    // записи начала месяца, и лимит Pro «обнулялся» раньше срока (аудит 13.12).
    private val retention: Duration = Duration.ofDays(35),
    private val clock: Clock = Clock.systemUTC()
) : UsageRepository {
    init {
        require(!retention.isNegative && !retention.isZero) { "usage retention must be positive" }
    }

    override suspend fun record(usage: AiUsageRecord) {
        transaction { connection ->
            connection.prepareStatement(
                """
                INSERT INTO ai_usage_records(
                    request_id, client_id, provider, model, latency_ms,
                    input_tokens, output_tokens, total_tokens, success, error_code,
                    prompt_chars, response_chars, occurred_at, feature, record_id
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (record_id) DO NOTHING
                """.trimIndent()
            ).use { statement ->
                statement.setString(1, usage.requestId)
                statement.setString(2, usage.clientId)
                statement.setString(3, usage.provider)
                statement.setString(4, usage.model)
                statement.setLong(5, usage.latencyMs)
                statement.setNullableLong(6, usage.inputTokens)
                statement.setNullableLong(7, usage.outputTokens)
                statement.setNullableLong(8, usage.totalTokens)
                statement.setBoolean(9, usage.success)
                statement.setString(10, usage.errorCode)
                statement.setInt(11, usage.promptChars)
                statement.setInt(12, usage.responseChars)
                statement.setInstant(13, usage.timestamp)
                statement.setString(14, usage.feature)
                statement.setObject(15, usage.recordId)
                statement.executeUpdate()
            }
            connection.prepareStatement(
                "DELETE FROM ai_usage_records WHERE occurred_at < ?"
            ).use { statement ->
                statement.setInstant(1, clock.instant().minus(retention))
                statement.executeUpdate()
            }
        }
    }

    override suspend fun recentFor(clientId: String, limit: Int): List<AiUsageRecord> {
        val boundedLimit = limit.coerceIn(0, 10_000)
        if (boundedLimit == 0) return emptyList()
        return dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
                SELECT * FROM ai_usage_records
                WHERE client_id = ?
                ORDER BY occurred_at DESC, id DESC
                LIMIT ?
                """.trimIndent()
            ).use { statement ->
                statement.setString(1, clientId)
                statement.setInt(2, boundedLimit)
                statement.executeQuery().use { result ->
                    buildList { while (result.next()) add(result.toUsageRecord()) }
                }.asReversed()
            }
        }
    }

    override suspend fun all(): List<AiUsageRecord> = dataSource.connection.use { connection ->
        connection.prepareStatement(
            "SELECT * FROM ai_usage_records ORDER BY occurred_at, id"
        ).use { statement ->
            statement.executeQuery().use { result ->
                buildList { while (result.next()) add(result.toUsageRecord()) }
            }
        }
    }

    override suspend fun countSince(clientId: String, since: Instant, feature: String): Long =
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
                SELECT COUNT(*) FROM ai_usage_records
                WHERE client_id = ? AND occurred_at >= ? AND success = TRUE
                  AND (feature = ? OR feature IS NULL)
                """.trimIndent()
            ).use { statement ->
                statement.setString(1, clientId)
                statement.setInstant(2, since)
                statement.setString(3, feature)
                statement.executeQuery().use { result ->
                    result.next()
                    result.getLong(1)
                }
            }
        }

    override suspend fun tokenRecordsSince(clientId: String, since: Instant): List<TimedTokens> =
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
                SELECT occurred_at, provider, model, COALESCE(input_tokens, 0) AS input_tokens,
                       COALESCE(output_tokens, 0) AS output_tokens, feature
                FROM ai_usage_records
                WHERE client_id = ? AND occurred_at >= ? AND success = TRUE AND provider IS NOT NULL
                ORDER BY occurred_at
                """.trimIndent()
            ).use { statement ->
                statement.setString(1, clientId)
                statement.setInstant(2, since)
                statement.executeQuery().use { result ->
                    buildList {
                        while (result.next()) {
                            val at = result.getInstant("occurred_at") ?: continue
                            add(
                                TimedTokens(
                                    at,
                                    result.getString("provider"),
                                    result.getString("model"),
                                    result.getLong("input_tokens"),
                                    result.getLong("output_tokens"),
                                    result.getString("feature")
                                )
                            )
                        }
                    }
                }
            }
        }

    override suspend fun tokenUsageSince(clientId: String, since: Instant): List<ModelTokens> =
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
                SELECT provider, model, COALESCE(SUM(input_tokens), 0), COALESCE(SUM(output_tokens), 0)
                FROM ai_usage_records
                WHERE client_id = ? AND occurred_at >= ? AND success = TRUE AND provider IS NOT NULL
                GROUP BY provider, model
                """.trimIndent()
            ).use { statement ->
                statement.setString(1, clientId)
                statement.setInstant(2, since)
                statement.executeQuery().use { result ->
                    buildList {
                        while (result.next()) {
                            add(ModelTokens(result.getString(1), result.getString(2), result.getLong(3), result.getLong(4)))
                        }
                    }
                }
            }
        }

    override suspend fun providerUsageSince(provider: String, since: Instant): List<ModelTokens> =
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                """
                SELECT model, COALESCE(input_tokens, 0) > ?, COALESCE(SUM(input_tokens), 0), COALESCE(SUM(output_tokens), 0)
                FROM ai_usage_records
                WHERE provider = ? AND occurred_at >= ? AND success = TRUE
                GROUP BY 1, 2
                """.trimIndent()
            ).use { statement ->
                statement.setLong(1, AiPrices.LONG_PROMPT_TOKENS)
                statement.setString(2, provider)
                statement.setInstant(3, since)
                statement.executeQuery().use { result ->
                    buildList {
                        while (result.next()) {
                            add(
                                ModelTokens(
                                    provider = provider,
                                    model = result.getString(1),
                                    inputTokens = result.getLong(3),
                                    outputTokens = result.getLong(4),
                                    longPrompt = result.getBoolean(2)
                                )
                            )
                        }
                    }
                }
            }
        }

    private fun <T> transaction(block: (Connection) -> T): T = dataSource.connection.use { connection ->
        connection.autoCommit = false
        try {
            val value = block(connection)
            connection.commit()
            value
        } catch (failure: Throwable) {
            connection.rollback()
            throw failure
        }
    }

    private fun java.sql.PreparedStatement.setNullableLong(index: Int, value: Long?) {
        if (value == null) setNull(index, Types.BIGINT) else setLong(index, value)
    }

    private fun ResultSet.nullableLong(column: String): Long? {
        val value = getLong(column)
        return if (wasNull()) null else value
    }

    private fun ResultSet.toUsageRecord() = AiUsageRecord(
        requestId = getString("request_id"),
        clientId = getString("client_id"),
        provider = getString("provider"),
        model = getString("model"),
        latencyMs = getLong("latency_ms"),
        inputTokens = nullableLong("input_tokens"),
        outputTokens = nullableLong("output_tokens"),
        totalTokens = nullableLong("total_tokens"),
        success = getBoolean("success"),
        errorCode = getString("error_code"),
        promptChars = getInt("prompt_chars"),
        responseChars = getInt("response_chars"),
        timestamp = requireNotNull(getInstant("occurred_at")),
        feature = getString("feature"),
        recordId = getObject("record_id", java.util.UUID::class.java)
    )
}
