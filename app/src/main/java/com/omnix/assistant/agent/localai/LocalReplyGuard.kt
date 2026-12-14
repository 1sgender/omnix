package com.omnix.assistant.agent.localai

/**
 * Проверка ответа офлайн-модели перед показом и озвучкой.
 *
 * Маленькая модель на телефоне на непонятную или грубую реплику повторяет её слово в слово
 * («Иди нахуй» → «Иди нахуй.», скриншот владельца 14.12) или отвечает матом. Такой ответ
 * пользователь не должен ни увидеть, ни услышать.
 */
object LocalReplyGuard {

    enum class Verdict { OK, ECHO, PROFANITY, OFF_TOPIC }

    /**
     * Заученная фраза «Меня создала команда OMNIX». 0.5B-модель выдаёт её на всё, где мелькнуло
     * «команда» или непонятная просьба («Давай ты мне ответь также», скриншот владельца 14.12).
     */
    private val IDENTITY_REPLY = Regex(
        "команд\\p{L}*\\s+omnix|omnix\\s+team|team\\s+omnix|omnix\\s+topar|created\\s+by|developed\\s+by",
        setOf(RegexOption.IGNORE_CASE)
    )

    /** Вопрос о том, кто такой ассистент и кто его сделал, — на него фраза уместна (6 языков). */
    private val IDENTITY_QUESTION = Regex(
        "кто\\s+(?:ты|тебя|вас)|ты\\s+кто|созда|разработ|обучи|сделал|придумал|автор|чей|откуда\\s+ты|" +
            "компани|зовут|представь|(?:что|кто)\\s+(?:так\\p{L}*\\s+)?(?:omnix|омникс|омни)|" +
            "what\\s+is\\s+omnix|qwen|alibaba|gpt|gemini|модел|" +
            "who\\s+(?:are|made|created|built|developed|trained)|creator|develop|your\\s+name|" +
            "kim|döret|yarat|кім|жаса",
        setOf(RegexOption.IGNORE_CASE)
    )

    /**
     * Корни русского мата (с приставками: «нахуй», «заебал») и самые частые английские
     * ругательства — с начала слова, чтобы «небо», «себе», «сукно», «оскорблять» не попадали.
     */
    private val PROFANITY = Regex(
        "(?<![\\p{L}])((?:на|по|о|за|вы|от|отъ|до|у|рас|раз|съ|под|при|пере|ни)?(?:ху[йеёияю]|пизд|ёб|еб[аеиулнё])|" +
            "бля|пид[оа]р|муда[кч]|мудил|долбо[её]б|" +
            "сук[аиуе](?![\\p{L}])|залуп|гандон|fuck|shit|bitch|asshole)",
        setOf(RegexOption.IGNORE_CASE)
    )

    /** Приветствие в ответ на приветствие — это нормальный ответ, а не повтор. */
    private val GREETINGS = setOf(
        "привет", "здравствуй", "здравствуйте", "салам", "салам алейкум", "ассаламу алейкум",
        "доброе утро", "добрый день", "добрый вечер", "hello", "hi", "hey", "salam", "salam aleýkum",
        "merhaba", "assalomu alaykum", "сәлем", "сәлеметсіз бе"
    )

    fun containsProfanity(text: String): Boolean = PROFANITY.containsMatchIn(text)

    fun check(userText: String, reply: String): Verdict {
        if (containsProfanity(reply)) return Verdict.PROFANITY
        val user = normalize(userText)
        if (user.isNotEmpty() && normalize(reply) == user && user !in GREETINGS) return Verdict.ECHO
        if (IDENTITY_REPLY.containsMatchIn(reply) && !IDENTITY_QUESTION.containsMatchIn(userText)) {
            return Verdict.OFF_TOPIC
        }
        return Verdict.OK
    }

    /** Без регистра, пунктуации и лишних пробелов: «Иди нахуй.» == «иди нахуй». */
    internal fun normalize(text: String): String =
        text.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
}
