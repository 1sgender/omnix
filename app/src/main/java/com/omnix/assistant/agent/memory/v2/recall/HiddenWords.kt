package com.omnix.assistant.agent.memory.v2.recall

/** Убирает скрытые слова из реплик — до поиска, до истории для модели и до облака. */
class HiddenWords(spans: List<HiddenSpan>) {
    private val active = spans.filter { it.active && it.kind != RequestKind.RELEASE }
    private val quotes = HashMap<String, Quote>()
    private val byTurn: Map<Long, List<HiddenSpan>> = active.groupBy { it.turnId }

    /** Те же слова могли прозвучать ещё раз — в ответе OMNIX или в другой реплике до просьбы. */
    private val echoes: List<HiddenSpan> = active.filter { !it.whole && it.turnId != it.requestTurnId && telling(it.quote) }.distinctBy { it.quote }

    val isEmpty: Boolean get() = active.isEmpty()

    /** Реплика без скрытого или null, если скрыта целиком. */
    fun visible(turn: SaidTurn): String? {
        val hidden = byTurn[turn.id].orEmpty()
        if (hidden.any { it.whole }) return null
        val quotes = hidden.map { it.quote } + echoes.filter { turn.id <= it.requestTurnId || !turn.byUser }.map { it.quote }
        if (quotes.isEmpty()) return turn.text
        var result = turn.text
        for (quote in quotes.sortedByDescending { it.length }) result = this.quotes.getOrPut(quote) { Quote(quote) }.cut(result)
        if (result == turn.text) return result
        return result.takeIf { rest -> rest.replace(GAP, "").any { it.isLetterOrDigit() } }
    }

    /** Ответ OMNIX на скрытую реплику пересказывает её — он уходит вместе с ней. */
    fun visible(turns: List<SaidTurn>): List<SaidTurn> {
        if (isEmpty) return turns
        val reading = Reading()
        return turns.mapNotNull { reading.next(it) }
    }

    /** Чтение истории по порядку: помнит, была ли последняя реплика человека скрыта целиком. */
    inner class Reading {
        private var answersHidden = false

        fun next(turn: SaidTurn): SaidTurn? {
            if (isEmpty) return turn
            val text = visible(turn)
            if (turn.byUser) answersHidden = text == null
            if (text == null || (!turn.byUser && answersHidden)) return null
            return if (text === turn.text) turn else turn.copy(text = text)
        }
    }

    /** Скрытые слова, готовые к поиску: в длинной истории их ищут тысячи раз. */
    private class Quote(quote: String) {
        private val pattern = pattern(quote)
        private val firstWord = quote.trim().split(SPACES).first()

        fun cut(text: String): String =
            if (pattern == null || !text.contains(firstWord, ignoreCase = true)) text else text.replace(pattern, GAP_LITERAL)
    }

    companion object {
        /** Что видит модель на месте скрытого. */
        const val GAP = "[…]"
        private val SPACES = Regex("\\s+")

        /** Короткое слово («да», «full-time») встречается где угодно — по всей истории его не вырезаем. */
        private fun telling(quote: String): Boolean = quote.any { it.isDigit() } || quote.trim().split(SPACES).size >= TELLING_WORDS
        private const val TELLING_WORDS = 3

        /** Где в тексте эти слова: пробелы и регистр не важны. */
        fun find(text: String, quote: String): IntRange? = pattern(quote)?.find(text)?.range

        private val GAP_LITERAL = Regex.escapeReplacement(GAP)

        private fun pattern(quote: String): Regex? {
            val words = quote.trim().split(SPACES).filter { it.isNotEmpty() }.map { Regex.escape(it) }
            return when (words.size) {
                0 -> null
                1 -> Regex("(?<![\\p{L}\\p{N}])${words.first()}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
                else -> Regex(words.joinToString("\\s+"), RegexOption.IGNORE_CASE)
            }
        }
    }
}
