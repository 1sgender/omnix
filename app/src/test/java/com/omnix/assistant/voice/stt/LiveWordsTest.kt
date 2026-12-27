package com.omnix.assistant.voice.stt

import com.omnix.assistant.voice.conversation.UtteranceSegmenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveWordsTest {

    private var clock = 0L
    private var readingTakesMs = 0L
    private val shown = mutableListOf<String>()
    private val quiet = mutableListOf<Int>()
    private val segmenter = UtteranceSegmenter(endSilenceMs = 2_200, floorWindowMs = 3_000)

    /** Вместо модели: текст — это длина прочитанного в десятых долях секунды. */
    private val words = LiveWords(
        scope = CoroutineScope(Dispatchers.Unconfined),
        read = { samples, _ -> (samples.size / 1_600).toString().also { clock += readingTakesMs } },
        now = { clock },
        onWords = { text, quietMs -> shown += text; quiet += quietMs }
    )

    private fun hear(ms: Int, amplitude: Int) = repeat(ms / 20) {
        clock += 20
        segmenter.accept(ShortArray(320) { i -> (if (i % 2 == 0) amplitude else -amplitude).toShort() })
        words.follow(segmenter)
    }

    @Test
    fun `words appear while the person is still talking`() {
        hear(500, 20)
        assertTrue("silence is not read", shown.isEmpty())
        hear(2_000, 6_000)
        assertTrue("read ${shown.size} times", shown.size in 4..6)
        assertEquals("each time more", shown.map { it.toInt() }.sorted(), shown.map { it.toInt() })
    }

    @Test
    fun `a slow phone reads less often`() {
        readingTakesMs = 500
        hear(500, 20)
        hear(3_000, 6_000)
        assertTrue("read ${shown.size} times", shown.size in 2..3)
    }

    @Test
    fun `after a pause the whole phrase is read once and is ready at the end`() = runBlocking {
        hear(500, 20)
        hear(1_000, 6_000)
        hear(400, 20)
        val afterPause = shown.size
        hear(1_000, 20)
        assertEquals("silence is not read again", afterPause, shown.size)
        assertEquals(shown.last(), words.whole(segmenter.spokenSamples))
        assertEquals("only the last reading is the whole phrase", quiet.indices.last, quiet.indexOfFirst { it > 0 })
        assertEquals(300, quiet.last())
    }

    /** Короткая пауза, и человек продолжает: ждать новых слов, чтобы это понять, нельзя. */
    @Test
    fun `speaking again after a pause is reported at once`() {
        hear(500, 20)
        hear(1_000, 6_000)
        hear(400, 20)
        assertTrue(quiet.last() > 0)
        val afterPause = shown.size
        hear(100, 6_000)
        assertEquals(afterPause + 1, shown.size)
        assertEquals(0, quiet.last())
        assertEquals("слова пока те же", shown[afterPause - 1], shown.last())
    }

    @Test
    fun `text read before the last words is not the whole phrase`() = runBlocking {
        hear(500, 20)
        hear(1_000, 6_000)
        hear(400, 20)
        hear(100, 6_000)
        assertNull(words.whole(segmenter.spokenSamples))
    }
}
