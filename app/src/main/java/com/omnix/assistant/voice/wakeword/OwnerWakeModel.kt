package com.omnix.assistant.voice.wakeword

/**
 * Личная модель «Омни» для [com.omnix.assistant.voice.wakeword.phrase.WakeEngineKind.OWNER]:
 * голова v0.4 (свёрточная), дообученная на половине прежних записей владельца и их размноженных
 * копиях (комнаты, шум, телефон). Слух тот же (melspectrogram + embedding_model).
 *
 * Порог 0.95 при 2 кадрах подряд: на компьютере новые записи владельца 72/96, прежние 238/241
 * (половина из них была в обучении), другой голос 16/16, звук комнаты 2 ложных за 20 мин.
 * Константы читает scripts/wake_gate.py — проверяется ровно то, что уходит в релиз.
 */
object OwnerWakeModel {
    const val ASSET = "wakeword/omni_v0.5_owner.onnx"
    const val THRESHOLD = 0.95f
}
