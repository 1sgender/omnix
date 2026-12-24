package com.omnix.assistant.agent.memory.v2.recall

import com.omnix.assistant.agent.memory.v2.MemoryText

/**
 * Где ещё сказано то же самое: «забудь адрес» закрывает адрес во всех репликах, а не только в той,
 * которую назвал ИИ. Порядок слов и окончания не важны, числа должны совпасть все.
 */
object SameWords {
    /** «18 000», «18,000», «8:30» — одно число, а не два. */
    private val TOKEN = Regex("\\p{N}+(?:[.,:]\\p{N}+|[ \\u00A0]\\p{N}{3}(?!\\p{N}))*\\p{L}*|[\\p{L}\\p{N}]+")
    private val INSIDE_NUMBER = Regex("[ \\u00A0.,:]")
    private val SENTENCE_END = Regex("[.!?…;](?=\\s)|\\n")

    /** @param opens слово начинает новое предложение. */
    private class Word(val range: IntRange, val stem: String?, val opens: Boolean)

    /** Куски [text], где сказано [value]. */
    fun find(text: String, value: String): List<String> {
        val need = TOKEN.findAll(value).mapNotNull { stem(it.value) }.toSet()
        if (need.isEmpty()) return emptyList()
        val numbers = need.filterTo(HashSet()) { stem -> stem.any { it.isDigit() } }
        val enough = if (need.size <= 2) need.size else Math.ceil(need.size * if (numbers.any { it.length >= RARE_NUMBER }) ENOUGH_WITH_NUMBER else ENOUGH).toInt()
        var last = 0
        val words = TOKEN.findAll(text).map { m ->
            val opens = SENTENCE_END.containsMatchIn(text.substring(last, m.range.first))
            last = m.range.last + 1
            Word(m.range, stem(m.value)?.takeIf { it in need }, opens)
        }.toList()
        val gap = if (need.size <= 2) CLOSE_PAIR else CLOSE
        val longest = TOKEN.findAll(value).count() * 2 + 2
        val result = ArrayList<String>()
        var from = 0
        while (from < words.size) {
            val end = if (words[from].stem == null) null else shortestEnd(words, from, minOf(words.size, from + longest), gap) { have -> have.size >= enough && have.containsAll(numbers) }
            if (end == null) {
                from++
                continue
            }
            result += text.substring(words[from].range.first, words[end].range.last + 1)
            from = end + 1
        }
        return result.distinct()
    }

    /** «8 лет»: одиночная цифра — тоже слово, обычный поиск её пропускает. */
    private fun stem(word: String): String? = if (word.any { it.isDigit() }) word.lowercase().replace(INSIDE_NUMBER, "") else MemoryText.stems(word).firstOrNull()

    /** Одно сведение — слова рядом и в одном предложении; через «и ещё …» начинается другое. */
    private fun shortestEnd(words: List<Word>, from: Int, until: Int, gap: Int, enough: (Set<String>) -> Boolean): Int? {
        val have = HashSet<String>()
        var end: Int? = null
        var previous = from
        for (i in from until until) {
            if (i > from && words[i].opens) break
            val stem = words[i].stem ?: continue
            if (i - previous - 1 > gap) break
            previous = i
            // Нашли достаточно — дальше берём только недостающие слова: «40 минут в одну сторону».
            if (have.add(stem) && enough(have)) end = i
        }
        return end
    }

    /** Сколько чужих слов может стоять между словами одного сведения. */
    private const val CLOSE = 3
    private const val CLOSE_PAIR = 1
    private const val ENOUGH = 0.7

    /** «1500» редко встречается дважды в разных сведениях: слов рядом с ним нужно меньше. */
    private const val RARE_NUMBER = 3
    private const val ENOUGH_WITH_NUMBER = 0.5
}
