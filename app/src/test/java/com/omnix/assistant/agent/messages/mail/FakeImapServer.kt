package com.omnix.assistant.agent.messages.mail

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.Collections
import kotlin.concurrent.thread

/** Письмо в почтовом ящике тестового сервера. */
/** [gmailImportant] — попадает ли письмо в поиск Gmail «is:important». */
data class FakeMail(val uid: Long, val header: String, val text: String, val seen: Boolean = false, val gmailImportant: Boolean = true)

/**
 * Тестовый сервер IMAP на 127.0.0.1 без TLS: отвечает как Gmail (литералы,
 * коды в скобках, CAPABILITY в ответе на LOGIN) и записывает полученные команды.
 */
class FakeImapServer(
    private val mails: List<FakeMail>,
    private val password: String = PASSWORD,
    private val gmail: Boolean = true
) : AutoCloseable {

    private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    val commands: MutableList<String> = Collections.synchronizedList(ArrayList())

    val sockets = MailSocketFactory { _, _, timeoutMs ->
        Socket(InetAddress.getLoopbackAddress(), server.localPort).apply { soTimeout = timeoutMs }
    }

    init {
        thread(isDaemon = true, name = "fake-imap") {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                runCatching { client.use { serve(it) } }
            }
        }
    }

    private fun serve(socket: Socket) {
        val input = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
        val out = socket.getOutputStream()
        val caps = if (gmail) "IMAP4rev1 X-GM-EXT-1" else "IMAP4rev1"
        out.send("* OK [CAPABILITY $caps] Fake ready\r\n")
        while (true) {
            val line = input.readLine() ?: return
            commands += line.replace(password, "<password>")
            val tag = line.substringBefore(' ')
            val command = line.substringAfter(' ')
            when {
                command.startsWith("LOGIN") ->
                    if (command.endsWith("\"$password\"")) {
                        out.send("$tag OK [CAPABILITY $caps] Logged in\r\n")
                    } else {
                        out.send("$tag NO [AUTHENTICATIONFAILED] Invalid credentials (Failure)\r\n")
                    }
                command.startsWith("EXAMINE") ->
                    out.send("* ${mails.size} EXISTS\r\n* OK [UIDVALIDITY 42] UIDs valid.\r\n$tag OK [READ-ONLY] EXAMINE completed\r\n")
                command.startsWith("UID SEARCH") -> {
                    val uids = mails.filter { (!command.contains("UNSEEN") || !it.seen) && (!command.contains("is:important") || it.gmailImportant) }.map { it.uid }
                    out.send("* SEARCH ${uids.joinToString(" ")}\r\n$tag OK SEARCH completed\r\n")
                }
                command.startsWith("UID FETCH") -> {
                    val set = command.removePrefix("UID FETCH ").substringBefore(' ').split(',').mapNotNull { it.toLongOrNull() }
                    val withText = command.contains("BODY.PEEK[TEXT]")
                    mails.filter { it.uid in set }.forEachIndexed { index, mail -> out.write(fetchResponse(index + 1, mail, withText)) }
                    out.send("$tag OK FETCH completed\r\n")
                }
                command.startsWith("LOGOUT") -> {
                    out.send("* BYE LOGOUT\r\n$tag OK LOGOUT completed\r\n")
                    return
                }
                else -> out.send("$tag BAD unknown\r\n")
            }
        }
    }

    private fun fetchResponse(seq: Int, mail: FakeMail, withText: Boolean): ByteArray {
        val header = mail.header.toByteArray(Charsets.UTF_8)
        val text = mail.text.toByteArray(Charsets.UTF_8)
        val flags = if (mail.seen) "\\Seen" else ""
        val sb = StringBuilder()
        sb.append("* $seq FETCH (UID ${mail.uid} FLAGS ($flags) INTERNALDATE \"15-Dec-2026 10:0${seq % 10}:00 +0000\" ")
        sb.append("BODY[HEADER.FIELDS (FROM SUBJECT DATE CONTENT-TYPE CONTENT-TRANSFER-ENCODING)] {${header.size}}\r\n")
        val head = sb.toString().toByteArray(Charsets.UTF_8)
        val textPart = if (withText) " BODY[TEXT]<0> {${text.size}}\r\n".toByteArray(Charsets.UTF_8) + text else ByteArray(0)
        return head + header + textPart + ")\r\n".toByteArray(Charsets.UTF_8)
    }

    private fun OutputStream.send(text: String) {
        write(text.toByteArray(Charsets.UTF_8))
        flush()
    }

    override fun close() {
        server.close()
    }

    companion object {
        const val PASSWORD = "abcdefghijklmnop"

        fun b64(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

        /** Слово RFC 2047 в кодировке Q: каждый байт как «=XX». */
        fun qWord(text: String): String =
            "=?UTF-8?Q?" + text.toByteArray(Charsets.UTF_8).joinToString("") { "=" + (it.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0') } + "?="
    }
}
