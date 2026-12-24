package com.omnix.assistant.agent.memory.v2.recall

/** Одна реплика из истории чата: что и когда сказал человек или ответил OMNIX. */
data class SaidTurn(
    val id: Long,
    val conversationId: Long,
    val atMs: Long,
    val text: String,
    val byUser: Boolean = true
)

/** Кусок реплики, который можно найти и процитировать отдельно: одно-два предложения. */
data class SaidSegment(val turn: SaidTurn, val index: Int, val text: String)

/** Делит реплики на куски: длинная не должна занимать весь контекст ради одной строки. */
object SaidSplitter {
    private val SENTENCE_END = Regex("(?<=[.!?…;])\\s+|\\n+")
    private const val MIN_CHARS = 60
    private const val MAX_CHARS = 320

    fun split(turn: SaidTurn): List<SaidSegment> {
        val pieces = ArrayList<String>()
        val current = StringBuilder()
        for (sentence in turn.text.split(SENTENCE_END).map { it.trim() }.filter { it.isNotEmpty() }) {
            for (part in sentence.chunked(MAX_CHARS)) {
                val full = current.length + part.length + 1 > MAX_CHARS
                if (current.isNotEmpty() && (full || current.length >= MIN_CHARS)) {
                    pieces += current.toString()
                    current.clear()
                }
                if (current.isNotEmpty()) current.append(' ')
                current.append(part)
            }
        }
        if (current.isNotEmpty()) pieces += current.toString()
        return pieces.mapIndexed { i, text -> SaidSegment(turn, i, text) }
    }
}
