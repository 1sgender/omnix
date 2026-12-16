package com.omnix.assistant.agent.messages

/**
 * Голосовые команды мессенджеров без облака: «прочитай сообщения», «что написала мама»,
 * «что в ватсапе», «ответь маме: скоро буду», «ответь: ок».
 *
 * Разбирает только форму фразы. Есть ли такой чат и кому уйдёт ответ, решает
 * [MessengerReplyPlanner] по [IncomingMessageStore].
 */
object MessengerVoiceCommand {

    const val READ_TOOL_ID = "communication.messenger_read"
    const val REPLY_TOOL_ID = "communication.messenger_reply"

    const val ARG_APP = "app"
    const val ARG_SENDER = "sender"
    const val ARG_ALL = "include_heard"
    const val ARG_PHRASE = "phrase"
    const val ARG_RECIPIENT = "recipient"
    const val ARG_MESSAGE = "message"
    const val ARG_APP_LABEL = "app_label"
    const val ARG_TARGET_KEY = "target_key"
    /** «Какие важные письма пришли» — в Gmail только важные. */
    const val ARG_IMPORTANT = "important"

    private const val REPLY_HEAD_WORDS = 4

    sealed interface Command {
        data class Read(val app: MessengerApp?, val sender: String?, val includeHeard: Boolean) : Command
        data class Reply(val phrase: String, val app: MessengerApp?) : Command
    }

    private val READ_VERB = Regex("^(прочитай|прочти|зачитай|читай|прочитать|озвучь|read|oka|okap ber|okaber)(?![\\p{L}\\p{N}])")
    private val READ_OBJECT = Regex("(сообщени|смс|эсэмэс|почт|письм|переписк|message|texts|sms|habar|hat|email|mail)")
    private val HAS_NEW = Regex("^(есть ли|есть|какие|сколько)\\s+(у меня\\s+)?(ещё\\s+|еще\\s+)?(новые\\s+|новых\\s+)?(сообщени|смс|письм)")
    /**
     * Вопрос о пришедшем со словами между («какие важные сообщения пришли мне на
     * почту», «что пришло на почту», «есть что-нибудь новое в почте») — владелец
     * 14.12: такая фраза уходила в облако, а оно почту не видит.
     */
    private val INCOMING_QUESTION = Regex("^(какие|какое|какая|что|есть ли|есть|сколько|покажи|проверь|глянь|посмотри)(?![\\p{L}\\p{N}])")
    /** Предмет вопроса — началом слова: «hat» внутри «chatgpt» не считается. */
    private val INCOMING_OBJECT = Regex("(?<![\\p{L}\\p{N}])(сообщени|смс|эсэмэс|почт[аеуыо]|письм|переписк|e-?mail|gmail|mail)")
    private val INCOMING_HINT = Regex("(пришл|пришло|пришли|прислал|новое|новые|новых|нового|непрочитан|важн|входящ)")
    private val WHO_WROTE = Regex("^кто\\s+(мне\\s+)?(писала|писал|написала|написал|пишет)(\\s+(мне|в|во)(\\s+\\S+)?)?$")
    private val WHAT_WROTE_SENDER_FIRST = Regex("^что\\s+(мне\\s+)?(.+?)\\s+(написал|написала|написали|пишет|пишут|прислал|прислала|прислали|ответил|ответила)(?![\\p{L}\\p{N}]).*$")
    private val WHAT_WROTE_SENDER_LAST = Regex("^что\\s+(мне\\s+)?(написала|написали|написал|пишет|пишут|прислала|прислали|прислал|ответила|ответил)(?![\\p{L}\\p{N}])\\s*(.*)$")
    private val WHAT_IN_APP = Regex("^что\\s+(нового\\s+|важного\\s+|интересного\\s+)?(там\\s+)?(в|во|по)\\s+(\\S+)\\s*$")
    /** Разговорное начало: «а что по почте», «ну какие важные». */
    private val LEADING_PARTICLE = Regex("^(?:а|ну|и|так|ладно|слушай)[,\\s]+", RegexOption.IGNORE_CASE)
    /**
     * «Какие важные?», «а какие важные напомни», «что важного пришло», «есть что-то важное»:
     * про важное без названного канала — сводка по всем.
     */
    private val IMPORTANT_ONLY = Regex(
        "^(?:какие|какое|какая|что|есть ли|есть|напомни|скажи|покажи)(?:\\s+(?:у меня|мне|там|ещ[её]|еще|сегодня|что-то|что-нибудь|что|" +
            "какие|пришло|пришли|пришл[оа]|было|есть|напомни|скажи|были|новое|новые|для меня))*\\s+важн\\S*" +
            "(?:\\s+(?:пришло|пришли|есть|было|были|напомни|скажи|сообщения|новости для меня|мне))*$"
    )
    private val EN_NEW = Regex("^(any|do i have any|are there any)\\s+(new\\s+)?(messages|texts|emails)")
    private val EN_WHAT = Regex("^what did\\s+(.+?)\\s+(write|say|send)(?![\\p{L}\\p{N}])")
    private val TK_NEW = Regex("^(täze\\s+)?(habar|hat|sms)(lar)?\\s+(barmy|bar mi|geldimi)")
    private val TK_WHO = Regex("^kim\\s+(ýazdy|yazdy|ýazypdyr)")
    private val FROM = Regex("(?<![\\p{L}\\p{N}])(от|from)\\s+(.+)$")

    private val REPLY = Regex("^(ответь|ответить|отпиши|напиши в ответ|ответ|reply|respond|jogap ber|jogap ýaz|jogap yaz)(?![\\p{L}\\p{N}])[\\s,:—-]*(.*)$")
    /** «ответь мне на вопрос», «ответь на вопрос» — это вопрос OMNIX, а не ответ в чат. */
    private val REPLY_NOT_CHAT = Regex("^(мне|на |пожалуйста на |честно|me |to me|the question|on )")

    private val SCREEN = Regex("(экран|screen|ekran)")
    private val CHECK_MAIL = Regex(
        "^(?:проверь|проверь-ка|посмотри|глянь|чекни|check)\\s+(?:мою\\s+|мне\\s+|my\\s+)?" +
            "(?:почту|почта|ящик|почтовый ящик|gmail|джимейл|email|e-mail|имейл|мейл|mail)(?![\\p{L}\\p{N}])"
    )
    private val MAIL_WHATS_NEW = Regex("^что\\s+(?:нового\\s+|важного\\s+)?(?:там\\s+)?(?:на|в|по)\\s+(?:почте|почту|ящике|gmail|джимейле|джимейлу)(?![\\p{L}\\p{N}])")
    // «важрые» — частая опечатка на клавиатуре.
    private val IMPORTANT = Regex("(важн|важр|important|möhüm|mohum)")
    private val AGAIN = Regex("(последн|ещё раз|еще раз|повтори|все сообщ|all|again|last)")
    private val FILLER = setOf("мне", "новые", "новых", "последние", "там", "пожалуйста", "please", "my", "new", "the")
    private val APP_PREPOSITIONS = setOf("в", "во", "из", "через", "in", "on", "from")

    fun parse(rawText: String): Command? {
        val original = rawText.trim().trimEnd('?', '.', '!').trim().replace(LEADING_PARTICLE, "")
        val q = original.lowercase().replace('ё', 'е')
        if (q.isEmpty()) return null

        REPLY.find(q)?.let { m ->
            // Текст ответа — в регистре оригинала: «буду у Ахмеда», а не «у ахмеда».
            val range = m.groups[2]?.range
            val rest = (if (range != null && original.length == q.length) original.substring(range.first, range.last + 1) else m.groupValues[2]).trim()
            if (REPLY_NOT_CHAT.containsMatchIn(rest.lowercase())) return null
            // Мессенджер ищем только в начале («ответь маме в телеграме …»): в самом
            // тексте ответа «скинь в телеграм» остаётся как есть.
            val head = rest.split(' ').filter { it.isNotEmpty() }.take(REPLY_HEAD_WORDS).joinToString(" ")
            val app = MessengerApp.fromSpoken(head)
            return Command.Reply(phrase = if (app != null) stripApp(rest, REPLY_HEAD_WORDS) else rest, app = app)
        }

        // «Прочитай сообщение на экране» — чтение экрана, не мессенджеры.
        if (SCREEN.containsMatchIn(q)) return null
        val app = MessengerApp.fromSpoken(q)
        val again = AGAIN.containsMatchIn(q)

        if (READ_VERB.containsMatchIn(q) && (READ_OBJECT.containsMatchIn(q) || app != null)) {
            val sender = FROM.find(q)?.groupValues?.get(2)?.let { cleanName(it) }
            return Command.Read(app, sender, includeHeard = again || sender != null)
        }
        // «Проверь почту», «посмотри почту», «что на почте»: OMNIX сам выбирает письма от людей.
        if (CHECK_MAIL.containsMatchIn(q) || MAIL_WHATS_NEW.containsMatchIn(q)) {
            val sender = namedSender(q)
            return Command.Read(MessengerApp.GMAIL, sender, includeHeard = sender != null)
        }
        if (HAS_NEW.containsMatchIn(q) || EN_NEW.containsMatchIn(q) || TK_NEW.containsMatchIn(q)) {
            // «есть письмо от Давута» — письма этого человека, а не все новые.
            val sender = namedSender(q)
            return Command.Read(app, sender, includeHeard = sender != null)
        }
        if (WHO_WROTE.containsMatchIn(q) || TK_WHO.containsMatchIn(q)) return Command.Read(app, null, includeHeard = false)
        if (IMPORTANT_ONLY.matches(q.replace("важр", "важн"))) return Command.Read(app, null, includeHeard = false)
        if (INCOMING_QUESTION.containsMatchIn(q) && INCOMING_HINT.containsMatchIn(q) && INCOMING_OBJECT.containsMatchIn(q)) {
            // «что мне Давут прислал на почту»: имя стоит до глагола.
            val sender = namedSender(q)
            return Command.Read(app, sender, includeHeard = again || sender != null)
        }

        WHAT_WROTE_SENDER_LAST.find(q)?.let { m ->
            val sender = cleanName(m.groupValues[3])
            return Command.Read(app, sender, includeHeard = sender != null || again || isPronoun(m.groupValues[3]))
        }
        WHAT_WROTE_SENDER_FIRST.find(q)?.let { m ->
            val sender = cleanName(m.groupValues[2])
            return Command.Read(app, sender, includeHeard = sender != null || again || isPronoun(m.groupValues[2]))
        }
        EN_WHAT.find(q)?.let { m ->
            val sender = cleanName(m.groupValues[1])
            return Command.Read(app, sender, includeHeard = true)
        }
        WHAT_IN_APP.find(q)?.let { m ->
            val named = MessengerApp.fromSpoken(m.groupValues[4])
                ?: if (m.groupValues[4].startsWith("почт")) MessengerApp.GMAIL else return null
            return Command.Read(named, null, includeHeard = false)
        }
        return null
    }

    /** Спрашивают про важные сообщения или письма. */
    fun isImportant(rawText: String): Boolean = IMPORTANT.containsMatchIn(rawText.lowercase())

    /** Убирает название мессенджера с предлогом: «маме в телеграме скоро буду» → «маме скоро буду». */
    fun stripApp(text: String, headWords: Int = Int.MAX_VALUE): String {
        val words = text.split(' ').filter { it.isNotEmpty() }
        val result = ArrayList<String>()
        var i = 0
        while (i < words.size) {
            val word = words[i]
            if (i >= headWords) {
                result.add(word)
                i++
                continue
            }
            val next = words.getOrNull(i + 1)
            if (word.lowercase() in APP_PREPOSITIONS && next != null && MessengerApp.fromSpoken(next) != null) {
                i += 2
                continue
            }
            if (MessengerApp.fromSpoken(word) != null) {
                i += 1
                continue
            }
            result.add(word)
            i++
        }
        return result.joinToString(" ").trim()
    }

    /** Имя без мессенджера и слов-связок; местоимение («что он написал») — null: последний чат. */
    private fun cleanName(raw: String): String? {
        val words = stripApp(raw).split(' ').filter { it.isNotEmpty() && it !in FILLER }
        if (words.size == 1 && words[0] in PRONOUNS) return null
        return words.joinToString(" ").trim().takeIf { it.length >= 2 }
    }

    private fun isPronoun(raw: String): Boolean = raw.trim() in PRONOUNS

    /** Имя отправителя в вопросе о новых письмах: «от Давута» или «что Давут прислал». */
    private fun namedSender(q: String): String? =
        FROM.find(q)?.groupValues?.get(2)?.let { cleanName(stripObjectTail(it)) }
            ?: WHAT_WROTE_SENDER_FIRST.find(q)?.groupValues?.get(2)?.let { cleanName(it) }
            ?: WHAT_WROTE_SENDER_LAST.find(q)?.groupValues?.get(3)?.let { cleanName(stripObjectTail(it)) }

    /** «от давута на почту» → «давута»: хвост про почту или мессенджер — не часть имени. */
    private fun stripObjectTail(raw: String): String =
        raw.replace(Regex("(?:^|\\s+)(на|в|во|по)\\s+\\S+$"), "").trim()

    private val PRONOUNS = setOf("он", "она", "они", "ты", "вы", "ей", "ему", "им", "he", "she", "they", "ol")
}
