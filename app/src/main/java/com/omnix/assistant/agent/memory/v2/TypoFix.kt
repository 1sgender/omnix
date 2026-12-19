package com.omnix.assistant.agent.memory.v2

/**
 * Опечатки в вопросах о себе (17.12, владелец: «ошибся на одну букву — и ответ меняется»).
 * Правила памяти ищут ключевые слова («знаешь», «обо мне», «зовут»); здесь слово запроса,
 * отличающееся от ключевого на одну букву (пропуск, лишняя, замена, перестановка соседних),
 * заменяется ключевым, а разорванное «об о» склеивается в «обо». Короткие слова (до 4 букв)
 * не правятся — иначе «мне» станет «меня».
 */
object TypoFix {

    private val VOCABULARY = setOf(
        // Вопросы о памяти
        "знаешь", "помнишь", "запомнил", "запомнила", "расскажи", "напомни", "такой", "такая",
        // Личные вопросы
        "зовут", "работаю", "работа", "профессия", "живу", "живешь", "откуда", "люблю", "нравится",
        "встаю", "просыпаюсь", "ложусь", "рождения", "цели", "хочу",
        // Советы и семья
        "посоветуй", "подскажи", "помоги", "порекомендуй", "мама", "папа", "жена", "брат", "сестра",
        "бабушка", "дедушка",
        // English / Türkmençe
        "remember", "about", "myself", "advise", "recommend", "suggest", "birthday",
        "hakda", "bilyan", "yadynda"
    )

    private val MERGES = mapOf("об о" to "обо", "о бо" to "обо", "ме ня" to "меня")

    private const val MIN_LENGTH = 4

    fun apply(text: String): String {
        var t = text
        for ((split, joined) in MERGES) t = t.replace(Regex("(?<![\\p{L}])$split(?![\\p{L}])"), joined)
        return WORD.replace(t) { m -> correct(m.value) }
    }

    private val WORD = Regex("\\p{L}+")

    private fun correct(word: String): String {
        if (word.length < MIN_LENGTH || word in VOCABULARY) return word
        return VOCABULARY.firstOrNull { it[0] == word[0] && kotlin.math.abs(it.length - word.length) <= 1 && withinOne(word, it) }
            ?: word
    }

    /** Расстояние Дамерау–Левенштейна не больше 1. */
    internal fun withinOne(a: String, b: String): Boolean {
        if (a == b) return true
        val (s, l) = if (a.length <= b.length) a to b else b to a
        return when (l.length - s.length) {
            0 -> sameLengthWithinOne(s, l)
            1 -> {
                var i = 0
                while (i < s.length && s[i] == l[i]) i++
                s.substring(i) == l.substring(i + 1)
            }
            else -> false
        }
    }

    private fun sameLengthWithinOne(a: String, b: String): Boolean {
        val diff = a.indices.filter { a[it] != b[it] }
        return when (diff.size) {
            1 -> true
            2 -> diff[1] == diff[0] + 1 && a[diff[0]] == b[diff[1]] && a[diff[1]] == b[diff[0]]
            else -> false
        }
    }
}
