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

    /**
     * Вопрос о фактах мира: названия, имена, даты, числа. 0.5B-модель на такие вопросы
     * уверенно выдумывает («фильм про Стива Джобса называется „История о том, как…“»,
     * скриншот владельца 16.12), поэтому без облака она на них не отвечает.
     */
    private val FACT_QUESTION = Regex(
        "как\\s+называ|как\\s+звали|как\\s+зовут\\s+(?!тебя|вас|меня)|" +
            "кто\\s+(?:так(?:ой|ая|ие)|написал|снял|сыграл|играл|изобр[её]л|основал|придумал|открыл|был|была|победил|выиграл|" +
            "президент|автор|режисс[её]р|главный)|" +
            "когда\\s+(?:был|была|было|были|родил|умер|умерла|вышел|вышла|вышло|основ|началась|начал|закончил|появил|изобрел|открыли)|" +
            "в\\s+каком\\s+году|какого\\s+года|сколько\\s+(?:лет|стоит|людей|жителей|человек|километров|метров|раз)|" +
            "столиц|население|что\\s+за\\s+(?:фильм|книг|песн)|какой\\s+(?:фильм|год)|где\\s+(?:находится|родился|родилась)|" +
            "who\\s+(?:is|was|wrote|directed|invented|founded|won)|when\\s+(?:was|did|is)|what\\s+is\\s+the\\s+(?:name|capital|population)|" +
            "how\\s+many|in\\s+what\\s+year|what\\s+year|" +
            "haçan|näçe\\s+ýyl|paýtagt|nähili\\s+atlan|kim\\s+(?:ýazdy|döretdi|tapdy)",
        setOf(RegexOption.IGNORE_CASE)
    )

    /** Вопрос о фактах мира, на который офлайн-модель отвечать не должна. */
    fun isFactQuestion(text: String): Boolean =
        FACT_QUESTION.containsMatchIn(text) && !ABOUT_ASSISTANT.containsMatchIn(text)

    /**
     * Просьба что-то сделать в телефоне или в сети, а не поговорить. Модель на телефоне делать
     * ничего не умеет и отвечала бессмыслицей: «В телеграм» → «Привет! Чем могу помочь?»
     * (скриншот владельца 22.12). Сюда попадает то, что не узнал быстрый разбор команд.
     */
    private val ACTION_REQUEST = Regex(
        "^(?:(?:омни|omnix|а|ну|и|так|пожалуйста|давай|можешь|можно|мне|please|can\\s+you)[,\\s]+)*" +
            "(?:(?:отправ|перешли|скинь|сбрось|позвон|набери|по\\s*общай|переписыва|перепиши\\p{L}*\\s+с|открой|открыть|запусти|" +
            "включ|выключ|отключ|постав|установ|скач|закаж|купи|заброни|найди|найти|поищи|загугли|создай|добавь|удали|" +
            "покажи|проверь|подключи|опублику|запиши\\s|сфотограф|сними|прочитай|" +
            "send|open|call|book|order|find|search|play|install|download|turn\\s+o|set\\s|create|delete|show\\s|check\\s|" +
            "iber|ugrat|aç\\p{L}*\\s|jaň\\s+et|gözle|goý|öçür|ýaz\\s)" +
            "|напиши\\s+\\S+\\s+(?:в|на|что)\\s" +
            "|(?:в|во|на|через)\\s+[\\p{L}\\p{N}]+$)",
        setOf(RegexOption.IGNORE_CASE)
    )

    /** Просьба о действии, на которую модель на телефоне отвечать не должна. */
    fun isActionRequest(text: String): Boolean =
        ACTION_REQUEST.containsMatchIn(text.trim().trimEnd('.', '!', '?', ' '))

    /** «Кто тебя создал», «как тебя зовут» — про самого ассистента, это не факт мира. */
    private val ABOUT_ASSISTANT = Regex(
        "(?<![\\p{L}])(ты|тебя|тебе|тобой|omnix|омникс|омни|you|your|sen|seni|saňa)(?![\\p{L}])",
        setOf(RegexOption.IGNORE_CASE)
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
