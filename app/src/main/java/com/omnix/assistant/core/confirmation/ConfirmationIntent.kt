package com.omnix.assistant.core.confirmation

/**
 * Распознавание голосовых/текстовых ответов на Confirmation Gate.
 *
 * Единый источник списков «да/нет» — используется текстовым чатом и
 * голосовым оркестратором, чтобы поведение было консистентным.
 *
 * Слова сравниваются целиком (по словам, а не подстрокой): иначе «погода»
 * содержит «да», «интернет» — «нет», а «около» — «ок». Отказ сильнее согласия:
 * «Нет, не звони» содержит «звони», но это «нет» — звонить нельзя.
 * Языки: ru, en, tk, tr, uz, kk (вопрос OMNIX задаёт на языке приложения).
 */
object ConfirmationIntent {

    private val SPLIT = Regex("[\\s,.;:!?«»\"()\\-—–]+")

    /** Отказ, который пишется несколькими словами (ищется в нормализованном тексте). */
    private val NO_PHRASES = listOf(
        "не надо", "не нужно", "не стоит", "не сейчас", "не будем", "не хочу",
        "do not", "don't", "not now",
        "gerek däl", "gerek dal",
        "gerek yok", "istemiyorum",
        "kerak emas", "kerakmas",
        "керек емес", "қажет емес"
    )

    /** Отказ одним словом. */
    private val NO_WORDS = setOf(
        // ru
        "нет", "неа", "отмена", "отменить", "отмени", "стоп", "отбой", "передумал", "передумала", "хватит", "выйти",
        // en
        "no", "nope", "nah", "dont", "cancel", "stop",
        // tk
        "ýok", "yok", "goýbolsun", "goybolsun", "ýatyr", "iberme", "etme",
        // tr
        "hayır", "hayir", "iptal", "vazgeç", "vazgec", "yapma", "gönderme",
        // uz
        "yo'q", "yoq", "bekor", "kerakmas",
        // kk
        "жоқ", "жок", "болдырма", "керекпес"
    )

    /** Согласие одним словом. */
    private val YES_WORDS = setOf(
        // ru
        "да", "ага", "угу", "конечно", "добро", "согласен", "согласна", "окей", "ок", "ладно",
        // en
        "yes", "yeah", "yep", "yup", "sure", "ok", "okay",
        // tk
        "hawa", "bolýar", "bolyar", "dogry",
        // tr
        "evet", "tamam", "olur", "peki", "tabii",
        // uz
        "ha", "xa", "mayli", "albatta", "xo'p", "xop",
        // kk
        "иә", "ия", "жарайды", "әрине", "иа"
    )

    /** Согласие, которое пишется несколькими словами. */
    private val YES_PHRASES = listOf("не против", "без проблем", "go ahead", "do it")

    /** Начала слов-согласий: «звони», «позвони», «отправляй», «подтверждаю», «confirm». */
    private val YES_STEMS = listOf(
        "подтвержд", "давай", "выполня", "выполни", "разреша", "звони", "позвони", "набира", "набери",
        "отправля", "отправь", "делай", "сделай", "confirm"
    )

    /** Ответ «Да»: подтверждаем отложенное действие. Отказ («не звони») — никогда не «да». */
    fun isYes(text: String): Boolean {
        val t = normalize(text)
        if (isNoNormalized(t)) return false
        return tokens(t).any(::isYesToken) || YES_PHRASES.any { t.contains(it) }
    }

    /** Ответ «Нет»: отменяем отложенное действие. */
    fun isNo(text: String): Boolean = isNoNormalized(normalize(text))

    /** Ответ распознан как однозначный да/нет (для быстрого скоупа). */
    fun isDefinitive(text: String): Boolean = isYes(text) || isNo(text)

    private fun isNoNormalized(t: String): Boolean {
        if (t.isEmpty()) return false
        if (YES_PHRASES.any { t.contains(it) } && NO_PHRASES.none { t.contains(it) }) {
            // «не против» — согласие, хотя начинается с «не».
            return tokens(t).any { it in NO_WORDS }
        }
        if (NO_PHRASES.any { t.contains(it) }) return true
        val words = tokens(t)
        if (words.any { it in NO_WORDS }) return true
        // «Не-не», «не»: одно отрицание без глагола.
        if (words.isNotEmpty() && words.all { it == "не" }) return true
        // «не звони», «не отправляй»: отрицание перед словом-согласием.
        return words.zipWithNext().any { (a, b) -> a == "не" && isYesToken(b) }
    }

    private fun isYesToken(token: String): Boolean =
        token in YES_WORDS || YES_STEMS.any { token.startsWith(it) }

    private fun normalize(text: String): String =
        text.lowercase().trim()
            .replace('ʼ', '\'')
            .replace('’', '\'')
            .replace('‘', '\'')
            .replace('ʻ', '\'')
            .replace('`', '\'')

    private fun tokens(t: String): List<String> = t.split(SPLIT).filter { it.isNotEmpty() }
}
