package com.omnix.server.license

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

/** Порции: за раз не потратить весь месяц, а потраченное возвращается постепенно. */
class PersonalAllowanceTest {

    private val now = Instant.parse("2026-12-20T10:00:00Z")

    /** Порция $0.1, за сутки две, неделя $0.7, месяц $3. */
    private val budgets = mapOf(
        BudgetWindow.FIVE_HOURS to 0.1,
        BudgetWindow.DAY to 0.2,
        BudgetWindow.WEEK to 0.7,
        BudgetWindow.MONTH to 3.0
    )

    private fun hours(ago: Long, usd: Double) = Spending(now.minus(Duration.ofHours(ago)), usd)

    private fun allowance(vararg spent: Spending, pendingUsd: Double = 0.0) =
        PersonalAllowance(spent.toList(), budgets, now, pendingUsd)

    private val hour = Duration.ofHours(1).seconds
    private val day = Duration.ofDays(1).seconds

    @Test
    fun `an untouched portion is full`() {
        val fresh = allowance()
        assertEquals(0.1, fresh.leftUsd, 1e-9)
        assertEquals(100, fresh.percentLeft)
        assertEquals(0L, fresh.refillSeconds)
        assertNull(fresh.closedWindow())
    }

    @Test
    fun `a spent portion comes back five hours later`() {
        val spent = allowance(hours(1, 0.1))
        assertEquals(0, spent.percentLeft)
        assertEquals(BudgetWindow.FIVE_HOURS, spent.closedWindow())
        assertEquals(4 * hour, spent.reopensInSeconds())
        assertEquals(4 * hour, spent.refillSeconds)
    }

    @Test
    fun `money returns answer by answer, not all at once`() {
        val spent = allowance(hours(4, 0.05), hours(1, 0.06))
        assertTrue(spent.leftUsd < 0)
        assertEquals(0, spent.percentLeft)
        // Через час вернётся первый ответ, и порция откроется; через четыре она почти вся: последние
        // 10 % держит суточное окно, но «ждите 20 часов» было бы неправдой.
        assertEquals(hour, spent.reopensInSeconds())
        assertEquals(4 * hour, spent.refillSeconds)
    }

    @Test
    fun `two portions a day are the most`() {
        val spent = allowance(hours(23, 0.1), hours(6, 0.1))
        assertEquals(BudgetWindow.DAY, spent.closedWindow())
        assertEquals(hour, spent.reopensInSeconds())
    }

    @Test
    fun `a heavy week waits for its oldest day`() {
        val week = (1L..6L).map { hours(it * 24 + 1, 0.12) }.toTypedArray()
        val spent = allowance(*week)
        assertEquals(BudgetWindow.WEEK, spent.closedWindow())
        assertEquals(day - hour, spent.reopensInSeconds())
    }

    @Test
    fun `the month is the outer wall`() {
        val spent = allowance(Spending(Instant.parse("2026-12-01T00:00:00Z"), 3.0))
        assertEquals(BudgetWindow.MONTH, spent.closedWindow())
        // До 1 января 00:00 UTC: 11 дней и 14 часов.
        assertEquals(11 * day + 14 * hour, spent.reopensInSeconds())
        // Прошлый месяц в счёт не идёт.
        assertNull(allowance(Spending(Instant.parse("2026-11-30T23:59:59Z"), 3.0)).closedWindow())
    }

    @Test
    fun `the end of a month waits for the later of two walls`() {
        // 31 декабря: через час новый месяц, но недельное окно от этого не открывается.
        val newYearEve = Instant.parse("2026-12-31T23:00:00Z")
        val spent = PersonalAllowance(
            listOf(Spending(newYearEve.minus(Duration.ofDays(2)), 3.0)), budgets, newYearEve
        )
        assertEquals(BudgetWindow.WEEK, spent.closedWindow())
        assertEquals(5 * day, spent.reopensInSeconds())
    }

    @Test
    fun `hearing looks only at the long windows`() {
        val spent = allowance(hours(1, 0.15))
        assertEquals(BudgetWindow.FIVE_HOURS, spent.closedWindow())
        assertNull(spent.closedWindow(BudgetWindow.LONG))
    }

    @Test
    fun `a strong answer leaves room for ordinary ones`() {
        assertTrue(allowance().fitsStrong(0.08))
        assertFalse(allowance().fitsStrong(0.081))
        assertTrue(allowance(hours(1, 0.05)).fitsStrong(0.03))
        assertFalse(allowance(hours(1, 0.05)).fitsStrong(0.04))
    }

    @Test
    fun `answers still being written are already counted`() {
        val busy = allowance(hours(1, 0.03), pendingUsd = 0.05)
        assertEquals(0.02, busy.leftUsd, 1e-9)
        assertFalse(busy.fitsStrong(0.03))
        // Человеку показывается его остаток после ответа, а не чужие ответы в работе.
        assertEquals(60, busy.after(0.01).percentLeft)
    }

    @Test
    fun `a big answer never makes the rest negative on screen`() {
        assertEquals(0, allowance().after(5.0).percentLeft)
    }

    @Test
    fun `seven full portions are one week and a month cannot be spent in a day`() {
        for (plan in listOf(PlanCatalog.PRO, PlanCatalog.OMNIX)) {
            val limits = PlanCatalog.forPlanId(plan)
            assertEquals(limits.weeklyAiBudgetUsd, limits.fiveHourAiBudgetUsd * 7, 1e-9)
            assertTrue(plan, limits.aiBudgets.getValue(BudgetWindow.DAY) < limits.monthlyAiBudgetUsd / 14)
        }
        val free = PlanCatalog.forPlanId(PlanCatalog.FREE)
        // Один веб-поиск ($0.005) помещается в порцию бесплатного тарифа.
        assertTrue(free.fiveHourAiBudgetUsd > AiPrices.BRAVE_FEE)
    }
}
