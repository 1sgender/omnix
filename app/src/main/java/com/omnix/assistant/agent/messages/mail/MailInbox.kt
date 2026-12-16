package com.omnix.assistant.agent.messages.mail

import com.omnix.assistant.agent.messages.NameMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

/** Письмо для озвучки. [key] — для отметки «озвучено» ([MailInbox.markHeard]). */
data class MailMessage(
    val key: String,
    val uid: Long,
    val sender: String,
    val address: String,
    val subject: String,
    val text: String,
    val dateMs: Long,
    val seen: Boolean
)

/** Итог чтения ящика. */
sealed interface MailReadResult {
    /**
     * Письма, старые первыми. [newOnly] — только новые (непрочитанные).
     * [skippedBulk] — сколько новых рассылок не прочитано, потому что есть письма от людей.
     */
    data class Messages(val messages: List<MailMessage>, val newOnly: Boolean, val skippedBulk: Int = 0) : MailReadResult
    data object NotConnected : MailReadResult
    data class Failed(val kind: MailException.Kind) : MailReadResult
}

/**
 * Весь почтовый ящик по IMAP: «какие письма пришли», «что написал Ахмед на почту»,
 * «какие важные письма». Ящик открывается только для чтения (EXAMINE): письма
 * остаются непрочитанными, ничего не удаляется и не отправляется.
 *
 * Озвученные новые письма запоминаются в памяти, чтобы не повторять их на
 * следующий вопрос; «ещё раз», «последние» читают и их.
 */
@Singleton
class MailInbox(
    private val accounts: MailAccountStore,
    private val sockets: MailSocketFactory,
    private val nowMs: () -> Long
) {

    @Inject constructor(accounts: MailAccountStore) : this(accounts, MailSocketFactory.TLS, System::currentTimeMillis)

    private val heard = LinkedHashSet<String>()

    fun isConnected(): Boolean = accounts.load() != null

    /**
     * @param newOnly только непрочитанные и ещё не озвученные
     * @param important в Gmail — письма, которые Gmail считает важными
     * @param sender имя или адрес отправителя
     */
    suspend fun read(
        newOnly: Boolean,
        important: Boolean = false,
        sender: String? = null,
        limit: Int = DEFAULT_LIMIT
    ): MailReadResult = withContext(Dispatchers.IO) {
        val account = accounts.load() ?: return@withContext MailReadResult.NotConnected
        try {
            session(account) { client ->
                val fetched = fetchMessages(client, account, newOnly, important, sender, limit)
                MailReadResult.Messages(fetched.messages, newOnly, fetched.skippedBulk)
            }
        } catch (e: MailException) {
            MailReadResult.Failed(e.kind)
        }
    }

    /** Проверка адреса и пароля перед сохранением: null — вход удался. */
    suspend fun verify(account: MailAccount): MailException.Kind? = withContext(Dispatchers.IO) {
        try {
            session(account) { }
            null
        } catch (e: MailException) {
            e.kind
        }
    }

    fun markHeard(uids: Collection<String>) = synchronized(heard) {
        heard.addAll(uids)
        while (heard.size > MAX_HEARD) heard.remove(heard.first())
    }

    private fun <T> session(account: MailAccount, block: (ImapClient) -> T): T {
        val client = ImapClient.connect(account.host, account.port, sockets)
        try {
            client.login(account.email, account.password)
            client.examine(INBOX)
            val result = block(client)
            client.logout()
            return result
        } finally {
            client.close()
        }
    }

    private fun fetchMessages(
        client: ImapClient,
        account: MailAccount,
        newOnly: Boolean,
        important: Boolean,
        sender: String?,
        limit: Int
    ): Fetched {
        val days = if (newOnly) NEW_DAYS else RECENT_DAYS
        val criteria = buildString {
            if (newOnly) append("UNSEEN ")
            append("SINCE ").append(imapDate(nowMs() - days * DAY_MS))
            if (important && client.isGmail) append(" X-GM-RAW ").append(ImapQuote.quote("is:important"))
        }
        var uids = client.uidSearch(criteria)
        if (!sender.isNullOrBlank()) {
            // Имя ищем сами: сервер не знает падежей («от Ахмеда») и транслита.
            val headers = client.fetch(uids.takeLast(SENDER_SCAN), textBytes = 0)
            val loose = headers.filter { matchesSender(it, sender) }
            // Точное имя («Ахмед» на «Ахмеда») важнее совпадения по началу слова.
            val exact = loose.filter { NameMatch.matchesExactly(sender, MimeText.senderName(MimeText.headers(it.header)["from"].orEmpty())) }
            uids = exact.ifEmpty { loose }.map { it.uid }.sorted()
        }
        // Номер письма верен, пока у ящика та же UIDVALIDITY: она входит в ключ.
        val prefix = "${account.host}|${account.email}|${client.uidValidity}|"
        val skip = synchronized(heard) { heard.toSet() }
        var candidates = if (newOnly) uids.filter { "$prefix$it" !in skip } else uids
        var skippedBulk = 0
        // «Проверь почту»: сначала письма от людей, рассылки только считаем.
        // Если писем от людей нет — читаем то, что есть, чтобы не молчать.
        if (newOnly && sender.isNullOrBlank() && !important && candidates.isNotEmpty()) {
            val heads = client.fetch(candidates.takeLast(SENDER_SCAN), textBytes = 0)
            val gmailImportant = if (client.isGmail) {
                client.uidSearch("$criteria X-GM-RAW ${ImapQuote.quote("is:important")}").toSet()
            } else emptySet()
            val personal = heads
                .filter { it.uid in gmailImportant || !MailPriority.isBulk(MimeText.headers(it.header)) }
                .map { it.uid }
                .toSet()
            if (personal.isNotEmpty()) {
                skippedBulk = heads.size - personal.size
                candidates = candidates.filter { it in personal }
            }
        }
        val messages = client.fetch(candidates.takeLast(limit), TEXT_BYTES)
            .map { toMessage(it, "$prefix${it.uid}") }
            .sortedBy { it.dateMs }
        return Fetched(messages, skippedBulk)
    }

    private class Fetched(val messages: List<MailMessage>, val skippedBulk: Int)

    private fun matchesSender(mail: FetchedMail, who: String): Boolean {
        val from = MimeText.headers(mail.header)["from"].orEmpty()
        val name = MimeText.senderName(from)
        val address = MimeText.senderAddress(from)
        val spoken = who.trim().lowercase()
        if (spoken.contains('@')) return address == spoken
        return NameMatch.matches(who, name) || NameMatch.matches(who, address.substringBefore('@'))
    }

    private fun toMessage(mail: FetchedMail, key: String): MailMessage {
        val headers = MimeText.headers(mail.header)
        val from = headers["from"].orEmpty()
        val text = MimeText.bodyText(headers["content-type"], headers["content-transfer-encoding"], mail.text)
        return MailMessage(
            key = key,
            uid = mail.uid,
            sender = MimeText.senderName(from).ifBlank { from },
            address = MimeText.senderAddress(from),
            subject = headers["subject"].orEmpty().trim(),
            text = text,
            dateMs = parseInternalDate(mail.internalDate) ?: 0L,
            seen = mail.flags.any { it.equals("\\Seen", ignoreCase = true) }
        )
    }

    companion object {
        const val DEFAULT_LIMIT = 5
        private const val INBOX = "INBOX"
        private const val NEW_DAYS = 7L
        private const val RECENT_DAYS = 30L
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val SENDER_SCAN = 80
        private const val TEXT_BYTES = 16_000
        private const val MAX_HEARD = 2_000

        /** Дата для SEARCH SINCE: «1-Dec-2026». */
        fun imapDate(ms: Long): String = SimpleDateFormat("d-MMM-yyyy", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(ms)

        /** INTERNALDATE «15-Dec-2026 10:00:00 +0000» → миллисекунды. */
        fun parseInternalDate(value: String?): Long? {
            val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return try {
                SimpleDateFormat("d-MMM-yyyy HH:mm:ss Z", Locale.US).parse(text)?.time
            } catch (e: ParseException) {
                null
            }
        }
    }
}
