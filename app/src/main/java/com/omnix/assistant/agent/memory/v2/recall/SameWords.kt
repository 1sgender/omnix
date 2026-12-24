package com.omnix.assistant.agent.memory.v2.recall

import com.omnix.assistant.agent.memory.v2.MemoryText

/**
 * Где ещё сказано то же самое: «забудь адрес» закрывает адрес во всех репликах, а не только в той,
 * которую назвал ИИ. Порядок слов и окончания не важны, числа должны совпасть все.
 */
object SameWords {
    private val TOKEN = Regex("[\\p{L}\\p{N}]+")

    private class Word(val range: IntRange, val stem: String?)

    /** Куски [text], где сказано [value]. */
    fun find(text: String, value: String): List<String> {
        val need = TOKEN.findAll(value).mapNotNull { stem(it.value) }.toSet()
        if (need.isEmpty()) return emptyList()
        val numbers = need.filterTo(HashSet()) { stem -> stem.any { it.isDigit() } }
        val enough = if (need.size <= 2) need.size else Math.ceil(need.size * ENOUGH).toInt()
        val words = TOKEN.findAll(text).map { m -> Word(m.range, stem(m.value)?.takeIf { it in need }) }.toList()
        val longest = TOKEN.findAll(value).count() * 2 + 2
        val result = ArrayList<String>()
        var from = 0
        while (from < words.size) {
            val end = if (words[from].stem == null) null else shortestEnd(words, from, longest, numbers, enough)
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
    private fun stem(word: String): String? = if (word.any { it.isDigit() }) word.lowercase() else MemoryText.stems(word).firstOrNull()

    private fun shortestEnd(words: List<Word>, from: Int, longest: Int, numbers: Set<String>, enough: Int): Int? {
        val have = HashSet<String>()
        var end: Int? = null
        for (i in from until minOf(words.size, from + longest)) {
            val stem = words[i].stem ?: continue
            // Нашли достаточно — дальше берём только недостающие слова подряд: «40 минут в одну сторону».
            if (!have.add(stem) || (end != null && i - end > CLOSE)) continue
            if (have.size >= enough && have.containsAll(numbers)) end = i
        }
        return end
    }

    /** Сколько чужих слов может стоять между словами одного сведения. */
    private const val CLOSE = 3
    private const val ENOUGH = 0.7
}
