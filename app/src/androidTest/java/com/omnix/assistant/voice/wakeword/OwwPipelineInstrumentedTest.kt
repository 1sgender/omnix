package com.omnix.assistant.voice.wakeword

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.omnix.assistant.voice.wakeword.oww.OpenWakeWordPipeline
import com.omnix.assistant.voice.wakeword.oww.OrtOwwSessions
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin

/**
 * Весь конвейер «Омни» на настоящих моделях из APK: потоковая сеть эмбеддингов в приложении даёт те же
 * скоры, что прежняя полная сеть. Звук — синтетическое «о-м-н-и», которое личная модель узнаёт; эталон
 * посчитан прежней сетью на компьютере: `python scripts/wake_stream_model.py --golden`.
 */
@RunWith(AndroidJUnit4::class)
class OwwPipelineInstrumentedTest {

    private val assets get() = InstrumentationRegistry.getInstrumentation().targetContext.assets
    private val config = WakeWordConfig(modelAssetPath = OwnerWakeModel.ASSET)

    @Test
    fun scoresMatchTheFullEmbeddingModel() {
        OrtOwwSessions(assets, config).use { sessions ->
            sessions.open()
            val pipeline = OpenWakeWordPipeline(sessions, sessions, sessions)
            assertArrayEquals(GOLDEN, primedScores(pipeline), TOLERANCE)
        }
    }

    /** После сброса и после закрытия с повторным открытием — ровно те же числа, без следов прошлого звука. */
    @Test
    fun resetAndReopenStartFromScratch() {
        OrtOwwSessions(assets, config).use { sessions ->
            sessions.open()
            val pipeline = OpenWakeWordPipeline(sessions, sessions, sessions)
            val first = primedScores(pipeline)
            pipeline.reset()
            assertArrayEquals(first, primedScores(pipeline), 0f)
            sessions.close()
            pipeline.reset()
            sessions.open()
            assertArrayEquals(first, primedScores(pipeline), 0f)
        }
    }

    private fun primedScores(pipeline: OpenWakeWordPipeline): FloatArray {
        pipeline.primeWithSilence()
        val sound = word()
        return FloatArray(GOLDEN.size) { i ->
            val result = pipeline.accept(sound.copyOfRange(i * CHUNK, (i + 1) * CHUNK))
            assertNotNull("no score for chunk $i", result)
            result!!.score
        }
    }

    /** Слово из 30 гармоник 150 Гц — то же считает word() в scripts/wake_stream_model.py. */
    private fun word(): ShortArray {
        val out = ShortArray(GOLDEN.size * CHUNK)
        for ((from, to) in WORD.zipWithNext()) {
            for (i in from.ms * SAMPLES_PER_MS until to.ms * SAMPLES_PER_MS) {
                val part = (i.toDouble() / SAMPLES_PER_MS - from.ms) / (to.ms - from.ms)
                val loud = from.loud + (to.loud - from.loud) * part
                val low = from.low + (to.low - from.low) * part
                val high = from.high + (to.high - from.high) * part
                var value = 0.0
                for (f in 150..4500 step 150) {
                    val gain = 1 / (1 + square((f - low) / 100)) + 0.6 / (1 + square((f - high) / 100))
                    value += gain * sin(2 * PI * f * i / 16000)
                }
                out[i] = floor(3000 * loud * value + 0.5).toInt().toShort()
            }
        }
        return out
    }

    private fun square(x: Double) = x * x

    /** Опорная точка слова: время, громкость и две форманты; между точками — линейно. */
    private class Point(val ms: Int, val loud: Double, val low: Double, val high: Double)

    private companion object {
        const val CHUNK = OpenWakeWordPipeline.CHUNK_SAMPLES
        const val SAMPLES_PER_MS = 16

        /**
         * Ядра ONNX Runtime на разных процессорах округляют по-разному. Округление в 1e-4 от каждого числа
         * мела и эмбеддинга сдвигает эти скоры до 0,008, один младший бит звука — до 0,005; настоящая ошибка
         * видна сразу: звук, съехавший на один мел-кадр, даёт 0,1, перепутанные строки или потерянное
         * состояние — около 1.
         */
        const val TOLERANCE = 0.02f

        val WORD = listOf(
            Point(400, 0.0, 450.0, 900.0), Point(430, 1.0, 450.0, 900.0),
            Point(580, 1.0, 450.0, 900.0), Point(605, 0.4, 250.0, 1100.0),
            Point(770, 0.4, 250.0, 1600.0), Point(795, 0.9, 300.0, 2300.0),
            Point(1050, 0.7, 300.0, 2300.0), Point(1110, 0.0, 300.0, 2300.0),
        )

        val GOLDEN = floatArrayOf(
            0.00000f, 0.00000f, 0.00000f, 0.00000f, 0.00000f, 0.00000f, 0.00000f, 0.00000f, 0.00000f, 0.00000f,
            0.16105f, 0.98148f, 0.84347f, 0.89116f, 0.99662f, 0.99941f, 0.99930f, 0.99599f, 0.99458f, 0.99915f,
            0.99714f, 0.99887f, 0.99412f, 0.95896f, 0.88816f, 0.61389f, 0.00036f, 0.00000f, 0.00000f, 0.00000f,
        )
    }
}
