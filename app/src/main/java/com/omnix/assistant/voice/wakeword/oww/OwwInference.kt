package com.omnix.assistant.voice.wakeword.oww

/**
 * Три стадии openWakeWord как интерфейсы (§3 ТЗ).
 *
 * Тензорный контракт проверен живым прогоном через ONNX Runtime
 * на реальных моделях (см. docs/WAKEWORD_NEURAL.md):
 * - mel: float32 [1, N] (значения в диапазоне int16!) -> [T, 32] после /10+2;
 * - embedding (потоковая): float32 [1, 8, 32, 1] и состояние -> [1, 96] и новое состояние;
 * - classifier: float32 [1, 16, 96] -> скор [0, 1].
 *
 * Матрицы ходят плоскими массивами, строка за строкой: массив массивов на каждые
 * 80 мс — это тысячи мелких объектов для сборщика мусора.
 *
 * ВАЖНО: вход mel — int16-range, как в эталонном openwakeword/utils.py
 * (там ValueError на не-int16). Нормализация /32768 из сторонних
 * Android-портов НЕ применяется — это их отклонение от эталона.
 */
interface MelComputer {
    /**
     * @param samples PCM в int16-диапазоне как float32, моно 16 кГц, >= 400 сэмплов.
     * @return мел-спектрограмма [кадры * 32] после трансформы x/10+2.
     */
    fun compute(samples: FloatArray): FloatArray
}

/** Потоковая сеть: помнит прошлые кадры сама, поэтому получает только новые и строго по порядку. */
interface EmbeddingComputer {
    /**
     * @param rows следующие 8 мел-кадров [8 * 32].
     * @return эмбеддинг [96] по последним 76 кадрам; пока их прошло меньше — значение неполное.
     */
    fun push(rows: FloatArray): FloatArray

    /** Забыть прошлые кадры: следующий [push] начинает поток заново. */
    fun reset()
}

interface WakeClassifier {
    /**
     * @param features последние 16 эмбеддингов подряд [16 * 96].
     * @return сырой скор классификатора.
     */
    fun score(features: FloatArray): Float
}
