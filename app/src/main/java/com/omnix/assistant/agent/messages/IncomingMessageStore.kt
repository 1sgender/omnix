package com.omnix.assistant.agent.messages

import com.omnix.assistant.agent.tools.communication.NameTranslit
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Одно входящее сообщение, снятое с уведомления мессенджера. */
data class IncomingMessage(
    val id: Long,
    val notificationKey: String,
    val app: MessengerApp,
    val sender: String,
    /** Название группы, если сообщение пришло в групповой чат. */
    val conversation: String?,
    val text: String,
    val postedAt: Long,
    val heard: Boolean = false
)

/** Важные сообщения из личных чатов и сколько сообщений в группах пропущено. */
data class ImportantMessages(val messages: List<IncomingMessage>, val skippedGroups: Int)

/** Сколько важных сообщений читать вслух из одного канала. */
const val IMPORTANT_LIMIT = 3

/** Сообщение, как его разобрал слушатель уведомлений, до записи в хранилище. */
data class ParsedMessage(val sender: String, val text: String, val timestampMs: Long = 0L)

/** Ответ в чат через кнопку «Ответить» самого уведомления. */
fun interface ReplyChannel {
    /** @return true, если мессенджер принял ответ. */
    fun send(text: String): Boolean
}

/** Кому уйдёт ответ: чат конкретного уведомления. */
data class ReplyTarget(val notificationKey: String, val app: MessengerApp, val label: String)

/**
 * Входящие сообщения последних часов — только в памяти, на диск не пишутся.
 *
 * Мессенджеры перевыпускают уведомление чата с полной историей при каждом новом
 * сообщении, поэтому записи сверяются по отпечатку (отправитель + текст + время), и
 * «новыми» считаются только действительно новые. Кнопка ответа хранится, пока висит
 * уведомление: прочитали чат на телефоне — уведомление снято, ответить уже нельзя.
 */
@Singleton
class IncomingMessageStore @Inject constructor() {

    private val lock = Any()
    private val messages = ArrayList<IncomingMessage>()
    private val channels = HashMap<String, ReplyChannel>()
    private val seen = HashMap<String, LinkedHashSet<String>>()
    private var nextId = 1L
    private var lastTarget: ReplyTarget? = null
    private var replyDialog: Pair<ReplyTarget, Long>? = null

    /** Слушатель уведомлений подключён (доступ к уведомлениям выдан). */
    @Volatile var listening: Boolean = false

    private val _incoming = MutableSharedFlow<List<IncomingMessage>>(extraBufferCapacity = 16)

    /** Пачки действительно новых сообщений (для озвучки «пишет первым»). */
    val incoming: SharedFlow<List<IncomingMessage>> = _incoming.asSharedFlow()

    /**
     * Уведомление чата появилось или обновилось.
     * @return сообщения, которых раньше не было.
     */
    fun onPosted(
        notificationKey: String,
        app: MessengerApp,
        conversation: String?,
        items: List<ParsedMessage>,
        channel: ReplyChannel?,
        nowMs: Long = System.currentTimeMillis()
    ): List<IncomingMessage> {
        val added = synchronized(lock) {
            if (channel != null) channels[notificationKey] = channel
            val fingerprints = seen.getOrPut(notificationKey) { LinkedHashSet() }
            val fresh = ArrayList<IncomingMessage>()
            for (item in items) {
                val text = MessageText.clean(item.text)
                val sender = item.sender.trim()
                if (text.isEmpty() || sender.isEmpty()) continue
                val fingerprint = "$sender\u0000$text\u0000${item.timestampMs}"
                if (!fingerprints.add(fingerprint)) continue
                val message = IncomingMessage(
                    id = nextId++,
                    notificationKey = notificationKey,
                    app = app,
                    sender = sender,
                    conversation = conversation?.trim()?.takeIf { it.isNotEmpty() && it != sender },
                    text = text,
                    postedAt = item.timestampMs.takeIf { it > 0 } ?: nowMs
                )
                messages.add(message)
                fresh.add(message)
            }
            while (fingerprints.size > MAX_FINGERPRINTS_PER_CHAT) fingerprints.remove(fingerprints.first())
            prune(nowMs)
            fresh
        }
        if (added.isNotEmpty()) _incoming.tryEmit(added)
        return added
    }

    /** Уведомление снято (чат прочитан на телефоне или смахнут): ответить через него нельзя. */
    fun onRemoved(notificationKey: String) = synchronized(lock) {
        channels.remove(notificationKey)
        for (i in messages.indices) {
            val m = messages[i]
            if (m.notificationKey == notificationKey && !m.heard) messages[i] = m.copy(heard = true)
        }
    }

    /** Ещё не озвученные сообщения, старые первыми. */
    fun unheard(app: MessengerApp? = null, sender: String? = null): List<IncomingMessage> =
        synchronized(lock) { messages.filter { !it.heard && matches(it, app, sender) } }

    /**
     * «Какие важные сообщения»: из личных чатов начиная с [sinceMs] (озвученные тоже),
     * последние [limit], старые первыми. Сообщения в группах и каналах только считаются.
     */
    fun important(app: MessengerApp? = null, sinceMs: Long, limit: Int = IMPORTANT_LIMIT): ImportantMessages =
        synchronized(lock) {
            val window = messages.filter { matches(it, app, null) && it.postedAt >= sinceMs }
            val (personal, groups) = window.partition { it.conversation == null }
            ImportantMessages(personal.takeLast(limit), groups.size)
        }

    /** Последние сообщения, в том числе уже озвученные, старые первыми. */
    fun recent(app: MessengerApp? = null, sender: String? = null, limit: Int = 5): List<IncomingMessage> =
        synchronized(lock) { messages.filter { matches(it, app, sender) }.takeLast(limit) }

    fun markHeard(ids: Collection<Long>) = synchronized(lock) {
        if (ids.isEmpty()) return@synchronized
        val set = ids.toSet()
        for (i in messages.indices) {
            val m = messages[i]
            if (m.id in set && !m.heard) messages[i] = m.copy(heard = true)
        }
    }

    /** Запоминает чат последнего озвученного сообщения: «ответь …» без имени уйдёт туда. */
    fun rememberTarget(message: IncomingMessage) = synchronized(lock) {
        lastTarget = targetOf(message)
    }

    /**
     * Чат для ответа: по имени отправителя или группы ([who]) среди сообщений, на
     * которые ещё можно ответить; без имени — последний озвученный чат.
     */
    fun findTarget(who: String?, app: MessengerApp? = null): ReplyTarget? = synchronized(lock) {
        val name = who?.trim().orEmpty()
        if (name.isEmpty()) {
            return@synchronized lastTarget?.takeIf { channels.containsKey(it.notificationKey) && (app == null || it.app == app) }
        }
        messages.asReversed()
            .firstOrNull { channels.containsKey(it.notificationKey) && matches(it, app, name) }
            ?.let { targetOf(it) }
    }

    /** Есть ли недавние сообщения от отправителя или группы с таким именем. */
    fun knowsSender(who: String): Boolean = synchronized(lock) { messages.any { matches(it, null, who) } }

    /** Есть ли среди отвечаемых чатов отправитель или группа с таким именем. */
    fun knowsName(who: String): Boolean = synchronized(lock) {
        messages.any { channels.containsKey(it.notificationKey) && matches(it, null, who) }
    }

    fun channelFor(target: ReplyTarget): ReplyChannel? = synchronized(lock) { channels[target.notificationKey] }

    /** Сообщения чата прочитаны вслух или отвечены: больше не «новые». */
    fun markChatHeard(notificationKey: String) = synchronized(lock) {
        for (i in messages.indices) {
            val m = messages[i]
            if (m.notificationKey == notificationKey && !m.heard) messages[i] = m.copy(heard = true)
        }
    }

    /**
     * После озвучки «…Ответить?» следующая фраза пользователя — текст ответа в этот чат.
     * Живёт [ttlMs]; [takeReplyDialog] забирает его один раз.
     */
    fun armReplyDialog(target: ReplyTarget, nowMs: Long = System.currentTimeMillis(), ttlMs: Long = REPLY_DIALOG_TTL_MS) =
        synchronized(lock) { replyDialog = target to nowMs + ttlMs }

    fun peekReplyDialog(nowMs: Long = System.currentTimeMillis()): ReplyTarget? = synchronized(lock) {
        replyDialog?.takeIf { it.second > nowMs }?.first
    }

    fun takeReplyDialog(nowMs: Long = System.currentTimeMillis()): ReplyTarget? = synchronized(lock) {
        val current = replyDialog?.takeIf { it.second > nowMs }?.first
        replyDialog = null
        current
    }

    fun clearReplyDialog() = synchronized(lock) { replyDialog = null }

    fun clear() = synchronized(lock) {
        messages.clear()
        channels.clear()
        seen.clear()
        lastTarget = null
        replyDialog = null
    }

    private fun targetOf(message: IncomingMessage): ReplyTarget =
        ReplyTarget(message.notificationKey, message.app, message.conversation ?: message.sender)

    private fun matches(message: IncomingMessage, app: MessengerApp?, who: String?): Boolean {
        if (app != null && message.app != app) return false
        if (who.isNullOrBlank()) return true
        return NameMatch.matches(who, message.sender) ||
            (message.conversation != null && NameMatch.matches(who, message.conversation))
    }

    private fun prune(nowMs: Long) {
        messages.removeAll { nowMs - it.postedAt > MAX_AGE_MS }
        while (messages.size > MAX_MESSAGES) messages.removeAt(0)
        val liveKeys = messages.mapTo(HashSet()) { it.notificationKey }
        seen.keys.retainAll(liveKeys + channels.keys)
    }

    companion object {
        const val MAX_MESSAGES = 60
        const val MAX_AGE_MS = 12 * 60 * 60 * 1000L
        const val MAX_FINGERPRINTS_PER_CHAT = 100
        const val REPLY_DIALOG_TTL_MS = 45_000L
    }
}

/**
 * Имя из речи против имени в мессенджере: «маме» ↔ «Мама ❤️», «Ахмеду» ↔ «Ahmet»
 * не совпадёт (разные алфавиты), «Сердару» ↔ «Сердар Мамедов» — да.
 * Падежное окончание срезается, сравнивается начало слова.
 */
object NameMatch {
    private val SPLIT = Regex("[^\\p{L}\\p{N}]+")

    fun matches(spoken: String, name: String): Boolean {
        val queryWords = words(spoken).filter { it.length >= 2 }
        val nameWords = words(name)
        if (queryWords.isEmpty() || nameWords.isEmpty()) return false
        return queryWords.all { q ->
            val stem = stem(q)
            nameWords.any { n -> n.startsWith(stem) || stem(n) == stem || sameAcrossAlphabets(q, n) }
        }
    }

    /**
     * «Давута» ↔ «Dawut», «Сердару» ↔ «Serdar»: имя из речи всегда кириллицей,
     * а в почте и мессенджерах отправитель часто записан латиницей.
     * Сравнивается основа слова по ключам транслита; основа короче
     * [MIN_TRANSLIT_STEM] букв не сравнивается, чтобы «Ан» не находил «Anna».
     */
    private fun sameAcrossAlphabets(spoken: String, nameWord: String): Boolean {
        val nameKeys = NameTranslit.stemKeys(nameWord)
        val spokenKeys = NameTranslit.stemKeys(spoken).filter { it.length >= MIN_TRANSLIT_STEM }
        if (spokenKeys.any { it in nameKeys }) return true
        // «Айны» ↔ «Aýna»: основа «айн» + одна гласная окончания.
        val stemKeys = NameTranslit.keys(stem(spoken)).filter { it.length >= MIN_TRANSLIT_STEM - 1 }
        return stemKeys.any { s ->
            nameKeys.any { k -> k.length == s.length + 1 && k.startsWith(s) && k.last() in LATIN_VOWELS }
        }
    }

    private const val MIN_TRANSLIT_STEM = 4
    private const val LATIN_VOWELS = "aeiouy"

    /**
     * Строже [matches]: каждое слово совпадает с именем целиком, с точностью до
     * окончания. «маме» ↔ «Мама» — да, «маме» ↔ «Мамедов» — нет.
     */
    fun matchesExactly(spoken: String, name: String): Boolean {
        val queryWords = words(spoken).filter { it.length >= 2 }
        val rawNameWords = words(name)
        val nameWords = rawNameWords.map { stem(it) }
        if (queryWords.isEmpty() || nameWords.isEmpty()) return false
        return queryWords.all { q -> stem(q) in nameWords || rawNameWords.any { sameAcrossAlphabets(q, it) } }
    }

    fun words(text: String): List<String> =
        text.lowercase().replace('ё', 'е').split(SPLIT).filter { it.isNotEmpty() }

    private const val ENDING_LETTERS = "аеиоуыюяьйae"

    /** «маме» → «мам», «мамой» → «мам», «сердару» → «сердар», «ахмед» → «ахмед». */
    fun stem(word: String): String {
        var result = word
        repeat(2) {
            if (result.length > 3 && result.last() in ENDING_LETTERS) result = result.dropLast(1)
        }
        return result
    }
}

/** Текст сообщения для речи: без эмодзи, служебных символов и лишних пробелов. */
object MessageText {
    private val SPACES = Regex("\\s+")

    fun clean(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            if (!isDecoration(cp)) sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return sb.toString().replace(SPACES, " ").trim()
    }

    private fun isDecoration(cp: Int): Boolean =
        cp >= 0x1F000 || cp in 0x2600..0x27BF || cp in 0x2B00..0x2BFF || cp in 0xFE00..0xFE0F ||
            cp == 0x200D || cp == 0x20E3 || Character.getType(cp) == Character.CONTROL.toInt() && cp != '\n'.code
}
