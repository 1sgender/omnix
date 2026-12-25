package com.omnix.assistant.agent.memory.context

/**
 * «Напиши ему», «какая там погода»: подставляет имя или место, чтобы команду понял сам телефон.
 *
 * Только то, что OMNIX сделал сам: кому звонил или писал, про какое место показывал погоду. О ком и
 * о чём речь в разговоре, решает ИИ по истории. Раньше тема угадывалась по самому длинному слову с
 * большой буквы, и «а это долго?» после рецепта уходило к ИИ как «а Сначала долго?» (25.12).
 *
 * Падеж подстановки («ей» → «маме») — дело [MorphologyResolver].
 */
class ReferenceResolver(
    private val morphology: MorphologyResolver = BasicMorphologyResolver()
) {

    /** Фраза с подставленным именем или местом; нечего подставить — без изменений. */
    fun rewrite(query: String, context: ConversationContext): String {
        val words = query.lowercase().split(NOT_LETTERS).toSet()
        val contact = context.lastContact
        val place = context.lastLocation
        return when {
            contact != null && words.any { it in RECIPIENT_VERBS } && words.any { it in RECIPIENT_PRONOUNS } ->
                substitute(query, RECIPIENT_PRONOUNS, morphology.dative(contact))
            place != null && PLACE_PRONOUN in words && words.any { word -> PLACE_TOPICS.any(word::startsWith) } ->
                substitute(query, setOf(PLACE_PRONOUN), "в $place")
            else -> query
        }
    }

    private fun substitute(query: String, pronouns: Set<String>, replacement: String): String =
        query.split(' ').joinToString(" ") { part ->
            val word = part.trim { !it.isLetter() }
            if (word.lowercase() in pronouns) part.replace(word, replacement) else part
        }

    private companion object {
        val NOT_LETTERS = Regex("[^\\p{L}]+")
        val RECIPIENT_VERBS = setOf(
            "напиши", "напишите", "позвони", "позвоните", "набери", "отправь",
            "отправьте", "перезвони", "скинь", "сообщи"
        )
        val RECIPIENT_PRONOUNS = setOf("ему", "ей", "им")
        const val PLACE_PRONOUN = "там"
        val PLACE_TOPICS = listOf("погод", "температур", "градус", "дожд", "снег", "ветер", "ветрен", "тепло", "холодно", "жарко")
    }
}
