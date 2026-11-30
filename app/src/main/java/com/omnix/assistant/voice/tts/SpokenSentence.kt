package com.omnix.assistant.voice.tts

/**
 * Субтитр «что звучит сейчас»: предложение ответа, в котором находится позиция [offset]
 * (символ, который синтезатор начал произносить). Без этого на экране стоял весь ответ,
 * обрезанный до двух строк, и не двигался, пока голос читал дальше (отчёт владельца 2026-11-30).
 */
object SpokenSentence {

    private val END = setOf('.', '!', '?', '…', '\n', ';')

    fun at(text: String, offset: Int): String {
        if (text.isBlank()) return ""
        val pos = offset.coerceIn(0, text.length - 1)
        var start = pos
        while (start > 0 && text[start - 1] !in END) start--
        var end = pos
        while (end < text.length && text[end] !in END) end++
        if (end < text.length) end++ // знак конца предложения — в субтитр
        val sentence = text.substring(start, end).trim()
        return sentence.ifEmpty { text.trim() }
    }
}
