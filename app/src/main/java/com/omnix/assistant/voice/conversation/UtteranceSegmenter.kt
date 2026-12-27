package com.omnix.assistant.voice.conversation

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Режет поток с микрофона на фразы по паузам: фраза начинается, когда звук
 * громче фонового шума, и заканчивается после [endSilenceMs] тишины.
 * Порог плавает за шумом: в кафе и в тихой комнате он разный.
 *
 * Кормится кадрами по 20 мс (320 сэмплов при 16 кГц); возвращает готовую
 * фразу или null.
 */
class UtteranceSegmenter(
    private val sampleRate: Int = 16_000,
    private val minSpeechMs: Int = 250,
    private val endSilenceMs: Int = 700,
    private val maxUtteranceMs: Int = 15_000,
    private val preRollMs: Int = 300,
    /**
     * Во сколько раз голос громче шума. Было 3.0: в кафе (голос всего на 5 дБ громче фона)
     * терялась каждая 14-я фраза целиком. 2.5 на 228 записях с шумом: потерь 3 вместо 16,
     * ложных фраз на 80 записях чистого шума столько же — одна (17.12).
     */
    private val speechToNoise: Double = 2.5,
    /**
     * Внутри фразы тише допустимо: голос к концу слов и фраз затихает. С одним порогом в шуме
     * обрывалась каждая девятая фраза на полуслове («let me be perfectly…»). Гистерезис 1.6
     * на 334 записях: обрезанных (<90% речи) 5 вместо 38. Речь для [minSpeechMs] считается
     * только по громким кадрам, чтобы всплеск шума не растягивался во фразу (17.12).
     */
    private val continueToNoise: Double = 1.6,
    /** Ниже этого уровня — всегда тишина (цифровой ноль, выключенный микрофон). */
    private val absoluteFloor: Double = 300.0,
    /** Первые кадры только измеряют фон: гул с самого начала — не речь. */
    private val warmupMs: Int = 300,
    /**
     * Фраза длиннее этого режется уже на коротком вдохе ([quickEndSilenceMs]), а не только
     * на настоящей паузе. Переводчик (17.12): собеседник говорит без пауз — без этого фраза
     * копилась до [maxUtteranceMs], и перевод отставал на 15 секунд. null — не резать.
     */
    private val quickEndAfterMs: Int? = null,
    private val quickEndSilenceMs: Int = 250,
    /**
     * Фон — самый тихий звук за последние столько миллисекунд, а не среднее первых кадров.
     * Видео или разговор, начавшиеся раньше переводчика, старый способ принимал за шум: из тихой
     * непрерывной речи он слышал 15–60 %, этот — 98 % (25.12, записи диктора). null — по-старому.
     */
    floorWindowMs: Int? = null
) {
    private val floor = floorWindowMs?.let { NoiseFloor(ms(it) / FLOOR_FRAME) }
    private var noiseLevel = absoluteFloor
    private var warmupLeft = ms(warmupMs)
    private var warmupSum = 0.0
    private var warmupFrames = 0
    private val preRoll = ArrayDeque<ShortArray>()
    private var preRollSamples = 0
    private val utterance = ArrayList<ShortArray>()
    private var utteranceSamples = 0
    private var speechSamples = 0
    private var silenceSamples = 0
    private var inSpeech = false

    /** true, пока идёт фраза: экран показывает «слушаю». */
    val isCapturing: Boolean get() = inSpeech

    /** Сколько отсчётов от начала фразы до последнего слышного звука. Растёт, пока человек говорит. */
    val spokenSamples: Int get() = utteranceSamples - silenceSamples

    /** Сколько миллисекунд человек уже молчит внутри фразы. */
    val quietMs: Int get() = silenceSamples / (sampleRate / 1000)

    /** Всё, что сказано к этой минуте: слова на экране появляются, не дожидаясь конца фразы. */
    fun spokenSoFar(): ShortArray = flatten(utteranceSamples)

    fun accept(frame: ShortArray): ShortArray? {
        val level = rms(frame)
        if (floor != null) noiseLevel = max(floor.accept(level), absoluteFloor / 3)
        if (warmupLeft > 0) {
            warmupLeft -= frame.size
            warmupSum += max(level, absoluteFloor / 3)
            warmupFrames++
            if (floor == null) noiseLevel = warmupSum / warmupFrames
            pushPreRoll(frame)
            return null
        }
        val loud = level > max(absoluteFloor, noiseLevel * speechToNoise)

        if (!inSpeech) {
            // Фон учитываем только вне речи, медленно.
            if (floor == null) noiseLevel = noiseLevel * 0.95 + max(level, absoluteFloor / 3) * 0.05
            pushPreRoll(frame)
            if (loud) {
                inSpeech = true
                utterance.clear()
                utteranceSamples = 0
                for (f in preRoll) add(f)
                preRoll.clear()
                preRollSamples = 0
                speechSamples = frame.size
                silenceSamples = 0
            }
            return null
        }

        add(frame)
        if (loud) speechSamples += frame.size
        if (level > max(absoluteFloor, noiseLevel * continueToNoise)) {
            silenceSamples = 0
        } else {
            silenceSamples += frame.size
        }

        val longEnough = quickEndAfterMs != null && utteranceSamples >= ms(quickEndAfterMs)
        val ended = silenceSamples >= ms(if (longEnough) quickEndSilenceMs else endSilenceMs)
        val tooLong = utteranceSamples >= ms(maxUtteranceMs)
        if (!ended && !tooLong) return null
        if (!ended && quickEndAfterMs != null) return splitAtQuietest()

        return endPhrase(if (ended) withShortTail() else utteranceSamples)
    }

    /** Человек сам закончил («Готово»): всё, что он успел сказать, паузу не ждём. */
    fun finish(): ShortArray? = if (inSpeech) endPhrase(withShortTail()) else null

    /** Хвост тишины не нужен распознавателю — оставляем 200 мс. */
    private fun withShortTail(): Int = spokenSamples + ms(200)

    private fun endPhrase(samples: Int): ShortArray? {
        val result = if (speechSamples >= ms(minSpeechMs)) flatten(samples.coerceAtMost(utteranceSamples)) else null
        inSpeech = false
        utterance.clear()
        utteranceSamples = 0
        speechSamples = 0
        silenceSamples = 0
        return result
    }

    /**
     * Говорят без единого вдоха: режем там, где тише всего за последнюю секунду с половиной, а не
     * посреди слова. Остаток — начало следующей фразы.
     */
    private fun splitAtQuietest(): ShortArray? {
        var from = utterance.size
        var searched = 0
        while (from > 1 && searched < ms(SPLIT_SEARCH_MS)) searched += utterance[--from].size
        val cut = 1 + ((from until utterance.size).minByOrNull { rms(utterance[it]) } ?: return null)
        val count = (0 until cut).sumOf { utterance[it].size }
        val result = if (speechSamples >= ms(minSpeechMs)) flatten(count) else null
        val rest = utterance.drop(cut)
        utterance.clear()
        utteranceSamples = 0
        rest.forEach(::add)
        val threshold = max(absoluteFloor, noiseLevel * speechToNoise)
        speechSamples = rest.filter { rms(it) > threshold }.sumOf { it.size }
        silenceSamples = 0
        return result
    }

    /** Сброс между сессиями и после озвучки перевода. */
    fun reset() {
        inSpeech = false
        utterance.clear()
        utteranceSamples = 0
        speechSamples = 0
        silenceSamples = 0
        preRoll.clear()
        preRollSamples = 0
    }

    private fun add(frame: ShortArray) {
        utterance.add(frame)
        utteranceSamples += frame.size
    }

    private fun pushPreRoll(frame: ShortArray) {
        preRoll.addLast(frame)
        preRollSamples += frame.size
        while (preRollSamples > ms(preRollMs) && preRoll.size > 1) {
            preRollSamples -= preRoll.removeFirst().size
        }
    }

    private fun flatten(count: Int): ShortArray {
        val out = ShortArray(count)
        var pos = 0
        for (f in utterance) {
            val n = minOf(f.size, count - pos)
            if (n <= 0) break
            f.copyInto(out, pos, 0, n)
            pos += n
        }
        return out
    }

    private fun ms(value: Int): Int = sampleRate / 1000 * value

    /** Нижний уровень звука за последние [size] кадров: в любой речи есть щели между словами. */
    private class NoiseFloor(size: Int) {
        private val levels = DoubleArray(size)
        private var count = 0
        private var value = 0.0

        fun accept(level: Double): Double {
            levels[count % levels.size] = level
            count++
            // Каждый кадр сортировать незачем: фон меняется медленно.
            if (count <= FLOOR_REFRESH_FRAMES || count % FLOOR_REFRESH_FRAMES == 0) {
                val known = levels.copyOf(minOf(count, levels.size)).apply { sort() }
                value = known[(known.size - 1) / FLOOR_SHARE]
            }
            return value
        }
    }

    companion object {
        /** Кадр микрофона: 20 мс при 16 кГц. */
        private const val FLOOR_FRAME = 320
        private const val FLOOR_REFRESH_FRAMES = 5
        /** Фон — десятая часть самых тихих кадров. */
        private const val FLOOR_SHARE = 10
        private const val SPLIT_SEARCH_MS = 1_500

        fun rms(frame: ShortArray): Double {
            if (frame.isEmpty()) return 0.0
            var sum = 0.0
            for (s in frame) sum += s.toDouble() * s
            return sqrt(sum / frame.size)
        }
    }
}
