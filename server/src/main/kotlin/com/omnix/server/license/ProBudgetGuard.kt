package com.omnix.server.license

import com.omnix.server.config.ProTierConfig
import com.omnix.server.provider.ProviderId
import com.omnix.server.usage.UsageRepository
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset

/** Какой Claude ещё можно звать в этом месяце. */
enum class ClaudeAllowance {
    /** Любой: и Sonnet за кнопкой Pro, и обычный. */
    FULL,

    /** Порог пройден: Sonnet отдыхает, обычные вопросы идут дешёвому Claude. */
    CHEAP_ONLY,

    /** Месячный бюджет кончился: отвечают остальные модели. */
    NONE
}

/**
 * Предохранитель расходов на Claude по всем людям сразу.
 *
 * Считает потраченное за календарный месяц UTC по токенам успешных ответов и цене каждой
 * модели ([AiPrices]). Дошло до `downgradeAtPercent` месячного бюджета — Pro отвечает как
 * обычный уровень, дошло до бюджета — Claude не зовётся совсем. Бюджет 0 — ограничения нет.
 *
 * Значение кэшируется на [CACHE_MS]: проверка стоит запроса в БД, а точность до минуты для
 * месячного бюджета достаточна. При сбое БД действует последний известный расход; без него
 * Claude не блокируется (иначе сбой БД выключил бы его всем).
 */
class ProBudgetGuard(
    private val usage: UsageRepository,
    private val config: ProTierConfig,
    private val clock: Clock = Clock.systemUTC(),
    private val prices: AiPrices = AiPrices(config)
) {
    private data class Snapshot(val spentUsd: Double, val monthStartEpochDay: Long, val atMs: Long)

    @Volatile
    private var cached: Snapshot? = null

    /** Расход на Claude за текущий месяц, USD. */
    suspend fun spentUsd(): Double {
        val now = clock.millis()
        val monthStart = LocalDate.now(clock).withDayOfMonth(1)
        val snapshot = cached
        if (snapshot != null &&
            snapshot.monthStartEpochDay == monthStart.toEpochDay() &&
            now - snapshot.atMs < CACHE_MS
        ) {
            return snapshot.spentUsd
        }
        val rows = try {
            usage.providerUsageSince(
                ProviderId.ANTHROPIC.name,
                monthStart.atStartOfDay(ZoneOffset.UTC).toInstant()
            )
        } catch (failure: kotlinx.coroutines.CancellationException) {
            throw failure
        } catch (_: Throwable) {
            return snapshot?.spentUsd ?: 0.0
        }
        val spent = prices.costUsd(rows)
        cached = Snapshot(spent, monthStart.toEpochDay(), now)
        return spent
    }

    suspend fun allowance(): ClaudeAllowance {
        val threshold = config.downgradeThresholdUsd ?: return ClaudeAllowance.FULL
        val spent = spentUsd()
        return when {
            spent >= config.monthlyBudgetUsd -> ClaudeAllowance.NONE
            spent >= threshold -> ClaudeAllowance.CHEAP_ONLY
            else -> ClaudeAllowance.FULL
        }
    }

    companion object {
        const val CACHE_MS = 60_000L
    }
}
