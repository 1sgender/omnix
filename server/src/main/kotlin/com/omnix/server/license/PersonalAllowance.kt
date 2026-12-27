package com.omnix.server.license

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Окна бюджета ИИ. Месяц — главный предел тарифа, остальные делят его на порции, чтобы человек
 * не потратил всё сразу: за один подход открыта одна порция, за сутки — две, за неделю — 7/30 месяца.
 */
enum class BudgetWindow(val key: String, val length: Duration?) {
    /** Одна порция. */
    FIVE_HOURS("5h", Duration.ofHours(5)),
    DAY("day", Duration.ofDays(1)),
    WEEK("week", Duration.ofDays(7)),

    /** Календарный месяц UTC. */
    MONTH("month", null);

    companion object {
        /** Без порций: только большие окна. */
        val LONG: Set<BudgetWindow> = setOf(WEEK, MONTH)
    }
}

/** Одна трата человека на ИИ, USD. */
data class Spending(val at: Instant, val usd: Double)

/**
 * Сколько человек может потратить на ИИ прямо сейчас. Чистый расчёт без базы и часов.
 *
 * Скользящие окна ничего не обнуляют разом: трата возвращается ровно через длину окна, поэтому
 * лимит восстанавливается постепенно, а не в полночь.
 */
class PersonalAllowance(
    private val spendings: List<Spending>,
    private val budgets: Map<BudgetWindow, Double>,
    private val now: Instant,
    /** Ответы, которые готовятся в эту секунду и в тратах ещё не записаны. */
    private val pendingUsd: Double = 0.0
) {
    /** Одна порция: больше этого за один подход не потратить. */
    val portionUsd: Double = budgets.getValue(BudgetWindow.FIVE_HOURS)

    /** Сколько можно потратить сейчас; ноль или меньше — порция кончилась. */
    val leftUsd: Double get() = leftUsd(budgets.keys)

    /** Остаток порции в процентах, округление вниз. */
    val percentLeft: Int get() = (leftUsd / portionUsd * PERCENT + ROUNDING).toInt().coerceIn(0, PERCENT)

    /** Через сколько секунд порция восстановится (свободно не меньше четырёх пятых); 0 — уже так. */
    val refillSeconds: Long get() = secondsUntil(portionUsd * REFILLED_SHARE)

    fun leftUsd(windows: Set<BudgetWindow>, at: Instant = now): Double =
        windows.minOf { budgets.getValue(it) - spentUsd(it, at) } - pendingUsd

    fun spentUsd(window: BudgetWindow, at: Instant = now): Double {
        val length = window.length
        return if (length == null) {
            val start = monthStart(at)
            spendings.filter { !it.at.isBefore(start) }.sumOf { it.usd }
        } else {
            val start = at.minus(length)
            spendings.filter { it.at.isAfter(start) }.sumOf { it.usd }
        }
    }

    /**
     * Поместится ли сильный ответ за [usd]. Пятая часть порции остаётся на простые вопросы: иначе два
     * сложных вопроса подряд оставляли бы человека без обычных ответов на несколько часов.
     */
    fun fitsStrong(usd: Double): Boolean = usd + portionUsd * ORDINARY_SHARE <= leftUsd

    /** Остаток после ответа, который стоил [usd]: для показа человеку, без чужих ответов в работе. */
    fun after(usd: Double): PersonalAllowance = PersonalAllowance(spendings + Spending(now, usd), budgets, now)

    /** Окно из [windows], которое закрыто и откроется последним; null — всё открыто. */
    fun closedWindow(windows: Set<BudgetWindow> = budgets.keys): BudgetWindow? =
        windows.filter { leftUsd(setOf(it)) <= 0.0 }
            .maxByOrNull { secondsUntil(portionUsd * REOPEN_SHARE, setOf(it)) }

    /** Когда закрытое окно снова откроется настолько, что хватит не на один ответ. */
    fun reopensInSeconds(windows: Set<BudgetWindow> = budgets.keys): Long =
        secondsUntil(portionUsd * REOPEN_SHARE, windows).coerceAtLeast(1)

    /** Через сколько секунд откроется [usd], если больше ничего не тратить; 0 — уже открыто. */
    private fun secondsUntil(usd: Double, windows: Set<BudgetWindow> = budgets.keys): Long {
        if (leftUsd(windows) >= usd) return 0
        val moments = buildList {
            windows.mapNotNull { it.length }.forEach { length -> spendings.forEach { add(it.at.plus(length)) } }
            add(monthStart(now).atZone(ZoneOffset.UTC).plusMonths(1).toInstant())
        }.filter { it.isAfter(now) }.distinct().sorted()
        // Со временем остаток только растёт, поэтому нужный момент ищется делением пополам.
        val found = moments.binarySearch { if (leftUsd(windows, it) >= usd) 1 else -1 }
        val moment = moments.getOrElse(-found - 1) { moments.last() }
        val wait = Duration.between(now, moment)
        return wait.seconds + if (wait.nano > 0) 1 else 0
    }

    companion object {
        /** Траты старше этого момента не попадают ни в одно окно. */
        fun earliestNeeded(now: Instant): Instant = minOf(monthStart(now), now.minus(LONGEST_WINDOW))

        private fun monthStart(at: Instant): Instant =
            LocalDate.ofInstant(at, ZoneOffset.UTC).withDayOfMonth(1).atStartOfDay(ZoneOffset.UTC).toInstant()

        private val LONGEST_WINDOW: Duration = BudgetWindow.entries.mapNotNull { it.length }.max()
        private const val PERCENT = 100

        /** 0.15 / 0.15 в дробях бывает 0,99999: без поправки полная порция показывалась бы как 99 %. */
        private const val ROUNDING = 1e-6

        /** Ждать последних процентов незачем: их может держать суточное окно, хотя порция уже почти вся. */
        private const val REFILLED_SHARE = 0.8
        private const val REOPEN_SHARE = 0.2
        private const val ORDINARY_SHARE = 0.2
    }
}
