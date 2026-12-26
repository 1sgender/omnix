package com.omnix.assistant.voice.wakeword

import com.omnix.assistant.data.preferences.DEFAULT_WAKE_WORD_THRESHOLD

/**
 * Личная модель «Омни» для [com.omnix.assistant.voice.wakeword.phrase.WakeEngineKind.OWNER]:
 * голова v0.4 (свёрточная), дообученная на половине прежних записей владельца и их размноженных
 * копиях (комнаты, шум, телефон). Слух тот же (melspectrogram + embedding_stream).
 *
 * Порог 0.95 при 2 кадрах подряд: на компьютере новые записи владельца 72/96, прежние 238/241
 * (половина из них была в обучении), другой голос 16/16, звук комнаты 2 ложных за 20 мин.
 * Константы читает scripts/wake_gate.py — проверяется ровно то, что уходит в релиз.
 */
object OwnerWakeModel {
    const val ASSET = "wakeword/omni_v0.5_owner.onnx"
    const val THRESHOLD = 0.95f

    /** Насколько ползунок «Чувствительность» сдвигает порог: весь его ход — от 0.8 до 0.98. */
    private const val USER_SPAN = 0.2f
    private const val MIN_OWNER = 0.8f
    private const val MAX_OWNER = 0.99f

    /**
     * Порог личной модели с учётом ползунка «Чувствительность» (порог из настроек 0.05..0.95).
     * Ползунок не тронут (порог по умолчанию) — ровно [THRESHOLD], проверенный wake_gate.py;
     * чувствительнее — ниже, но не ниже 0.8; строже — выше, но не выше 0.99.
     */
    fun threshold(userThreshold: Float): Float =
        (THRESHOLD + (userThreshold - DEFAULT_WAKE_WORD_THRESHOLD) * USER_SPAN).coerceIn(MIN_OWNER, MAX_OWNER)
}
