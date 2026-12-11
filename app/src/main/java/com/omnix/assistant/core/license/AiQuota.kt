package com.omnix.assistant.core.license

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.ceil

/**
 * Сколько ответов ИИ сервер уже засчитал (поле usage validate-ответа).
 * Зеркало server PlanUsageDto: сутки UTC по корзинам и календарный месяц UTC
 * для Pro, тем же счётом, что у серверного PlanQuotaGate.
 */
@Serializable
data class PlanAiUsage(
    @SerialName("used_today") val usedToday: UsedToday = UsedToday(),
    @SerialName("used_month") val usedMonth: UsedMonth = UsedMonth(),
    /** Потрачено облачным ИИ за месяц UTC, USD; null — старый сервер. */
    @SerialName("ai_spent_month_usd") val aiSpentMonthUsd: Double? = null,
    /** Потрачено за скользящие 5 часов, USD. */
    @SerialName("ai_spent_5h_usd") val aiSpent5hUsd: Double? = null,
    /** Потрачено за скользящие 7 дней, USD. */
    @SerialName("ai_spent_week_usd") val aiSpentWeekUsd: Double? = null
) {
    @Serializable
    data class UsedToday(
        @SerialName("voice_ai") val voiceAi: Long = 0,
        @SerialName("base_ai") val baseAi: Long = 0,
        @SerialName("pro_ai") val proAi: Long = 0
    )

    @Serializable
    data class UsedMonth(
        @SerialName("pro_ai") val proAi: Long = 0
    )
}

/** Корзина квоты — как сервер засчитывает успешный ответ (AiRouter.recordUsage). */
enum class AiQuotaBucket {
    FLASH_VOICE,
    FLASH_TEXT,
    PRO,

    /** Бюджет ИИ в деньгах (5 часов, неделя или месяц): кончился — облако закрыто до Retry-After. */
    BUDGET;

    companion object {
        fun of(servedPro: Boolean, voice: Boolean): AiQuotaBucket = when {
            servedPro -> PRO
            voice -> FLASH_VOICE
            else -> FLASH_TEXT
        }
    }
}

/** Ответ облака, засчитанный после последнего validate (сервер о нём ещё не рассказал). */
data class LocalAnswer(val bucket: AiQuotaBucket, val atMs: Long)

/** Сервер отказал QUOTA_EXCEEDED: какая корзина кончилась и когда обновится. */
data class QuotaExceeded(
    val bucket: AiQuotaBucket,
    /** Retry-After сервера; null — старый сервер, считаем до конца суток UTC. */
    val retryAfterSeconds: Long?,
    val atMs: Long
) {
    /** Когда корзина снова откроется. */
    fun untilMs(): Long = atMs + 1_000L * (retryAfterSeconds?.takeIf { it > 0 } ?: AiQuotaClock.secondsUntilNextUtcDay(atMs))

    companion object {
        const val CODE = "QUOTA_EXCEEDED"
        private const val SCOPE_PRO = "pro"
        private const val SCOPE_FLASH = "flash"
        private const val SCOPE_BUDGET = "budget"

        /**
         * Разбор отказа сервера. Корзину называет заголовок X-Quota-Scope; без
         * него (старый сервер) — Pro, если просили Pro, иначе Flash по источнику.
         */
        fun parse(
            code: String,
            scopeHeader: String?,
            retryAfterHeader: String?,
            requestedPro: Boolean,
            voice: Boolean,
            nowMs: Long
        ): QuotaExceeded? {
            if (code != CODE) return null
            val scope = scopeHeader?.trim()?.lowercase()
            val bucket = when {
                scope == SCOPE_BUDGET -> AiQuotaBucket.BUDGET
                scope == SCOPE_PRO -> AiQuotaBucket.PRO
                scope == SCOPE_FLASH -> AiQuotaBucket.of(servedPro = false, voice = voice)
                requestedPro -> AiQuotaBucket.PRO
                else -> AiQuotaBucket.of(servedPro = false, voice = voice)
            }
            val retryAfter = retryAfterHeader?.trim()?.toLongOrNull()?.takeIf { it > 0 }
            return QuotaExceeded(bucket, retryAfter, nowMs)
        }
    }
}

/** Одна строка «Сегодня осталось»: лимит тарифа и остаток (null — сервер не сообщил использованное). */
data class QuotaLine(val limit: Int, val remaining: Int?)

/** Экран «Сегодня осталось»: Flash голос/текст и Pro день/месяц. */
data class AiQuotaRemaining(
    val flashVoice: QuotaLine,
    val flashText: QuotaLine,
    val proToday: QuotaLine,
    val proMonth: QuotaLine,
    /** Сколько процентов бюджета ИИ на 5 часов осталось; null — бюджета нет или он неизвестен. */
    val budget5hLeft: Int? = null,
    /** Сколько процентов бюджета ИИ на неделю осталось; null — бюджета нет или он неизвестен. */
    val budgetWeekLeft: Int? = null
) {
    /** Pro есть в тарифе: строки Pro показываем только тогда. */
    val proInPlan: Boolean get() = proToday.limit > 0
}

/** Сутки и месяц UTC — те же границы, что у серверного PlanQuotaGate. */
object AiQuotaClock {
    fun dayStartMs(nowMs: Long): Long =
        Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).toLocalDate()
            .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    fun monthStartMs(nowMs: Long): Long =
        Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).toLocalDate().withDayOfMonth(1)
            .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    fun secondsUntilNextUtcDay(nowMs: Long): Long =
        ((dayStartMs(nowMs) + DAY_MS - nowMs) / 1_000L).coerceAtLeast(1L)

    const val DAY_MS = 24L * 60 * 60 * 1_000
}

/**
 * Честный остаток: использованное по снимку сервера (validate) плюс ответы,
 * полученные после снимка. Снимок вчерашний (или прошлого месяца) — его
 * использованное уже обнулилось. Отказ QUOTA_EXCEEDED закрывает корзину до
 * обновления, что бы ни говорил счёт.
 */
object AiQuotaCalculator {

    fun remaining(
        entitlements: PlanEntitlements,
        usage: PlanAiUsage?,
        usageAtMs: Long,
        localAnswers: List<LocalAnswer>,
        exhausted: List<QuotaExceeded>,
        nowMs: Long
    ): AiQuotaRemaining {
        val dayStart = AiQuotaClock.dayStartMs(nowMs)
        val monthStart = AiQuotaClock.monthStartMs(nowMs)
        val nextDay = dayStart + AiQuotaClock.DAY_MS

        fun line(limit: Int, serverUsed: Long?, bucket: AiQuotaBucket, since: Long, closedUntilAfter: Long): QuotaLine {
            val closed = exhausted.any { it.bucket == bucket && it.untilMs() > maxOf(nowMs, closedUntilAfter) }
            if (closed) return QuotaLine(limit, 0)
            if (usage == null || serverUsed == null) return QuotaLine(limit, null)
            val fromServer = if (usageAtMs >= since) serverUsed else 0L
            val local = localAnswers.count { it.bucket == bucket && it.atMs > usageAtMs && it.atMs >= since }
            val left = (limit - fromServer - local).coerceAtLeast(0L)
            return QuotaLine(limit, left.toInt())
        }

        return AiQuotaRemaining(
            flashVoice = line(entitlements.dailyVoiceAi, usage?.usedToday?.voiceAi, AiQuotaBucket.FLASH_VOICE, dayStart, nowMs),
            flashText = line(entitlements.dailyBaseAi, usage?.usedToday?.baseAi, AiQuotaBucket.FLASH_TEXT, dayStart, nowMs),
            proToday = line(entitlements.dailyProAi, usage?.usedToday?.proAi, AiQuotaBucket.PRO, dayStart, nowMs),
            // Месяц закрыт, только если отказ держит Pro дольше текущих суток.
            proMonth = line(entitlements.monthlyProAi, usage?.usedMonth?.proAi, AiQuotaBucket.PRO, monthStart, nextDay),
            budget5hLeft = budgetLeft(
                entitlements.fiveHourAiBudgetUsd, usage?.aiSpent5hUsd, usageAtMs, FIVE_HOURS_MS, exhausted, nowMs
            ),
            budgetWeekLeft = budgetLeft(
                entitlements.weeklyAiBudgetUsd, usage?.aiSpentWeekUsd, usageAtMs, WEEK_MS, exhausted, nowMs
            )
        )
    }

    /**
     * Остаток бюджета ИИ окна [windowMs] (5 часов или неделя) в процентах, округление вниз.
     * Снимок сервера старше окна — окно уже обновилось (100%). Отказ сервера по бюджету
     * закрывает окно: на короткое время (≤ 5 ч) — только пятичасовое, на дольше — и недельное.
     */
    fun budgetLeft(
        budgetUsd: Double,
        spentUsd: Double?,
        usageAtMs: Long,
        windowMs: Long,
        exhausted: List<QuotaExceeded>,
        nowMs: Long
    ): Int? {
        if (budgetUsd <= 0.0) return null
        val closedFor = exhausted.filter { it.bucket == AiQuotaBucket.BUDGET && it.untilMs() > nowMs }
            .maxOfOrNull { it.untilMs() - nowMs }
        if (closedFor != null && (windowMs <= FIVE_HOURS_MS || closedFor > FIVE_HOURS_MS)) return 0
        val spent = spentUsd ?: return null
        if (nowMs - usageAtMs >= windowMs) return PERCENT
        val left = (budgetUsd - spent) / budgetUsd * PERCENT
        return left.toInt().coerceIn(0, PERCENT)
    }

    const val FIVE_HOURS_MS = 5L * 60 * 60 * 1_000
    const val WEEK_MS = 7L * AiQuotaClock.DAY_MS
    private const val PERCENT = 100
}

/** Через сколько обновится лимит: часы, а для месячного лимита Pro — дни. */
enum class QuotaResetUnit { HOURS, DAYS }

/** Что сказать пользователю на QUOTA_EXCEEDED. */
data class QuotaNotice(
    val unit: QuotaResetUnit,
    val amount: Int,
    /** Кончился Pro: предложить переключиться на Flash одним нажатием. */
    val offerFlash: Boolean,
    /** Тариф без Pro (Free): «Больше ответов в Pro и Max». */
    val offerUpgrade: Boolean,
    /** Кончился месячный бюджет ИИ (а не дневной лимит). */
    val budget: Boolean = false
) {
    companion object {
        private const val SECONDS_PER_HOUR = 3_600.0
        private const val HOURS_PER_DAY = 24.0
        private const val MAX_HOURS_SHOWN = 48

        fun of(exceeded: QuotaExceeded, proInPlan: Boolean): QuotaNotice {
            val seconds = (exceeded.untilMs() - exceeded.atMs) / 1_000L
            val hours = ceil(seconds / SECONDS_PER_HOUR).toInt().coerceAtLeast(1)
            val (unit, amount) = if (hours > MAX_HOURS_SHOWN) {
                QuotaResetUnit.DAYS to ceil(hours / HOURS_PER_DAY).toInt()
            } else {
                QuotaResetUnit.HOURS to hours
            }
            val pro = exceeded.bucket == AiQuotaBucket.PRO
            return QuotaNotice(
                unit,
                amount,
                offerFlash = pro,
                offerUpgrade = !pro && !proInPlan,
                budget = exceeded.bucket == AiQuotaBucket.BUDGET
            )
        }
    }
}
