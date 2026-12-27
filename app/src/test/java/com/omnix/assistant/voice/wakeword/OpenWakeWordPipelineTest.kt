package com.omnix.assistant.voice.wakeword.oww

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * W03/W04: стриминговый пайплайн на фейковых сессиях.
 *
 * Фейки проверяют ТЕНЗОРНЫЙ КОНТРАКТ (шейпы из живого прогона ONNX на реальных моделях) и порядок
 * строк в потоковой сети, а не качество детекции: mel [1, N] -> [T, 32]; emb — по 8 новых строк
 * подряд -> [96]; clf [16, 96] -> скор.
 */
class OpenWakeWordPipelineTest {

    /**
     * mel-фейк: строк столько же, сколько даёт настоящий (первые 1280 сэмплов — 5, с оверлапом —
     * 8 на чанк); в каждой строке её сквозной номер с единицы, чтобы отличать от нулей дополнения.
     */
    private class FakeMel : MelComputer {
        val inputSizes = mutableListOf<Int>()
        var calls = 0
        private var rows = 0
        override fun compute(samples: FloatArray): FloatArray {
            inputSizes += samples.size
            calls++
            val count = (samples.size - 480) / 160
            val first = rows + 1
            rows += count
            return FloatArray(count * 32) { (first + it / 32).toFloat() }
        }
    }

    /** emb-фейк: запоминает номера строк каждой группы; эмбеддинг заполнен номером вызова. */
    private class FakeEmb : EmbeddingComputer {
        val groups = mutableListOf<List<Int>>()
        var resets = 0
        val calls get() = groups.size
        override fun push(rows: FloatArray): FloatArray {
            assertEquals(8 * 32, rows.size)
            for (i in rows.indices) assertEquals(rows[i - i % 32], rows[i], 0f)
            groups += List(8) { rows[it * 32].toInt() }
            return FloatArray(96) { groups.size.toFloat() }
        }

        override fun reset() {
            resets++
        }
    }

    private class FakeClf(val fixedScore: Float = 0.42f) : WakeClassifier {
        val inputs = mutableListOf<FloatArray>()
        val calls get() = inputs.size
        override fun score(features: FloatArray): Float {
            inputs += features
            return fixedScore
        }
    }

    private fun chunk(n: Int = OpenWakeWordPipeline.CHUNK_SAMPLES, value: Short = 100): ShortArray =
        ShortArray(n) { value }

    /** Номера вызовов сети, чьи эмбеддинги попали в окно классификатора. */
    private fun pushesIn(result: OpenWakeWordPipeline.FrameResult?): List<Int> =
        result!!.features!!.map { it[0].toInt() }

    @Test
    fun `первый чанк без контекста не детектит`() {
        val pipeline = OpenWakeWordPipeline(FakeMel(), FakeEmb(), FakeClf())
        assertNull(pipeline.accept(chunk()))
    }

    @Test
    fun `после прогрева классификатор получает 16 последних эмбеддингов подряд`() {
        val emb = FakeEmb()
        val clf = FakeClf()
        val pipeline = OpenWakeWordPipeline(FakeMel(), emb, clf)
        var last: OpenWakeWordPipeline.FrameResult? = null
        repeat(30) { last = pipeline.accept(chunk()) }
        assertNotNull(last)
        assertEquals(0.42f, last!!.score, 0f)
        assertEquals(30, emb.calls)
        assertTrue(clf.inputs.all { it.size == 16 * 96 })
        assertEquals((15..30).toList(), pushesIn(last))
        assertArrayEquals(FloatArray(16 * 96) { (15 + it / 96).toFloat() }, clf.inputs.last(), 0f)
    }

    @Test
    fun `окно признаков результата не меняют следующие кадры`() {
        val pipeline = OpenWakeWordPipeline(FakeMel(), FakeEmb(), FakeClf())
        repeat(29) { pipeline.accept(chunk()) }
        val kept = pipeline.accept(chunk())
        repeat(5) { pipeline.accept(chunk()) }
        assertEquals((15..30).toList(), pushesIn(kept))
    }

    @Test
    fun `mel получает хвост с оверлапом 480 сэмплов`() {
        val mel = FakeMel()
        val pipeline = OpenWakeWordPipeline(mel, FakeEmb(), FakeClf())
        pipeline.accept(chunk())
        pipeline.accept(chunk())
        // Первый вызов: истории нет — только 1280. Второй: 1280 + 480 оверлапа.
        assertEquals(listOf(1280, 1760), mel.inputSizes)
    }

    @Test
    fun `первая группа строк дополнена нулями в начале, дальше строки идут подряд`() {
        val emb = FakeEmb()
        val pipeline = OpenWakeWordPipeline(FakeMel(), emb, FakeClf())
        repeat(3) { pipeline.accept(chunk()) }
        assertEquals(
            listOf(listOf(0, 0, 0, 1, 2, 3, 4, 5), (6..13).toList(), (14..21).toList()),
            emb.groups
        )
    }

    @Test
    fun `частичные чанки накапливаются до 1280`() {
        val mel = FakeMel()
        val pipeline = OpenWakeWordPipeline(mel, FakeEmb(), FakeClf())
        assertNull(pipeline.accept(chunk(640)))
        assertEquals(0, mel.calls)
        pipeline.accept(chunk(640))
        assertEquals(1, mel.calls)
    }

    @Test
    fun `двойной чанк за один вызов даёт два эмбеддинга`() {
        val mel = FakeMel()
        val emb = FakeEmb()
        val pipeline = OpenWakeWordPipeline(mel, emb, FakeClf())
        repeat(30) { pipeline.accept(chunk()) }
        val melBefore = mel.calls
        val embBefore = emb.calls
        pipeline.accept(chunk(2560))
        assertEquals(1, mel.calls - melBefore)
        assertEquals(2560 + 480, mel.inputSizes.last())
        assertEquals(2, emb.calls - embBefore)
    }

    @Test
    fun `несколько чанков за вызов дают сети те же группы строк, что по одному`() {
        val single = FakeEmb()
        val several = FakeEmb()
        val one = OpenWakeWordPipeline(FakeMel(), single, FakeClf())
        val many = OpenWakeWordPipeline(FakeMel(), several, FakeClf())
        var expected: OpenWakeWordPipeline.FrameResult? = null
        repeat(30) { expected = one.accept(chunk()) }
        // Первый вызов сразу тремя чанками: 21 строка вместо 24, нули — только в самом начале.
        var actual: OpenWakeWordPipeline.FrameResult? = null
        for (n in listOf(3, 1, 12, 2, 12)) actual = many.accept(chunk(n * 1280))
        assertEquals(single.groups, several.groups)
        assertEquals(pushesIn(expected), pushesIn(actual))
    }

    @Test
    fun `эмбеддинг идёт в окно признаков, только когда прошло 76 настоящих строк`() {
        val clf = FakeClf()
        val pipeline = OpenWakeWordPipeline(FakeMel(), FakeEmb(), clf)
        // 9 чанков — 69 строк, 10 — 77: первый годный эмбеддинг — десятый, шестнадцатый — 25-й.
        repeat(24) { assertNull(pipeline.accept(chunk())) }
        assertEquals(0, clf.calls)
        assertEquals((10..25).toList(), pushesIn(pipeline.accept(chunk())))
    }

    @Test
    fun `порог 76 строк действует и внутри одного большого вызова`() {
        val pipeline = OpenWakeWordPipeline(FakeMel(), FakeEmb(), FakeClf())
        assertNull(pipeline.accept(chunk(24 * 1280)))
        assertEquals((10..25).toList(), pushesIn(pipeline.accept(chunk())))
        pipeline.reset()
        assertEquals((35..50).toList(), pushesIn(pipeline.accept(chunk(25 * 1280))))
    }

    @Test
    fun `некратный хвост переносится на следующий вызов`() {
        val mel = FakeMel()
        val pipeline = OpenWakeWordPipeline(mel, FakeEmb(), FakeClf())
        pipeline.accept(chunk(2000))
        assertEquals(1, mel.calls)
        assertEquals(1280, mel.inputSizes.last())
        // Остаток 720 + 560 = 1280 — второй полный чанк.
        pipeline.accept(chunk(560))
        assertEquals(2, mel.calls)
    }

    @Test
    fun `reset чистит контекст и возвращает холодный старт`() {
        val clf = FakeClf()
        val pipeline = OpenWakeWordPipeline(FakeMel(), FakeEmb(), clf)
        repeat(30) { pipeline.accept(chunk()) }
        assertTrue(clf.calls > 0)
        pipeline.reset()
        val callsAfterWarm = clf.calls
        // Сразу после reset контекста нет — классификатор молчит.
        assertNull(pipeline.accept(chunk()))
        assertEquals(callsAfterWarm, clf.calls)
    }

    @Test
    fun `reset сбрасывает состояние сети и заново отсчитывает 76 строк`() {
        val mel = FakeMel()
        val emb = FakeEmb()
        val pipeline = OpenWakeWordPipeline(mel, emb, FakeClf())
        repeat(30) { pipeline.accept(chunk()) }
        assertEquals(0, emb.resets)
        pipeline.reset()
        assertEquals(1, emb.resets)
        repeat(24) { assertNull(pipeline.accept(chunk())) }
        // Поток начат заново: mel снова без оверлапа, первая группа снова с нулями в начале.
        assertEquals(1280, mel.inputSizes[30])
        assertEquals(listOf(0, 0, 0), emb.groups[30].take(3))
        assertEquals((40..55).toList(), pushesIn(pipeline.accept(chunk())))
    }

    @Test
    fun `прогрев тишиной даёт скор на первом же живом чанке после reset`() {
        val mel = FakeMel()
        val pipeline = OpenWakeWordPipeline(mel, FakeEmb(), FakeClf())
        repeat(30) { pipeline.accept(chunk()) }
        pipeline.reset()
        pipeline.primeWithSilence()
        assertEquals(30 + OpenWakeWordPipeline.WARMUP_CHUNKS, mel.calls)
        assertNotNull(pipeline.accept(chunk()))
    }

    @Test
    fun `задержки стадий неотрицательны`() {
        val pipeline = OpenWakeWordPipeline(FakeMel(), FakeEmb(), FakeClf())
        var last: OpenWakeWordPipeline.FrameResult? = null
        repeat(30) { last = pipeline.accept(chunk()) }
        assertNotNull(last)
        assertTrue(last!!.melMs >= 0)
        assertTrue(last!!.embMs >= 0)
        assertTrue(last!!.clfMs >= 0)
    }
}
