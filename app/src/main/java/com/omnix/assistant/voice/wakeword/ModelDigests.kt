package com.omnix.assistant.voice.wakeword

import java.security.MessageDigest

/**
 * Пининг wake-word моделей по sha256 (owner review 2026-09-26, п.7).
 *
 * `SHA256SUMS` в assets — это контроль БUILDA (его можно подменить вместе с
 * моделями). Настоящий пин — в КОДЕ: при подмене/повреждении ONNX-файла
 * движок падает с явной [WakeWordEngineError.ModelCorrupted], а не тихо
 * грузит «что попало». Дайджесты совпадают с `assets/wakeword/SHA256SUMS`
 * (тест ModelDigestsTest держит оба списка синхронными).
 *
 * Чистый Kotlin — покрыт JVM-тестами.
 */
object ModelDigests {

    /** Ожидаемые sha256 ассетов wake word (состояние main на 2026-12-26). */
    val EXPECTED: Map<String, String> = mapOf(
        "wakeword/omni_v0.5_owner.onnx" to "d332b1d3dca8329e74ba38a6ca5a0cf3a7c8357a52b6d341a9d97742cec2bf44",
        "wakeword/omni_v0.2fp.onnx" to "319d99d8dec37246d6beb26e9376b3d6809705f6744e397562cf82f84186e239",
        "wakeword/melspectrogram.onnx" to "ba2b0e0f8b7b875369a2c89cb13360ff53bac436f2895cced9f479fa65eb176f",
        "wakeword/embedding_stream.onnx" to "89d39fd0376b7c531e1ac53d6323101484c3b14249f7ed256d61043be7153003",
    )

    /** Ожидаемый дайджест для пути или null, если модель не зафиксирована (не пиновать). */
    fun expectedFor(assetPath: String): String? = EXPECTED[assetPath]

    /** sha256 в lowercase-гексе. Пустой массив -> дайджест пустой строки
     * (детерминированно), не исключение. */
    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                append(HEX[v ushr 4])
                append(HEX[v and 0x0F])
            }
        }
    }

    /**
     * Проверка ассета: true = совпадает, false = дайджест расстроен, null =
     * модель не зафиксирована (проверка не требуется).
     */
    fun verify(assetPath: String, bytes: ByteArray): Boolean? {
        val expected = expectedFor(assetPath) ?: return null
        return sha256Hex(bytes).equals(expected, ignoreCase = true)
    }

    private const val HEX = "0123456789abcdef"
}
