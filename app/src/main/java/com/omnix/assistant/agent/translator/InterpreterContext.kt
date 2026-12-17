package com.omnix.assistant.agent.translator

/**
 * Что переводчик сообщает серверу кроме самой фразы: языки и уже сказанное в разговоре.
 * Правила перевода («синхронист-дипломат») живут на сервере (source = TRANSLATE), чтобы
 * их можно было улучшать без новой версии приложения.
 */
object InterpreterContext {

    /** Сколько последних реплик разговора видит переводчик. */
    const val CONTEXT_LINES = 6

    /** Длинная реплика в контексте укорачивается: важна нить разговора, а не каждое слово. */
    private const val LINE_CHARS = 240

    /** Обычная реплика разговора. [context] — «оригинал → перевод» прошлых реплик. */
    fun utterance(sourceLang: String, targetLang: String, context: List<String>): String = buildString {
        append(languages(sourceLang, targetLang))
        val recent = context.filter { it.isNotBlank() }.takeLast(CONTEXT_LINES)
        append("\nConversation so far (for context only, do not interpret it again):\n")
        if (recent.isEmpty()) {
            append("(start of conversation)")
        } else {
            recent.forEach { append("- ").append(it.trim().take(LINE_CHARS)).append('\n') }
        }
    }.trimEnd()

    /** Кусок речи, которая ещё продолжается: переводится только новое. */
    fun fragment(sourceLang: String, targetLang: String, previous: String): String = buildString {
        append(languages(sourceLang, targetLang))
        append("\nThe speaker is still talking. Already interpreted, do not repeat it: «")
        append(previous.trim().takeLast(LINE_CHARS * 2))
        append("»\nInterpret ONLY the new piece so that it continues the interpretation naturally.")
    }

    /** Строка контекста для реплики: «[en] оригинал → [ru] перевод». */
    fun line(sourceLang: String, original: String, targetLang: String, translated: String): String =
        "[$sourceLang] ${original.trim()} → [$targetLang] ${translated.trim()}"

    /**
     * Модель иногда оборачивает перевод в кавычки, добавляет «Перевод:» или звёздочки
     * markdown: в ухо это звучит как мусор.
     */
    fun clean(raw: String): String {
        var text = raw.trim()
        LABEL.find(text)?.let { text = text.substring(it.range.last + 1).trim() }
        text = text.replace(MARKDOWN, "")
        // Только кавычки вокруг всего перевода: «"Да", — сказал он, — "конечно"» не трогаем.
        while (text.length >= 2 && text.first() in OPEN_QUOTES && text.last() in CLOSE_QUOTES &&
            text.substring(1, text.length - 1).none { it in OPEN_QUOTES || it in CLOSE_QUOTES }
        ) {
            text = text.substring(1, text.length - 1).trim()
        }
        return text
    }

    private fun languages(sourceLang: String, targetLang: String): String {
        val source = if (sourceLang == "auto") "detect it from the text" else name(sourceLang)
        return "Source language: $source. Target language: ${name(targetLang)}."
    }

    /** Английские названия: роль переводчика на сервере написана по-английски. */
    fun name(code: String): String = when (code) {
        "ru" -> "Russian"
        "en" -> "English"
        "tk" -> "Turkmen (Latin script)"
        "tr" -> "Turkish"
        "uz" -> "Uzbek (Latin script)"
        "kk" -> "Kazakh (Cyrillic script)"
        "de" -> "German"
        "zh" -> "Chinese (Simplified)"
        "ar" -> "Arabic"
        else -> code
    }

    private val LABEL = Regex(
        "^(?:перевод|translation|terjime|çeviri|tarjima|аударма|übersetzung|翻译|الترجمة)\\s*[:：]\\s*",
        RegexOption.IGNORE_CASE
    )
    private val MARKDOWN = Regex("\\*\\*|__|`")
    private val OPEN_QUOTES = setOf('"', '«', '“', '„', '\'')
    private val CLOSE_QUOTES = setOf('"', '»', '”', '“', '\'')
}
