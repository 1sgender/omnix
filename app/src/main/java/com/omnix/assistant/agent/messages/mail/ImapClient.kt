package com.omnix.assistant.agent.messages.mail

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Как открыть соединение с почтовым сервером (тесты подставляют свой сокет). */
fun interface MailSocketFactory {
    fun open(host: String, port: Int, timeoutMs: Int): Socket

    companion object {
        /**
         * TLS с первого байта (IMAPS, порт 993), доверие — системные сертификаты,
         * имя сервера сверяется с сертификатом: пароль не уйдёт подставному серверу.
         */
        val TLS = MailSocketFactory { host, port, timeoutMs ->
            val plain = Socket()
            var opened = false
            try {
                plain.connect(InetSocketAddress(host, port), timeoutMs)
                plain.soTimeout = timeoutMs
                val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(plain, host, port, true) as SSLSocket
                tls.soTimeout = timeoutMs
                tls.startHandshake()
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, tls.session)) {
                    throw SSLException("certificate does not match $host")
                }
                opened = true
                tls
            } finally {
                if (!opened) plain.close()
            }
        }
    }
}

/** Одно сообщение из ответа FETCH. */
internal data class FetchedMail(
    val uid: Long,
    val flags: List<String>,
    val internalDate: String?,
    val header: ByteArray,
    val text: ByteArray
)

/**
 * Минимальный клиент IMAP только для чтения (RFC 3501): вход, EXAMINE (ящик
 * открывается без изменений — письма не становятся прочитанными), UID SEARCH,
 * UID FETCH. Пароль не пишется в лог и не покидает соединение с сервером ящика.
 */
internal class ImapClient private constructor(
    private val socket: Socket,
    private val reader: ImapReader,
    private val output: OutputStream
) : Closeable {

    private var tagCounter = 0
    private var capabilities: Set<String> = emptySet()

    /** UIDVALIDITY открытого ящика: номера писем верны, пока она не сменилась. */
    var uidValidity: Long = 0L
        private set

    val isGmail: Boolean get() = "X-GM-EXT-1" in capabilities

    fun login(user: String, password: String) {
        val command = try {
            "LOGIN ${ImapQuote.quote(user)} ${ImapQuote.quote(password)}"
        } catch (e: IllegalArgumentException) {
            throw MailException("unsupported characters in login", MailException.Kind.AUTH)
        }
        val (untagged, status) = run(command, sensitive = true)
        if (!status.word.equals("OK", ignoreCase = true)) {
            throw MailException("login rejected", MailException.Kind.AUTH)
        }
        capabilities = parseCapabilities(status.line) ?: capabilitiesFrom(untagged) ?: requestCapabilities()
    }

    fun examine(mailbox: String = "INBOX") {
        val (untagged, status) = run("EXAMINE ${ImapQuote.quote(mailbox)}")
        ensureOk(status, "EXAMINE")
        uidValidity = untagged.firstNotNullOfOrNull { response ->
            UIDVALIDITY.find(response.line)?.groupValues?.get(1)?.toLongOrNull()
        } ?: 0L
    }

    /** UID писем по критерию поиска IMAP, по возрастанию. */
    fun uidSearch(criteria: String): List<Long> {
        val (untagged, status) = run("UID SEARCH $criteria")
        ensureOk(status, "SEARCH")
        return untagged
            .filter { it.word == "SEARCH" }
            .flatMap { response -> response.line.split(' ').drop(2).mapNotNull { it.toLongOrNull() } }
            .distinct()
            .sorted()
    }

    /**
     * Заголовки и начало текста писем; флаг «прочитано» не меняется (BODY.PEEK).
     * [textBytes] = 0 — только заголовки.
     */
    fun fetch(uids: List<Long>, textBytes: Int): List<FetchedMail> {
        if (uids.isEmpty()) return emptyList()
        val set = uids.joinToString(",")
        val text = if (textBytes > 0) " BODY.PEEK[TEXT]<0.$textBytes>" else ""
        val items = "(UID FLAGS INTERNALDATE BODY.PEEK[HEADER.FIELDS ($HEADER_FIELDS)]$text)"
        val (untagged, status) = run("UID FETCH $set $items")
        ensureOk(status, "FETCH")
        return untagged.mapNotNull { parseFetch(it) }
    }

    fun logout() {
        runCatching { run("LOGOUT") }
    }

    override fun close() {
        runCatching { socket.close() }
    }

    private fun requestCapabilities(): Set<String> {
        val (untagged, _) = run("CAPABILITY")
        return capabilitiesFrom(untagged) ?: emptySet()
    }

    /**
     * Отправляет команду и читает ответы до своего тега.
     * @param sensitive команда с паролем: её текст не попадает в исключения.
     */
    private fun run(command: String, sensitive: Boolean = false): Pair<List<ImapResponse>, ImapResponse> {
        val tag = "a${++tagCounter}"
        try {
            output.write("$tag $command\r\n".toByteArray(Charsets.UTF_8))
            output.flush()
            val untagged = ArrayList<ImapResponse>()
            while (true) {
                val response = reader.read()
                when {
                    response.tag == tag -> return untagged to response
                    response.tag == "*" && response.word == "BYE" && !command.startsWith("LOGOUT") ->
                        throw MailException("server closed the session", MailException.Kind.NETWORK)
                    response.tag == "*" -> if (untagged.size < MAX_UNTAGGED) untagged += response
                    // «+» (продолжение) на наши команды не ждём — пропускаем.
                }
            }
        } catch (e: IOException) {
            val what = if (sensitive) "LOGIN" else command.substringBefore(' ')
            throw MailException("$what failed: ${e.javaClass.simpleName}", MailException.Kind.NETWORK)
        }
    }

    private fun ensureOk(status: ImapResponse, what: String) {
        if (!status.word.equals("OK", ignoreCase = true)) {
            throw MailException("$what: ${status.word}", MailException.Kind.PROTOCOL)
        }
    }

    private fun parseFetch(response: ImapResponse): FetchedMail? {
        if (response.word.toLongOrNull() == null || !response.line.contains(" FETCH ", ignoreCase = true)) return null
        val values = response.values()
        val data = values.getOrNull(3) as? List<*> ?: return null
        var uid: Long? = null
        var flags: List<String> = emptyList()
        var internalDate: String? = null
        var header = ByteArray(0)
        var text = ByteArray(0)
        var i = 0
        while (i + 1 < data.size) {
            val key = (data[i] as? String)?.uppercase().orEmpty()
            val value = data[i + 1]
            when {
                key == "UID" -> uid = (value as? String)?.toLongOrNull()
                key == "FLAGS" -> flags = (value as? List<*>)?.filterIsInstance<String>().orEmpty()
                key == "INTERNALDATE" -> internalDate = value as? String
                key.startsWith("BODY[HEADER") -> header = bytesOf(value)
                key.startsWith("BODY[TEXT]") -> text = bytesOf(value)
            }
            i += 2
        }
        return FetchedMail(uid ?: return null, flags, internalDate, header, text)
    }

    private fun bytesOf(value: Any?): ByteArray = when (value) {
        is ByteArray -> value
        is String -> value.toByteArray(Charsets.UTF_8)
        else -> ByteArray(0)
    }

    companion object {
        const val PORT = 993
        const val TIMEOUT_MS = 15_000

        /** Через VPN первое соединение иногда зависает, а второе проходит сразу (23.12). */
        private const val CONNECT_TIMEOUT_MS = 7_000
        private const val CONNECT_ATTEMPTS = 2
        private const val MAX_UNTAGGED = 2_000
        private const val HEADER_FIELDS = "FROM SUBJECT DATE CONTENT-TYPE CONTENT-TRANSFER-ENCODING ${MailPriority.HEADER_FIELDS}"
        private val UIDVALIDITY = Regex("\\[UIDVALIDITY (\\d+)]", RegexOption.IGNORE_CASE)
        private val CAPABILITY_CODE = Regex("\\[CAPABILITY ([^\\]]*)]", RegexOption.IGNORE_CASE)

        /** Соединение и приветствие сервера; ошибки сети — [MailException.Kind.NETWORK]. */
        fun connect(host: String, port: Int = PORT, sockets: MailSocketFactory = MailSocketFactory.TLS): ImapClient {
            val socket = openSocket(host, port, sockets)
            var ready = false
            try {
                socket.soTimeout = TIMEOUT_MS
                val reader = ImapReader(BufferedInputStream(socket.getInputStream()))
                val client = ImapClient(socket, reader, socket.getOutputStream())
                val greeting = reader.read()
                if (greeting.tag != "*" || greeting.word !in setOf("OK", "PREAUTH")) {
                    throw MailException("unexpected greeting", MailException.Kind.PROTOCOL)
                }
                client.capabilities = parseCapabilities(greeting.line).orEmpty()
                ready = true
                return client
            } catch (e: IOException) {
                throw MailException("greeting failed: ${e.javaClass.simpleName}", MailException.Kind.NETWORK)
            } finally {
                if (!ready) runCatching { socket.close() }
            }
        }

        private fun openSocket(host: String, port: Int, sockets: MailSocketFactory): Socket {
            var reason = ""
            repeat(CONNECT_ATTEMPTS) {
                try {
                    return sockets.open(host, port, CONNECT_TIMEOUT_MS)
                } catch (e: UnknownHostException) {
                    reason = "unknown host"
                } catch (e: SocketTimeoutException) {
                    reason = "connect timeout"
                } catch (e: IOException) {
                    reason = "connect failed: ${e.javaClass.simpleName}"
                }
            }
            throw MailException(reason, MailException.Kind.NETWORK)
        }

        private fun parseCapabilities(line: String): Set<String>? =
            CAPABILITY_CODE.find(line)?.groupValues?.get(1)?.split(' ')?.map { it.uppercase() }?.toSet()

        private fun capabilitiesFrom(untagged: List<ImapResponse>): Set<String>? =
            untagged.firstOrNull { it.word == "CAPABILITY" }
                ?.line?.split(' ')?.drop(2)?.map { it.uppercase() }?.toSet()
    }
}
