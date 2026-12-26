package com.omnix.assistant.voice.conversation

import kotlinx.coroutines.channels.ReceiveChannel

/**
 * Очередь фраз переводчика. Пока все места заняты, собеседник говорит дальше; накопившееся уходит
 * одним запросом, а не по одному на каждую фразу: при речи без пауз переводчик упирался в минутный
 * предел сервера на 40-й секунде и дальше не переводил ничего (S24, 26.12).
 *
 * Короткая фраза ([shortSamples]) всегда идёт отдельно: это может быть «стоп».
 */
internal class WaitingPhrases(
    private val phrases: ReceiveChannel<ShortArray>,
    private val maxSamples: Int,
    private val shortSamples: Int
) {
    /** Уже взята из очереди, но к прошлому запросу не подошла. */
    private var held: ShortArray? = null

    /** Следующая фраза, с [join] — вместе с теми, что ждут за ней. null — разговор закончен. */
    suspend fun next(join: Boolean): ShortArray? {
        val first = held ?: phrases.receiveCatching().getOrNull() ?: return null
        held = null
        if (!join || first.size <= shortSamples) return first
        val parts = mutableListOf(first)
        var total = first.size
        while (true) {
            val following = phrases.tryReceive().getOrNull() ?: break
            if (following.size <= shortSamples || total + following.size > maxSamples) {
                held = following
                break
            }
            parts += following
            total += following.size
        }
        if (parts.size == 1) return first
        val joined = ShortArray(total)
        var at = 0
        for (part in parts) {
            part.copyInto(joined, at)
            at += part.size
        }
        return joined
    }
}
