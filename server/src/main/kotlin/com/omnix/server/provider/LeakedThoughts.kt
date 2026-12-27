package com.omnix.server.provider

/**
 * Модель gpt-oss у Groq иногда печатает свои мысли прямо в ответе, вперемешку с ним и без пробелов:
 * «Чем помочь?User says "угу". We need to respond in Russian.Что бы вы хотели?» (26.12, вслух в
 * наушник). Настройки Groq, прячущие рассуждения, от этого не спасают — об этом пишут и другие.
 *
 * Мысли узнаются по началу предложения («We need to respond…», «User says…»). Ответ — то, что стоит
 * после последней из них: до неё модель примеряла черновики.
 */
internal object LeakedThoughts {

    private const val TO_REPLY =
        "respond|answer|reply|ask|prompt|say|output|produce|provide|give|keep|use|be|follow|generate|clarify|treat|continue|comply|call|check|greet|write|speak"

    private val THOUGHT = Regex(
        "(?:So |But |And |Then |Thus |Maybe |Probably )?(?:" +
            "(?:[Tt]he )?[Uu]ser(?:'s)? (?:says|said|asks|asked|wants|wrote|writes|sends|sent|repeats|repeated|greets|greeted|is|just|may|might|message|input|question|request)\\b" +
            "|(?:[Ww]e|I)(?:'ll| need| needs| should| must| can| could| have| might| may| will)(?: just| simply)?(?: to)?(?: just| simply| not)? (?:$TO_REPLY)\\b" +
            "|(?:[Nn]eed|[Mm]ust|[Ss]hould)(?: to)? (?:$TO_REPLY)\\b" +
            "|[Ll]et's (?:$TO_REPLY|craft|think|do)\\b" +
            "|(?:[Aa]ccording to|[Pp]er) (?:the )?(?:system|developer|instructions?|policy|rules|guidelines)\\b" +
            "|(?:[Tt]he )?(?:[Ss]ystem|[Dd]eveloper|[Ii]nstructions?) (?:says?|message|prompt|asks?|requires?)\\b" +
            ")"
    )

    /** Продолжение мыслей: английские слова, которых нет в туркменском, турецком и узбекском. */
    private val ENGLISH = Regex(
        "\\b(?:the|user|respond|answer|reply|should|need|instructions?|russian|turkmen|language|maybe|this|that|with|short|friendly|okay|just|would)\\b",
        RegexOption.IGNORE_CASE
    )

    private val SENTENCE_END = Regex("[.!?…]+[\"'»”)\\]]*(?=\\s|$|[\\p{Lu}\"'«“(])|\\n+")
    private val FINAL_MARK = Regex("(?:<\\|channel\\|>\\s*final\\s*<\\|message\\|>|\\bassistantfinal)")
    private val MARK = Regex("<\\|[a-z_]+\\|>")
    private val CYRILLIC = Regex("\\p{IsCyrillic}")

    private class Sentence(val text: String, val glued: Boolean) {
        val isThought = THOUGHT.matchesAt(text, 0)
        val isEnglish = isThought || (!CYRILLIC.containsMatchIn(text) && ENGLISH.containsMatchIn(text))
    }

    /** Ответ без мыслей. Пустая строка — кроме мыслей в тексте ничего не было. */
    fun strip(text: String): String {
        val visible = FINAL_MARK.findAll(text).lastOrNull()?.let { text.substring(it.range.last + 1) } ?: text
        val clean = visible.replace(MARK, "").trim()
        if ("```" in clean) return clean

        val sentences = split(clean)
        val first = sentences.indexOfFirst { it.isThought }
        if (first < 0 || !isLeak(sentences, first)) return clean

        var answer = sentences.indexOfLast { it.isThought } + 1
        val inCyrillic = sentences.drop(answer).any { CYRILLIC.containsMatchIn(it.text) }
        while (answer < sentences.size && (sentences[answer].isEnglish || (inCyrillic && !CYRILLIC.containsMatchIn(sentences[answer].text)))) answer++
        return join(sentences.drop(answer)).ifBlank { join(sentences.take(first)) }
    }

    /**
     * «We need to use…» бывает и в обычном английском ответе, поэтому одной такой фразы мало: мысли
     * либо слиплись с соседним предложением, либо стоят рядом с ответом на другом языке.
     */
    private fun isLeak(sentences: List<Sentence>, first: Int): Boolean {
        val glued = sentences.indices.any { i ->
            sentences[i].glued && (sentences[i].isThought || sentences.getOrNull(i - 1)?.isThought == true)
        }
        val otherLanguage = sentences.any { !it.isEnglish }
        return glued || otherLanguage && (first == 0 || sentences.count { it.isThought } > 1)
    }

    private fun split(text: String): List<Sentence> {
        val out = ArrayList<Sentence>()
        var from = 0
        fun add(to: Int) {
            val raw = text.substring(from, to)
            if (raw.isNotBlank()) out += Sentence(raw.trim(), glued = from > 0 && !raw.first().isWhitespace() && !text[from - 1].isWhitespace())
            from = to
        }
        SENTENCE_END.findAll(text).forEach { add(it.range.last + 1) }
        add(text.length)
        return out
    }

    private fun join(sentences: List<Sentence>): String = sentences.joinToString(" ") { it.text }
}
