package com.omnix.server.license

import com.omnix.server.auth.AuthSource
import com.omnix.server.auth.AuthenticatedClient
import com.omnix.server.auth.ClientTier
import com.omnix.server.usage.UsageRepository
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Дневные квоты тарифа (voice/base AI).
 *
 * Считает ТОЛЬКО успешные запросы за календарные сутки UTC — отклонённые
 * (лимит, приватность, ошибки) квоту не тратят. Наследие без feature-метки
 * (NULL, до V009) консервативно засчитывается в каждую корзину.
 *
 * - LICENSE_TOKEN без плана → FREE (fail-closed);
 * - STATIC ADMIN/INTERNAL → без квот (доверенный операторский путь, не
 *   раздаётся пользователям);
 * - STATIC FREE → квоты FREE (статический тестовый токен не должен быть
 *   безлимитной дырой).
 */
class PlanQuotaGate(
    private val usage: UsageRepository,
    private val clock: Clock = Clock.systemUTC()
) {
    sealed interface Verdict {
        data object Allowed : Verdict
        data class Limited(
            val retryAfterSeconds: Long,
            val limit: Int,
            val used: Long
        ) : Verdict
    }

    /**
     * Запросы, которые прошли проверку и ещё ждут ответа провайдера: в ai_usage_records
     * они появятся только после ответа. Без них пачка из 20 параллельных запросов при
     * used = 19 из 20 проходила целиком (аудит 13.12).
     */
    private val inFlight = ConcurrentHashMap<String, AtomicInteger>()

    private fun key(client: AuthenticatedClient, feature: PlanFeature) = client.clientId + "|" + feature.key

    /**
     * Проверка с резервом: при [Verdict.Allowed] место занято до [release]. Резерв берётся
     * до подсчёта, поэтому одновременные запросы видят друг друга без блокировок.
     */
    suspend fun acquire(client: AuthenticatedClient, feature: PlanFeature): Verdict {
        val counter = inFlight.computeIfAbsent(key(client, feature)) { AtomicInteger() }
        val othersPending = counter.incrementAndGet() - 1
        var reserved = false
        try {
            val verdict = evaluate(client, feature, othersPending.toLong())
            reserved = verdict is Verdict.Allowed
            return verdict
        } finally {
            if (!reserved) counter.decrementAndGet()
        }
    }

    /**
     * Запрос, занявший место через [acquire], закончен (успехом или ошибкой).
     * Счётчики из карты не удаляются: их не больше, чем активных клиентов × 3, а удаление
     * гонялось бы с параллельным [acquire].
     */
    fun release(client: AuthenticatedClient, feature: PlanFeature) {
        inFlight[key(client, feature)]?.updateAndGet { (it - 1).coerceAtLeast(0) }
    }

    suspend fun check(client: AuthenticatedClient, feature: PlanFeature): Verdict = evaluate(client, feature, 0)

    private suspend fun evaluate(client: AuthenticatedClient, feature: PlanFeature, pending: Long): Verdict {
        if (client.authSource == AuthSource.STATIC &&
            client.tier != ClientTier.FREE
        ) {
            return Verdict.Allowed
        }
        val limits = PlanCatalog.forPlanId(client.planId ?: PlanCatalog.FREE)
        val quota = limits.serverQuota(feature) ?: return Verdict.Allowed
        val dayStart = LocalDate.now(clock).atStartOfDay(ZoneOffset.UTC).toInstant()
        val used = usage.countSince(client.clientId, dayStart, feature.key) + pending
        if (used >= quota) {
            val retryAfter = Duration.between(clock.instant(), dayStart.plus(Duration.ofDays(1)))
                .seconds.coerceAtLeast(1)
            return Verdict.Limited(retryAfterSeconds = retryAfter, limit = quota, used = used)
        }
        if (feature == PlanFeature.PRO_AI) {
            // Pro дополнительно ограничен месяцем (календарный месяц UTC).
            val monthQuota = limits.monthlyProAi
            val monthStart = LocalDate.now(clock).withDayOfMonth(1)
                .atStartOfDay(ZoneOffset.UTC).toInstant()
            val monthUsed = usage.countSince(client.clientId, monthStart, feature.key) + pending
            if (monthUsed >= monthQuota) {
                val nextMonth = LocalDate.now(clock).withDayOfMonth(1).plusMonths(1)
                    .atStartOfDay(ZoneOffset.UTC).toInstant()
                val retryAfter = Duration.between(clock.instant(), nextMonth).seconds.coerceAtLeast(1)
                return Verdict.Limited(retryAfterSeconds = retryAfter, limit = monthQuota, used = monthUsed)
            }
        }
        return Verdict.Allowed
    }
}
