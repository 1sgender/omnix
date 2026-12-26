package com.omnix.assistant.voice.conversation

import android.os.SystemClock
import com.omnix.assistant.agent.translator.LiveInterpretCommand
import com.omnix.assistant.voice.live.DualMicMixer

/**
 * «Стоп» владельца, когда слушают оба микрофона. Из сведённого звука его голос вырезан
 * ([DualMicMixer]), и команда до распознавания не доходила. Здесь его короткие фразы берутся
 * прямо из наушника, до приглушения.
 */
internal class OwnerStop(private val now: () -> Long = SystemClock::elapsedRealtime) {

    private val segmenter = UtteranceSegmenter(SAMPLE_RATE, endSilenceMs = END_SILENCE_MS, maxUtteranceMs = MAX_UTTERANCE_MS)
    private var heard = 0
    private var owners = 0

    @Volatile
    private var echoUntil = 0L

    /** Собеседник сказал «стоп», и перевод звучит в наушнике: его микрофон услышит не команду. */
    fun translationStarts(text: String) {
        if (LiveInterpretCommand.isStop(text)) echoUntil = Long.MAX_VALUE
    }

    fun translationEnds() {
        if (echoUntil == Long.MAX_VALUE) echoUntil = now() + ECHO_TAIL_MS
    }

    /** [owner] — в этом кадре говорит владелец. Возвращает его фразу, если она похожа на команду длиной. */
    fun accept(earbud: ShortArray, owner: Boolean): ShortArray? {
        if (!segmenter.isCapturing) {
            heard = 0
            owners = 0
        }
        if (DualMicMixer.levelDb(earbud) > DualMicMixer.DEFAULT_MIN_LEVEL_DB) {
            heard++
            if (owner) owners++
        }
        val phrase = segmenter.accept(earbud) ?: return null
        return phrase.takeIf { it.size <= SAMPLE_RATE * MAX_SECONDS && owners * 2 >= heard && now() >= echoUntil }
    }

    companion object {
        /** Длиннее «стоп» и «хватит» не бывают. */
        const val MAX_SECONDS = 2
        private const val SAMPLE_RATE = 16_000
        private const val END_SILENCE_MS = 500
        private const val MAX_UTTERANCE_MS = 3_000

        /** Фраза закрывается через полсекунды тишины, и звук приходит из наушника с задержкой. */
        private const val ECHO_TAIL_MS = 1_500L
    }
}
