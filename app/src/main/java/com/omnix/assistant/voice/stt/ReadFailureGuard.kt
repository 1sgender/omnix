package com.omnix.assistant.voice.stt

/**
 * Счёт неудачных чтений звука подряд. Отрицательный код AudioRecord.read (ERROR_DEAD_OBJECT,
 * ERROR_INVALID_OPERATION — микрофон забрало другое приложение, перезапустилась аудиосистема)
 * сам не проходит: раньше цикл крутил его без паузы и без предела — вечное «Слушаю» и нагрев.
 */
internal class ReadFailureGuard(private val maxFailures: Int = MAX_FAILED_READS) {

    private var failures = 0

    /** Чтение удалось — счёт сначала. */
    fun onSuccess() {
        failures = 0
    }

    /** Чтение не удалось. @return true — подряд слишком много, микрофон потерян. */
    fun onFailure(): Boolean = ++failures >= maxFailures

    companion object {
        /** ~0,5 с неудач подряд (с паузой [BACKOFF_MS]) — микрофон считается потерянным. */
        const val MAX_FAILED_READS = 25

        /** Пауза после неудачного чтения: не крутить процессор вхолостую. */
        const val BACKOFF_MS = 20L
    }
}
