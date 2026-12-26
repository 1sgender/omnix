package com.omnix.assistant.voice.stt

import com.omnix.assistant.voice.conversation.UtteranceSegmenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Слова на экране, пока человек говорит: модель на телефоне раз за разом читает всё сказанное.
 * Чаще, чем успевает телефон, она не читает — на слабом слова просто появляются реже.
 */
class LiveWords(
    private val scope: CoroutineScope,
    /** Второй довод — человек уже замолчал, это вся фраза. */
    private val read: suspend (samples: ShortArray, whole: Boolean) -> String?,
    private val now: () -> Long,
    private val onWords: (String) -> Unit
) {
    private var reading: Job? = null
    private var readUpTo = 0
    private var readWhole = false

    @Volatile
    private var nextAtMs = 0L

    @Volatile
    private var text: String? = null

    /** Звать после каждого кадра микрофона. */
    fun follow(segmenter: UtteranceSegmenter) {
        if (!segmenter.isCapturing || reading?.isActive == true) return
        val spoken = segmenter.spokenSamples
        // Человек замолчал: этот текст уже полный, даже если фраза ещё не закончилась.
        val whole = segmenter.quietMs >= SETTLED_MS
        if (spoken == readUpTo && (readWhole || !whole)) return
        if (!whole && now() < nextAtMs) return
        readUpTo = spoken
        readWhole = whole
        val samples = segmenter.spokenSoFar()
        reading = scope.launch {
            val startedAt = now()
            val heard = read(samples, whole)
            text = heard
            nextAtMs = now() + maxOf(STEP_MS, (now() - startedAt) * REST_SHARE)
            heard?.let(onWords)
        }
    }

    /** Текст всей фразы, если после паузы он уже прочитан и с тех пор ничего не сказали. */
    suspend fun whole(spokenSamples: Int): String? {
        reading?.join()
        return text.takeIf { readWhole && readUpTo == spokenSamples }
    }

    /** Началась новая фраза. */
    fun reset() {
        readUpTo = 0
        readWhole = false
        nextAtMs = 0L
        text = null
    }

    fun stop() {
        reading?.cancel()
    }

    private companion object {
        /** Не чаще: новое слово звучит примерно столько. */
        const val STEP_MS = 400L

        /** После чтения телефон отдыхает вдвое дольше, чем читал. */
        const val REST_SHARE = 2

        /** После такой паузы последнее слово уже договорено. */
        const val SETTLED_MS = 300
    }
}
