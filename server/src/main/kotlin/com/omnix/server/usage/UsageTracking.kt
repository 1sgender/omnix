package com.omnix.server.usage

import com.omnix.server.license.AiPrices
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * Запись об использовании AI (пункт 18 ТЗ).
 *
 * ВАЖНО про приватность (пункт 31 ТЗ): полный текст промпта и ответа
 * НЕ сохраняется. Хранится только метаданные, включая длину текста —
 * этого достаточно и для биллинга, и для диагностики.
 */
data class AiUsageRecord(
    val requestId: String,
    val clientId: String,
    val provider: String?,
    val model: String?,
    val latencyMs: Long,
    val inputTokens: Long?,
    val outputTokens: Long?,
    val totalTokens: Long?,
    val success: Boolean,
    val errorCode: String?,
    val promptChars: Int,
    val responseChars: Int,
    val timestamp: Instant,
    /**
     * Корзина квоты: voice_ai / base_ai (см. PlanFeature.key).
     * null = записи до V009, гейт засчитывает их консервативно.
     */
    val feature: String? = null,
    /**
     * Server-generated identity of THIS record. [requestId] is chosen by the
     * client and may repeat, so it cannot deduplicate the ledger: only a
     * redelivery of the same record (same [recordId]) is idempotent.
     */
    val recordId: java.util.UUID = java.util.UUID.randomUUID()
)

/**
 * Хранилище usage-записей.
 *
 * Запись создаётся для КАЖДОГО запроса — и успешного, и неуспешного
 * (пункт 32 ТЗ), чтобы сбои провайдеров были видны в статистике.
 */
interface UsageRepository {
    suspend fun record(usage: AiUsageRecord)
    suspend fun recentFor(clientId: String, limit: Int = 100): List<AiUsageRecord>
    suspend fun all(): List<AiUsageRecord>

    /**
     * Успешные запросы клиента в корзине [feature] с момента [since].
     * Наследие с feature=NULL засчитывается (консервативно, см. PlanQuotaGate).
     */
    suspend fun countSince(clientId: String, since: Instant, feature: String): Long

    /**
     * Токены успешных ответов провайдера [provider] с момента [since] по всем клиентам, по моделям
     * (общий расход на Claude). Реализации без хранилища возвращают пустой список.
     */
    suspend fun providerUsageSince(provider: String, since: Instant): List<ModelTokens> = emptyList()

    /**
     * Токены успешных ответов клиента [clientId] с момента [since] по провайдеру и
     * модели: из них [com.omnix.server.license.AiBudgetGate] считает расход в деньгах.
     * Реализации без хранилища возвращают пустой список.
     */
    suspend fun tokenUsageSince(clientId: String, since: Instant): List<ModelTokens> = emptyList()

    /** Успешные ответы клиента с момента [since], по времени (старые первыми). */
    suspend fun tokenRecordsSince(clientId: String, since: Instant): List<TimedTokens> = emptyList()
}

/** Токены одного провайдера и модели за период; [longPrompt] — запросы длиннее 100 000 токенов (у Haiku другая цена). */
data class ModelTokens(
    val provider: String,
    val model: String?,
    val inputTokens: Long,
    val outputTokens: Long,
    val longPrompt: Boolean = false
)

/** Токены одного успешного ответа со временем: для скользящих окон бюджета (5 часов, сутки, неделя). */
data class TimedTokens(
    val at: Instant,
    val provider: String,
    val model: String?,
    val inputTokens: Long,
    val outputTokens: Long,
    /** Корзина ответа ([com.omnix.server.license.PlanFeature.key]); у старых записей null. */
    val feature: String? = null
)

/**
 * Bounded in-memory implementation for isolated unit/API harnesses only.
 * Production composition uses JdbcUsageRepository so records are shared and
 * restart-safe. This implementation deliberately remains useful for tests that
 * must not require infrastructure.
 */
class InMemoryUsageRepository(
    private val maxRecords: Int = 10_000
) : UsageRepository {

    init {
        require(maxRecords >= 0) { "maxRecords must be non-negative" }
    }

    private val records = ConcurrentLinkedQueue<AiUsageRecord>()
    private val recordCount = AtomicInteger(0)

    override suspend fun record(usage: AiUsageRecord) {
        synchronized(records) {
            records.add(usage)
            recordCount.incrementAndGet()
            // ConcurrentLinkedQueue.size — O(n). Отдельный атомарный счётчик
            // сохраняет bounded-memory операцию O(1) и не деградирует после
            // достижения лимита на каждом последующем запросе.
            while (recordCount.get() > maxRecords) {
                if (records.poll() != null) {
                    recordCount.decrementAndGet()
                } else {
                    // Защита от рассинхронизации при будущих изменениях.
                    recordCount.set(0)
                    break
                }
            }
        }
    }

    override suspend fun recentFor(clientId: String, limit: Int): List<AiUsageRecord> =
        synchronized(records) {
            records.filter { it.clientId == clientId }.takeLast(limit.coerceAtLeast(0))
        }

    override suspend fun all(): List<AiUsageRecord> = synchronized(records) { records.toList() }

    override suspend fun countSince(clientId: String, since: Instant, feature: String): Long =
        synchronized(records) {
            records.count {
                it.clientId == clientId && !it.timestamp.isBefore(since) && it.success &&
                    (it.feature == feature || it.feature == null)
            }.toLong()
        }

    override suspend fun providerUsageSince(provider: String, since: Instant): List<ModelTokens> =
        synchronized(records) {
            records.filter { it.success && it.provider == provider && !it.timestamp.isBefore(since) }
                .groupBy { it.model to ((it.inputTokens ?: 0L) > AiPrices.LONG_PROMPT_TOKENS) }
                .map { (key, rows) ->
                    ModelTokens(
                        provider = provider,
                        model = key.first,
                        inputTokens = rows.sumOf { it.inputTokens ?: 0L },
                        outputTokens = rows.sumOf { it.outputTokens ?: 0L },
                        longPrompt = key.second
                    )
                }
        }

    override suspend fun tokenUsageSince(clientId: String, since: Instant): List<ModelTokens> =
        synchronized(records) {
            records.filter { it.success && it.clientId == clientId && !it.timestamp.isBefore(since) }
                .mapNotNull { row -> row.provider?.let { provider -> (provider to row.model) to row } }
                .groupBy({ it.first }, { it.second })
                .map { (key, rows) ->
                    ModelTokens(key.first, key.second, rows.sumOf { it.inputTokens ?: 0L }, rows.sumOf { it.outputTokens ?: 0L })
                }
        }

    override suspend fun tokenRecordsSince(clientId: String, since: Instant): List<TimedTokens> =
        synchronized(records) {
            records.filter { it.success && it.clientId == clientId && !it.timestamp.isBefore(since) }
                .mapNotNull { row ->
                    row.provider?.let { provider ->
                        TimedTokens(
                            row.timestamp, provider, row.model, row.inputTokens ?: 0L, row.outputTokens ?: 0L, row.feature
                        )
                    }
                }
                .sortedBy { it.at }
        }

    fun size(): Int = recordCount.get()
}
