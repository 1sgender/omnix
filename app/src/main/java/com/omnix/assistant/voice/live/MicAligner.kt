package com.omnix.assistant.voice.live

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Ставит звук телефона и наушника вровень по времени.
 *
 * Наушник приходит по Bluetooth позже, а запись телефона копится, пока он включается: заранее не
 * известно даже, кто из двух отстаёт. Без выравнивания слова собеседника двоятся, а их концы,
 * слышные уже только в наушнике, [DualMicMixer] вырезает как голос владельца.
 *
 * Сдвиг ищется взаимной корреляцией последней секунды: грубо на 4 кГц в пределах ±300 мс, потом до
 * отсчёта. Верим только ясному пику, который повторился в следующем замере. На записи речи (26.12)
 * у одного и того же голоса пик 0,99 (с шумом 5 дБ — 0,66), у разных голосов не выше 0,21. Пока
 * уверенности нет, звук идёт как пришёл.
 */
internal class MicAligner {

    /** Сдвиг в отсчётах: больше нуля — отстаёт наушник, меньше — телефон. */
    var delay = 0
        private set

    private var applied = 0
    private var candidate: Int? = null
    private val phone = ShortArray(HISTORY)
    private val earbud = ShortArray(HISTORY)
    private var filled = 0
    private var sinceCheck = 0

    /** Принимает кадры одинаковой длины, возвращает звучавшие одновременно: телефон и наушник. */
    fun align(phoneFrame: ShortArray, earbudFrame: ShortArray): Pair<ShortArray, ShortArray> {
        val n = phoneFrame.size
        push(phone, phoneFrame)
        push(earbud, earbudFrame)
        filled = minOf(HISTORY, filled + n)
        sinceCheck += n
        if (filled == HISTORY && sinceCheck >= CHECK_EVERY) {
            sinceCheck = 0
            measure()
        }
        val before = applied
        applied = delay
        return late(phone, n, max(before, 0), max(delay, 0)) to late(earbud, n, max(-before, 0), max(-delay, 0))
    }

    private fun push(history: ShortArray, frame: ShortArray) {
        history.copyInto(history, 0, frame.size)
        frame.copyInto(history, history.size - frame.size)
    }

    /** Последний кадр, каким он был [lag] отсчётов назад. Новый сдвиг вплывает за кадр, без щелчка. */
    private fun late(history: ShortArray, n: Int, was: Int, lag: Int): ShortArray {
        val from = history.size - n
        if (was == lag) return history.copyOfRange(from - lag, from - lag + n)
        return ShortArray(n) { i ->
            val share = (i + 1f) / n
            (history[from - was + i] * (1 - share) + history[from - lag + i] * share).toInt().toShort()
        }
    }

    private fun measure() {
        if (DualMicMixer.levelDb(phone) < QUIET_DB || DualMicMixer.levelDb(earbud) < QUIET_DB) return
        val found = coarse() ?: return
        val exact = refine(found * STEP)
        if (candidate?.let { abs(it - exact) <= AGREE } == true) delay = exact
        candidate = exact
    }

    /** Сдвиг в отсчётах 4 кГц; null — пик слабый или не один (чужой голос, ровный тон). */
    private fun coarse(): Int? {
        val p = thin(phone)
        val e = thin(earbud)
        val pEnergy = energy(p)
        val eEnergy = energy(e)
        val like = FloatArray(2 * COARSE_LAG + 1) { i ->
            val lag = i - COARSE_LAG
            val pFrom = p.size - COARSE_WINDOW - max(lag, 0)
            val eFrom = e.size - COARSE_WINDOW - max(-lag, 0)
            var sum = 0f
            for (k in 0 until COARSE_WINDOW) sum += p[pFrom + k] * e[eFrom + k]
            val power = (pEnergy[pFrom + COARSE_WINDOW] - pEnergy[pFrom]) * (eEnergy[eFrom + COARSE_WINDOW] - eEnergy[eFrom])
            if (power > 0) (sum / sqrt(power)).toFloat() else 0f
        }
        val best = like.indices.maxByOrNull { like[it] } ?: return null
        val rival = like.indices.filter { abs(it - best) > NEAR }.maxOf { like[it] }
        return (best - COARSE_LAG).takeIf { like[best] >= SURE && like[best] >= rival * CLEARLY }
    }

    private fun refine(around: Int): Int =
        (around - STEP - 2..around + STEP + 2).filter { abs(it) <= MAX_LAG }.maxByOrNull { lag ->
            val pFrom = HISTORY - WINDOW - max(lag, 0)
            val eFrom = HISTORY - WINDOW - max(-lag, 0)
            var sum = 0L
            for (k in 0 until WINDOW) sum += phone[pFrom + k].toLong() * earbud[eFrom + k]
            sum
        } ?: around

    /** Каждый четвёртый отсчёт без низкого гула: он у двух микрофонов похож при любом сдвиге. */
    private fun thin(history: ShortArray): FloatArray {
        var last = 0f
        return FloatArray(history.size / STEP) { i ->
            var sum = 0f
            for (k in 0 until STEP) sum += history[i * STEP + k]
            val now = sum / STEP
            (now - HUM * last).also { last = now }
        }
    }

    private fun energy(samples: FloatArray): DoubleArray {
        val total = DoubleArray(samples.size + 1)
        for (i in samples.indices) total[i + 1] = total[i] + samples[i] * samples[i]
        return total
    }

    private companion object {
        /** 300 мс при 16 кГц: больше Bluetooth не отстаёт. */
        const val MAX_LAG = 4_800
        const val WINDOW = 16_000
        const val HISTORY = WINDOW + MAX_LAG
        const val CHECK_EVERY = 8_000
        const val STEP = 4
        const val COARSE_LAG = MAX_LAG / STEP
        const val COARSE_WINDOW = WINDOW / STEP
        const val HUM = 0.9f

        /** Соседи пика до 30 мс — тот же пик: голос похож сам на себя через период. */
        const val NEAR = 120
        const val SURE = 0.4f
        const val CLEARLY = 1.5f

        /** Два замера подряд расходятся не больше чем на 2 мс. */
        const val AGREE = 32
        const val QUIET_DB = -55f
    }
}
