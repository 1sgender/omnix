package com.omnix.assistant.core.license

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Журнал облака: «ответил Flash», засчитанные ответы, отказы по лимиту. */
class AiTierLedgerTest {

    private val ledger = AiTierLedger()

    @Test
    fun `pro requested but flash served is remembered once`() {
        ledger.onAnswered("r1", requestedPro = true, servedPro = false, voice = false, atMs = 1_000L)
        assertTrue(ledger.takeDowngrade("r1"))
        assertFalse("запись забирается", ledger.takeDowngrade("r1"))
    }

    @Test
    fun `pro served or flash requested is not a downgrade`() {
        ledger.onAnswered("r1", requestedPro = true, servedPro = true, voice = false, atMs = 1_000L)
        ledger.onAnswered("r2", requestedPro = false, servedPro = false, voice = false, atMs = 1_000L)
        assertFalse(ledger.takeDowngrade("r1"))
        assertFalse(ledger.takeDowngrade("r2"))
    }

    /** Ответ, приготовленный во время паузы, получен под своим номером, а показан под номером вопроса. */
    @Test
    fun `an answer prepared ahead is credited to the question it was used for`() {
        ledger.onAnswered("early", requestedPro = true, servedPro = false, voice = true, atMs = 1_000L)
        ledger.move(from = "early", to = "asked")
        assertTrue(ledger.takeDowngrade("asked"))
        assertFalse(ledger.takeDowngrade("early"))

        ledger.onAnswered("early", requestedPro = true, servedPro = false, voice = true, atMs = 1_000L)
        ledger.onAnswered("asked", requestedPro = true, servedPro = true, voice = true, atMs = 2_000L)
        ledger.move(from = "early", to = "asked")
        assertFalse("свой ответ вопроса важнее", ledger.takeDowngrade("asked"))
        assertEquals(true, ledger.takeServedPro("asked"))
    }

    @Test
    fun `answers are counted in the bucket the server uses`() {
        ledger.onAnswered("r1", requestedPro = true, servedPro = true, voice = true, atMs = 1_000L)
        ledger.onAnswered("r2", requestedPro = true, servedPro = false, voice = true, atMs = 2_000L)
        ledger.onAnswered("r3", requestedPro = false, servedPro = false, voice = false, atMs = 3_000L)
        assertEquals(
            listOf(AiQuotaBucket.PRO, AiQuotaBucket.FLASH_VOICE, AiQuotaBucket.FLASH_TEXT),
            ledger.answers.value.map { it.bucket }
        )
    }

    @Test
    fun `quota refusal is kept per request and closes the bucket`() {
        val exceeded = QuotaExceeded(AiQuotaBucket.PRO, 3_600L, 1_000L)
        ledger.onQuotaExceeded("r1", exceeded)
        assertEquals(listOf(exceeded), ledger.exhausted.value)
        assertEquals(exceeded, ledger.takeQuotaExceeded("r1"))
        assertNull(ledger.takeQuotaExceeded("r1"))
        assertNull(ledger.takeQuotaExceeded("other"))
    }

    @Test
    fun `a new answer from the bucket reopens it`() {
        ledger.onQuotaExceeded("r1", QuotaExceeded(AiQuotaBucket.FLASH_TEXT, 3_600L, 1_000L))
        ledger.onQuotaExceeded("r2", QuotaExceeded(AiQuotaBucket.PRO, 3_600L, 1_000L))
        ledger.onAnswered("r3", requestedPro = false, servedPro = false, voice = false, atMs = 2_000L)
        assertEquals(listOf(AiQuotaBucket.PRO), ledger.exhausted.value.map { it.bucket })
    }

    private fun answerLeaving(percent: Int, refillSeconds: Long = 3 * 3_600L, atMs: Long = 1_000L) =
        ledger.onAnswered(
            "r$percent", requestedPro = false, servedPro = false, voice = false, atMs = atMs,
            left = AiLeft(percent, refillSeconds, strong = false)
        )

    @Test
    fun `a shrinking reserve is told twice - when it is low and when it is over`() {
        answerLeaving(60)
        assertNull(ledger.takeReserveNote())
        answerLeaving(18)
        assertEquals(ReserveNote(18, ResetWait(QuotaResetUnit.HOURS, 3)), ledger.takeReserveNote())
        answerLeaving(9)
        assertNull("второй раз о том же не говорим", ledger.takeReserveNote())
        answerLeaving(0)
        assertTrue(ledger.takeReserveNote()!!.empty)
        answerLeaving(0)
        assertNull(ledger.takeReserveNote())
        assertEquals(0, ledger.left.value?.left?.percent)
    }

    @Test
    fun `after a refill the reserve is told about again`() {
        answerLeaving(10, refillSeconds = 3_600, atMs = 0)
        ledger.takeReserveNote()
        // Час прошёл, запас пополнился и снова потрачен одним большим ответом.
        answerLeaving(12, atMs = 3_600_000)
        assertEquals(12, ledger.takeReserveNote()?.percent)
    }

    @Test
    fun `a note nobody read is dropped once the reserve is back`() {
        answerLeaving(10)
        answerLeaving(90, refillSeconds = 0)
        assertNull(ledger.takeReserveNote())
    }

    @Test
    fun `an old server says nothing about the reserve`() {
        ledger.onAnswered("r1", requestedPro = false, servedPro = false, voice = false, atMs = 1_000L)
        assertNull(ledger.left.value)
        assertNull(ledger.takeReserveNote())
    }

    @Test
    fun `blank request ids are not remembered`() {
        ledger.onAnswered("", requestedPro = true, servedPro = false, voice = false, atMs = 1_000L)
        ledger.onQuotaExceeded("", QuotaExceeded(AiQuotaBucket.PRO, 60L, 1_000L))
        assertFalse(ledger.takeDowngrade(""))
        assertNull(ledger.takeQuotaExceeded(""))
        // Но ответ и отказ всё равно учтены в остатке.
        assertEquals(1, ledger.answers.value.size)
        assertEquals(1, ledger.exhausted.value.size)
    }
}
