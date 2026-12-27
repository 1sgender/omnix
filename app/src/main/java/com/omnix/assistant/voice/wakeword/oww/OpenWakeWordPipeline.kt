package com.omnix.assistant.voice.wakeword.oww

/**
 * Стриминговый пайплайн openWakeWord — порт _streaming_features/_streaming_melspectrogram
 * из dscripka/openWakeWord (utils.py) 1:1, без аллокационного мусора портов.
 *
 * Цепочка на каждые 1280 сэмплов (80 мс @16 кГц):
 * 1. хвост (накопленное + 480 сэмплов оверлапа) -> mel -> 8 новых строк [8, 32];
 * 2. новые строки -> потоковая сеть, которая помнит прошлые, -> embedding [96] по последним 76;
 * 3. когда эмбеддингов >= 16 — последние 16 -> классификатор -> скор.
 *
 * Чистый Kotlin (сессии инжектятся) — покрыт JVM-тестами на фейковых сессиях
 * с точными шейпами из живого прогона ONNX.
 */
class OpenWakeWordPipeline(
    private val mel: MelComputer,
    private val embedder: EmbeddingComputer,
    private val classifier: WakeClassifier,
) {
    data class FrameResult(
        val score: Float,
        /** Задержки стадий на этом чанке, мс (монотонные часы). */
        val melMs: Long,
        val embMs: Long,
        val clfMs: Long,
        /** Окно признаков [16][96], по которому посчитан скор; null — детектор без признаков (фраза). */
        val features: List<FloatArray>? = null,
    )

    companion object {
        /** Чанк стриминга: 80 мс @16 кГц (эталон utils.py). */
        const val CHUNK_SAMPLES = 1280
        /** Оверлап сырого аудио для mel: 160*3 (эталон). */
        const val MEL_OVERLAP_SAMPLES = 480
        /** Мел-бинов на кадр (выход melspectrogram.onnx). */
        const val MEL_BINS = 32
        /** Сколько последних мел-кадров видит embedding-модель. */
        const val EMB_WINDOW = 76
        /** Новых мел-кадров на чанк: столько же строк за раз берёт потоковая сеть. */
        const val EMB_STEP = 8
        /** Размерность эмбеддинга. */
        const val EMB_DIM = 96
        /** Кадров эмбеддингов на вход классификатора. */
        const val FEATURE_FRAMES = 16
        /** Минимум сырого аудио для mel (эталон кидает ValueError ниже 400). */
        const val MEL_MIN_SAMPLES = 400
        /**
         * Чанков тишины для прогрева: 76 мел-кадров (~10 чанков) + 16 эмбеддингов
         * по одному на чанк — первый скор на 25-м чанке (2 с).
         */
        const val WARMUP_CHUNKS = 25
    }

    private val raw = FloatCircularBuffer(16000 * 10)
    private var remainder = FloatArray(0)
    private var accumulated = 0
    /** Мел-кадров с последнего сброса (без дополнения нулями). */
    private var melSeen = 0L
    private val featureBuffer = ArrayDeque<FloatArray>()

    /**
     * Скормить PCM16-моно-16кГц. Возвращает результат классификатора, если
     * накопился полный чанк и контекст прогрет (>= 16 эмбеддингов), иначе null.
     *
     * После reset() без [primeWithSilence] первые 2 с детекции нет: контекст
     * копится только из живого звука.
     */
    fun accept(samples: ShortArray): FrameResult? {
        var x = FloatArray(samples.size) { samples[it].toFloat() }
        if (remainder.isNotEmpty()) {
            x = remainder + x
            remainder = FloatArray(0)
        }
        if (accumulated + x.size >= CHUNK_SAMPLES) {
            val rem = (accumulated + x.size) % CHUNK_SAMPLES
            if (rem != 0) {
                raw.write(x, 0, x.size - rem)
                accumulated += x.size - rem
                remainder = x.copyOfRange(x.size - rem, x.size)
            } else {
                raw.write(x, 0, x.size)
                accumulated += x.size
            }
        } else {
            raw.write(x, 0, x.size)
            accumulated += x.size
        }

        if (accumulated < CHUNK_SAMPLES || accumulated % CHUNK_SAMPLES != 0) return null

        val tail = raw.takeLast(accumulated + MEL_OVERLAP_SAMPLES)
        if (tail.size < MEL_MIN_SAMPLES) {
            accumulated = 0
            return null
        }
        val t0 = nowMs()
        val melRows = mel.compute(tail)
        val t1 = nowMs()
        melSeen += melRows.size / MEL_BINS

        val nChunks = accumulated / CHUNK_SAMPLES
        for (i in nChunks - 1 downTo 0) {
            val embedding = embedder.push(rowGroup(melRows, i))
            // Пока кадров меньше 76, сеть видит вместо них нули — такой эмбеддинг не нужен.
            if (melSeen - EMB_STEP * i >= EMB_WINDOW) featureBuffer.addLast(embedding)
        }
        val t2 = nowMs()
        while (featureBuffer.size > FEATURE_FRAMES) featureBuffer.removeFirst()
        accumulated = 0

        if (featureBuffer.size < FEATURE_FRAMES) return null
        val features = featureBuffer.toList()
        val flat = FloatArray(FEATURE_FRAMES * EMB_DIM)
        features.forEachIndexed { i, row -> row.copyInto(flat, i * EMB_DIM) }
        val s = classifier.score(flat)
        return FrameResult(s, t1 - t0, t2 - t1, nowMs() - t2, features)
    }

    /**
     * Восемь строк, отъехав на [back] групп от конца. Первый вызов даёт на 3 строки меньше
     * (звука для оверлапа ещё нет): недостающие — нули в начале, чтобы группы заканчивались
     * на границах чанков, как окна эталона.
     */
    private fun rowGroup(rows: FloatArray, back: Int): FloatArray {
        val group = FloatArray(EMB_STEP * MEL_BINS)
        val end = (rows.size - back * group.size).coerceAtLeast(0)
        val start = (end - group.size).coerceAtLeast(0)
        return rows.copyInto(group, group.size - (end - start), start, end)
    }

    /** Полный сброс контекста (рестарт движка после STT — без stale-фич). */
    fun reset() {
        raw.clear()
        remainder = FloatArray(0)
        accumulated = 0
        melSeen = 0L
        embedder.reset()
        featureBuffer.clear()
    }

    /**
     * Прогреть контекст тишиной (нули, как паддинг в обучении и scripts/wake_gate.py):
     * без этого после каждого старта движка «Омни» 2 с не слышно — после ответа,
     * включения музыки, смены наушников.
     */
    fun primeWithSilence() {
        val silence = ShortArray(CHUNK_SAMPLES)
        repeat(WARMUP_CHUNKS) { accept(silence) }
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L

    /** Кольцо float без боксинга; takeLast копирует один раз. */
    private class FloatCircularBuffer(capacity: Int) {
        private val buf = FloatArray(capacity.coerceAtLeast(1))
        private var pos = 0
        private var filled = 0

        fun write(src: FloatArray, offset: Int, length: Int) {
            var rem = length.coerceAtMost(src.size - offset).coerceAtLeast(0)
            var s = offset
            while (rem > 0) {
                val chunk = minOf(rem, buf.size - pos)
                System.arraycopy(src, s, buf, pos, chunk)
                s += chunk
                rem -= chunk
                pos = (pos + chunk) % buf.size
                filled = minOf(buf.size, filled + chunk)
            }
        }

        fun takeLast(n: Int): FloatArray {
            val count = minOf(n.coerceAtLeast(0), filled)
            val out = FloatArray(count)
            var read = (pos - filled + buf.size) % buf.size
            read = (read + (filled - count)) % buf.size
            var rem = count
            var dst = 0
            while (rem > 0) {
                val chunk = minOf(rem, buf.size - read)
                System.arraycopy(buf, read, out, dst, chunk)
                dst += chunk
                rem -= chunk
                read = (read + chunk) % buf.size
            }
            return out
        }

        fun clear() {
            pos = 0
            filled = 0
        }
    }
}
