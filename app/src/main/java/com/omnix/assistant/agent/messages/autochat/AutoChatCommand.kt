package com.omnix.assistant.agent.messages.autochat

import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.voice.bargein.BargeInPhrases

/**
 * Просьба переписываться с человеком вместо пользователя. [app] null — мессенджер не назван.
 * [firstText] — что написать первым, словами пользователя; [writesFirst] — просили именно написать, а не ждать.
 */
data class AutoChatRequest(
    val contact: String,
    val app: MessengerApp?,
    val topic: String?,
    val firstText: String? = null,
    val writesFirst: Boolean = false
)

/**
 * «Пообщайся с zyrokomek в тг, пока я не скажу стоп, говори о чём угодно» (22.12): раньше такая
 * фраза уходила модели, и та отвечала словами вместо дела. Разбирает только форму фразы;
 * кому и как писать, решает [AutoChatTool].
 */
object AutoChatCommand {

    const val START_TOOL_ID = "communication.auto_chat"
    const val STOP_TOOL_ID = "communication.auto_chat_stop"
    const val ARG_TOPIC = "topic"

    /** Мессенджеры, где есть живая переписка и ответ через уведомление. SMS платные, почта — не чат. */
    val APPS: Set<MessengerApp> =
        setOf(MessengerApp.TELEGRAM, MessengerApp.WHATSAPP, MessengerApp.IMO, MessengerApp.INSTAGRAM, MessengerApp.VIBER)

    private const val END = "(?![\\p{L}\\p{N}])"
    private const val MAX_NAME_WORDS = 3
    private const val WHERE_ANSWER_WORDS = 3

    /** Глаголы, которые сами по себе означают переписку. */
    private val CHAT_WITH = Regex(
        "^(?:по\\s?общайся|общайся|попереписывайся|переписывайся|поболтай|веди переписку|начни переписку|продолжай переписку)$END" +
            "(?:\\s+(?:за|вместо) меня)?\\s+(?:с|со)\\s+(.+)$"
    )
    /** «Поговори с мамой» бывает и просьбой позвонить: нужен мессенджер или «пока не скажу стоп». */
    private val TALK_WITH = Regex("^(?:поговори|говори)$END(?:\\s+(?:за|вместо) меня)?\\s+(?:с|со)\\s+(.+)$")
    private val ANSWER_FOR_ME = Regex("^(?:отвечай|пиши)\\s+(?:за|вместо)\\s+меня\\s+(.+)$")
    private val ANSWER_NAME_FOR_ME = Regex("^(?:отвечай|пиши)\\s+(.+?)\\s+(?:за|вместо)\\s+меня$END(.*)$")
    private val EN_CHAT = Regex("^(?:chat|talk|keep chatting|keep talking)\\s+(?:with|to)\\s+(.+)$")
    private val TK_CHAT = Regex("^(.+?)\\s+bilen\\s+(.*?)(?:gürleş|gurles|ýazyş|yazys)\\S*(.*)$")

    private val UNTIL_STOP = Regex("(пока\\s+(?:я\\s+)?не\\s+(?:скажу|напишу|остановлю)|until\\s+i\\s+(?:say|tell)|diýýänçäm|diyyancam)")
    private val NOT_A_PERSON = setOf("мной", "тобой", "собой", "нами", "me", "you", "myself", "омни", "omni", "omnix")

    /** На чём имя заканчивается: мессенджер с предлогом, условие, тема, новая просьба. */
    private val NAME_END = setOf(
        "в", "во", "через", "на", "пока", "о", "об", "про", "и", "отвечай", "говори", "спроси", "спрашивай", "расскажи",
        "вместо", "за", "on", "in", "until", "about", "and"
    )
    private val TOPIC = Regex("(?:^|[\\s,])(?:о|об|обо|про|about)\\s+(.+)$")
    private val TOPIC_ANY = Regex("^(?:чем угодно|чём угодно|чем хочешь|чём хочешь|всём|всем|anything|whatever)")
    private val STOP_CHAT = Regex(
        "^(?:хватит|перестань|прекрати|закончи|заверши|останови|остановись|stop|finish)$END\\s*" +
            "(?:общаться|общение|переписываться|переписку|отвечать|писать|болтать|диалог|чат|chatting|talking|the chat)?" +
            "(?:\\s+(?:с|со|with)\\s+.+)?$"
    )

    fun parse(rawText: String): AutoChatRequest? {
        val original = rawText.trim().trimEnd('.', '!', '?').trim()
        val q = original.lowercase().replace('ё', 'е')
        if (q.length != original.length) return null
        WriteAndChatCommand.parse(original, q)?.let { return it }
        val sure = CHAT_WITH.find(q) ?: ANSWER_FOR_ME.find(q) ?: ANSWER_NAME_FOR_ME.find(q) ?: EN_CHAT.find(q)
        val match = sure ?: TALK_WITH.find(q) ?: TK_CHAT.find(q) ?: return null
        val app = MessengerApp.fromSpoken(q)?.takeIf { it in APPS }
        if (sure == null && app == null && !UNTIL_STOP.containsMatchIn(q)) return null
        val group = match.groups[1] ?: return null
        // Имя — в написании пользователя: «zyrokomek», «Мама».
        val contact = contactIn(original.substring(group.range.first, group.range.last + 1)) ?: return null
        return AutoChatRequest(contact, app, topicIn(original.substring(group.range.last + 1).ifBlank { original }, q))
    }

    /** Ответ на «Где переписываться?»: «в телеграм», «вотсап». */
    fun answerWhere(question: AutoChatRequest, rawText: String): AutoChatRequest? {
        val words = rawText.trim().split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > WHERE_ANSWER_WORDS) return null
        val app = MessengerApp.fromSpoken(rawText)?.takeIf { it in APPS } ?: return null
        return question.copy(app = app)
    }

    /** Остановить идущую переписку: просто «стоп» или «хватит общаться». */
    fun isStop(rawText: String): Boolean {
        val q = rawText.trim().trimEnd('.', '!', '?').trim().lowercase().replace('ё', 'е').removePrefix("омни").trimStart(',', ' ')
        return BargeInPhrases.isCancel(q) || STOP_CHAT.matches(q)
    }

    private fun contactIn(tail: String): String? {
        val words = tail.replace(',', ' ').split(' ').filter { it.isNotEmpty() }
        val name = words.takeWhile { it.lowercase() !in NAME_END && MessengerApp.fromSpoken(it) == null }.take(MAX_NAME_WORDS)
        if (name.isEmpty() || name.any { it.lowercase() in NOT_A_PERSON }) return null
        return name.joinToString(" ").trim('«', '»', '"').takeIf { it.length >= 2 }
    }

    /** Тема разговора; «о чём угодно» — темы нет. */
    private fun topicIn(original: String, q: String): String? {
        val source = if (TOPIC.containsMatchIn(original)) original else q
        val topic = TOPIC.find(source)?.groupValues?.get(1)?.trim() ?: return null
        val beforeStop = topic.split(UNTIL_STOP).first().trim().trimEnd(',')
        return beforeStop.takeIf { it.length >= 3 && !TOPIC_ANY.containsMatchIn(it.lowercase()) }
    }
}
