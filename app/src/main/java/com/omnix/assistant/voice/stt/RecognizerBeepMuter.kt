package com.omnix.assistant.voice.stt

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.omnix.assistant.voice.audio.SoftChime

/**
 * Убирает бип распознавателя Google в начале и в конце прослушивания (просьба владельца 2026-11-30).
 * Отключить его настройкой нельзя, поэтому на время сигнала приглушаем потоки, которыми он играет
 * (музыка, уведомления, система), и обязательно возвращаем их: по событию распознавателя или, если
 * события не было, по таймеру [MAX_MUTE_MS]. Потоки, которые человек сам выключил, не трогаем.
 */
class RecognizerBeepMuter(context: Context) {

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val main = Handler(Looper.getMainLooper())
    private val muted = mutableSetOf<Int>()

    /** Когда звук вернётся (uptimeMillis). */
    private var unmuteAtMs = 0L
    private val unmuteNow = Runnable { unmute() }
    private val muteMusicLater = Runnable { audio?.let { muteStream(it, AudioManager.STREAM_MUSIC) } }

    /** Через сколько вернётся музыка: свой сигнал OMNIX звучит на её громкости и раньше не слышен. */
    @Synchronized
    fun musicBackInMs(): Long =
        if (AudioManager.STREAM_MUSIC in muted) (unmuteAtMs - SystemClock.uptimeMillis()).coerceAtLeast(0L) else 0L

    /** Приглушить на время бипа; вернётся само не позже чем через [MAX_MUTE_MS]. */
    @Synchronized
    fun mute(includeMusic: Boolean = true) {
        val am = audio ?: return
        // Свой сигнал OMNIX («слушаю») играет на громкости медиа: её глушим только после него.
        val chimeLeft = SoftChime.leftMs()
        main.removeCallbacks(muteMusicLater)
        if (chimeLeft > 0 && includeMusic) main.postDelayed(muteMusicLater, chimeLeft)
        for (stream in STREAMS) {
            if (stream == AudioManager.STREAM_MUSIC && (chimeLeft > 0 || !includeMusic)) continue
            muteStream(am, stream)
        }
        unmuteAfter(MAX_MUTE_MS + chimeLeft)
    }

    @Synchronized
    private fun muteStream(am: AudioManager, stream: Int) {
        if (stream in muted) return
        val alreadyMuted = runCatching { am.isStreamMute(stream) }.getOrDefault(true)
        if (alreadyMuted) return
        try {
            am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
            muted += stream
        } catch (e: SecurityException) {
            // «Не беспокоить» без доступа к политике: этот поток не трогаем.
            Log.d(TAG, "cannot mute stream $stream: ${e.javaClass.simpleName}")
        }
    }

    /** Вернуть звук через [delayMs] (бип короткий, но играет уже после события распознавателя). */
    @Synchronized
    fun unmuteAfter(delayMs: Long) {
        unmuteAtMs = SystemClock.uptimeMillis() + delayMs
        main.removeCallbacks(unmuteNow)
        main.postDelayed(unmuteNow, delayMs)
    }

    @Synchronized
    fun unmute() {
        main.removeCallbacks(unmuteNow)
        main.removeCallbacks(muteMusicLater)
        val am = audio ?: return
        for (stream in muted) {
            runCatching { am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0) }
        }
        muted.clear()
    }

    companion object {
        private const val TAG = "BeepMuter"
        private val STREAMS = intArrayOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)

        /** Дольше бип не звучит: звук вернётся, даже если распознаватель молчит. */
        const val MAX_MUTE_MS = 2_500L

        /** Сколько ещё держать тишину после события: бип играет сразу после него. */
        const val AFTER_EVENT_MS = 450L
    }
}
