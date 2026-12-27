package com.omnix.assistant.voice.tts

import com.omnix.assistant.core.locale.AppLanguage
import com.omnix.assistant.core.locale.SpeechLanguage

/** Кусок фразы, который целиком читает один голос. */
internal data class VoiceSegment(val text: String, val language: AppLanguage)

/**
 * Делит фразу по голосам: «Мама в Telegram: «Nirede sen?». Ответить?» — рамку читает
 * русский голос, а само сообщение — туркменский (просьба владельца 22.12: туркменские
 * сообщения на туркменском). Своим голосом читается только цитата в «ёлочках», язык
 * которой ясен; остальное — голосом языка всей фразы, как раньше.
 */
internal object VoiceSegments {

    private const val OPEN = '«'
    private const val CLOSE = '»'

    fun split(text: String, app: AppLanguage = AppLanguage.current()): List<VoiceSegment> {
        val quotes = quotes(text)
        val whole = SpeechLanguage.voiceLanguageFor(text, app)
        if (quotes.isEmpty()) return listOf(VoiceSegment(text, whole))

        val frameText = buildString {
            var from = 0
            for (q in quotes) {
                append(text, from, q.first).append(' ')
                from = q.last + 1
            }
            append(text, from, text.length)
        }
        val frame = if (frameText.any { it.isLetter() }) SpeechLanguage.voiceLanguageFor(frameText, app) else whole
        val foreign = quotes.mapNotNull { q ->
            SpeechLanguage.certainLanguage(text.substring(q.first + 1, q.last))?.takeIf { it != frame }?.let { q to it }
        }
        if (foreign.isEmpty()) return listOf(VoiceSegment(text, frame))

        val result = ArrayList<VoiceSegment>()
        var from = 0
        for ((q, language) in foreign) {
            result.addSpoken(text.substring(from, q.first), frame)
            result.addSpoken(text.substring(q.first + 1, q.last), language)
            from = q.last + 1
        }
        result.addSpoken(text.substring(from), frame)
        return result
    }

    /**
     * Куски очередной фразы ответа. Ответ звучит по предложению, и короткое без особых букв
     * («Size kömek ederin.») уходило другому голосу посреди туркменского ответа. Неясное
     * предложение читает тот же голос, что и ответ до него ([answer]); null — ответ начинается.
     */
    fun next(text: String, answer: AppLanguage?, app: AppLanguage = AppLanguage.current()): List<VoiceSegment> =
        split(text, answer ?: app)

    /** Промежутки между цитатами («». », « ») голосу отдавать нечего. */
    private fun MutableList<VoiceSegment>.addSpoken(raw: String, language: AppLanguage) {
        val text = raw.trim().trimStart('.', ',', ';', ' ')
        if (text.any { it.isLetterOrDigit() }) add(VoiceSegment(text, language))
    }

    /** Цитаты «…» вместе со скобками; вложенные считаются частью внешней, незакрытая не цитата. */
    private fun quotes(text: String): List<IntRange> {
        val result = ArrayList<IntRange>()
        var start = -1
        var depth = 0
        text.forEachIndexed { i, c ->
            when (c) {
                OPEN -> if (depth++ == 0) start = i
                CLOSE -> if (depth > 0 && --depth == 0) result += start..i
            }
        }
        return result
    }
}
