package com.omnix.assistant.domain.chat

/**
 * «Привет», «как дела», «спасибо» — вежливость, а не вопрос: искать по ней в прошлых разговорах нечего.
 * Поиск находил любое старое сообщение со словом «привет», и модель на телефоне отвечала им:
 * «привет» → «Привет, Осман! Я приду.» (скриншот владельца 26.12).
 */
object SmallTalk {

    private const val B = "(?<![\\p{L}\\p{N}])"
    private const val E = "(?![\\p{L}\\p{N}])"
    private const val Q = "['’ʻ‘`]?"

    private val PHRASES = Regex(
        "$B(?:" + listOf(
            // ru
            "приветик\\p{L}*", "приветств\\p{L}*", "привет", "здравствуй(?:те)?", "здрасьте", "хай", "салам", "ас+алам\\p{L}*", "(?:ва[\\s-]?)?алейкум\\p{L}*",
            "добр(?:ое|ый|ой|ого)\\s+(?:утр\\p{L}*|день|дня|вечер\\p{L}*|ноч\\p{L}*)", "спокойной\\s+ночи",
            "как\\s+(?:твои\\s+|ваши\\s+|у\\s+тебя\\s+|у\\s+вас\\s+)?(?:дела|жизнь|настроение)", "как\\s+(?:ты|вы|сам|поживаешь)(?=\\s*(?:\\p{P}|$))",
            "большое\\s+спасибо", "спасибо(?:\\s+(?:большое|тебе|вам))?", "благодарю",
            "пока(?=\\s*(?:\\p{P}|$))", "до\\s+(?:свидания|встречи|завтра)(?=\\s*(?:\\p{P}|$))", "увидимся",
            // en
            "hello", "hi", "hey", "good\\s+(?:morning|afternoon|evening|night)", "how\\s+are\\s+you", "thanks", "thank\\s+you", "good\\s?bye", "bye",
            // tk
            "salam(?:\\s+ale[ýy]k[iu]m)?", "wale[ýy]kim\\p{L}*", "[ýy]agda[ýy]\\p{L}*\\s+n[äa]hili", "n[äa]hili(?=\\s*(?:\\p{P}|$))", "sag\\s+bol\\p{L}*",
            "ho[şs]\\s+gal\\p{L}*", "ertiri[ňn]iz\\s+ha[ýy]yrly",
            // tr
            "merhaba", "selam", "nas[ıi]ls[ıi]n\\p{L}*", "g[üu]nayd[ıi]n", "iyi\\s+(?:ak[şs]amlar|geceler|g[üu]nler)", "te[şs]ekk[üu]r\\p{L}*(?:\\s+ederim)?",
            "ho[şs][çc]a\\s+kal\\p{L}*",
            // uz
            "salom", "assalom\\p{L}*", "alaykum", "qalay(?:siz|san)", "qanday(?:siz|san)", "rahmat",
            // kk
            "с[әа]лем\\p{L}*(?:\\s+бе)?", "[қк]алай(?:сы[ңн]|сыз)", "рахмет", "сау\\s+бол\\p{L}*",
            // само обращение
            "омни", "омникс", "omni", "omnix"
        ).joinToString("|").replace("'", Q) + ")$E",
        RegexOption.IGNORE_CASE
    )

    /** Фраза без приветствий: «привет, где живёт мой брат» → «где живёт мой брат». */
    fun strip(text: String): String = text.replace(PHRASES, " ").trim()

    /** Во фразе только вежливость и больше ничего. */
    fun isOnly(text: String): Boolean = text.any(Char::isLetter) && strip(text).none(Char::isLetterOrDigit)
}
