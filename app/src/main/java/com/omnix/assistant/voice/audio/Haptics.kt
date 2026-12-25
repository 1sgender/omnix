package com.omnix.assistant.voice.audio

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log

/** Лёгкий вибро-отклик на «Омни», отправку сообщения и переключатели. */
object Haptics {
    private const val TAG = "Haptics"
    private const val TICK_MS = 22L
    private const val TICK_AMPLITUDE = 110

    /** Короткий мягкий «тик»; ничего не делает, если нет вибромотора. */
    fun tick(context: Context) = play(context) { VibrationEffect.createOneShot(TICK_MS, TICK_AMPLITUDE) }

    /** Едва заметный щелчок под пальцем: переключатель сдвинулся, выбран другой вариант. */
    fun select(context: Context) = play(context) { VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK) }

    private fun play(context: Context, effect: () -> VibrationEffect) {
        try {
            val vibrator = context.applicationContext.getSystemService(Vibrator::class.java) ?: return
            if (!vibrator.hasVibrator()) return
            vibrator.vibrate(effect())
        } catch (e: Exception) {
            Log.w(TAG, "не удалось вибрировать", e)
        }
    }
}
