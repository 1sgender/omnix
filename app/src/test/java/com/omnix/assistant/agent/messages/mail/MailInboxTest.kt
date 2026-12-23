package com.omnix.assistant.agent.messages.mail

import com.omnix.assistant.agent.messages.mail.FakeImapServer.Companion.PASSWORD
import com.omnix.assistant.agent.messages.mail.FakeImapServer.Companion.b64
import com.omnix.assistant.agent.messages.mail.FakeImapServer.Companion.qWord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MailInboxTest {

    private val now = 1_797_336_000_000L // 15.12.2026

    private val ahmed = FakeMail(
        uid = 101,
        header = "From: =?UTF-8?B?${b64("Ахмед Мамедов")}?= <ahmet@example.com>\r\n" +
            "Subject: ${qWord("Встреча")}\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\n" +
            "Content-Transfer-Encoding: base64\r\n\r\n",
        text = b64("Завтра в 10 у офиса. Подробности: https://example.com/meet?id=1") + "\r\n"
    )

    private val google = FakeMail(
        uid = 102,
        header = "From: Google <no-reply@accounts.google.com>\r\n" +
            "Subject: Security alert\r\n" +
            "Content-Type: multipart/alternative; boundary=\"b1\"\r\n\r\n",
        text = "--b1\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\nNew sign-in on Android\r\n" +
            "--b1\r\nContent-Type: text/html; charset=UTF-8\r\n\r\n<p>New <b>sign-in</b></p>\r\n--b1--\r\n"
    )

    private val old = FakeMail(
        uid = 90,
        header = "From: Shop <shop@example.com>\r\nSubject: Receipt\r\n\r\n",
        text = "Thanks for the order\r\n",
        seen = true
    )

    private fun inbox(server: FakeImapServer, password: String = PASSWORD) =
        MailInbox(MailAccountStore.InMemory(MailAccount("me@gmail.com", password, "imap.gmail.com")), server.sockets) { now }

    @Test
    fun `new letters are read without marking them read`() = runBlocking {
        FakeImapServer(listOf(old, ahmed, google)).use { server ->
            val result = inbox(server).read(newOnly = true) as MailReadResult.Messages
            assertEquals(listOf(101L, 102L), result.messages.map { it.uid })
            val first = result.messages[0]
            assertEquals("Ахмед Мамедов", first.sender)
            assertEquals("ahmet@example.com", first.address)
            assertEquals("Встреча", first.subject)
            assertTrue(first.text.startsWith("Завтра в 10 у офиса"))
            assertEquals("New sign-in on Android", result.messages[1].text)

            // Только чтение: EXAMINE, а не SELECT; ни одной команды, меняющей ящик.
            assertTrue(server.commands.any { it.contains("EXAMINE \"INBOX\"") })
            assertFalse(server.commands.any { it.contains(" SELECT ") || it.contains("STORE") || it.contains("EXPUNGE") })
            assertTrue(server.commands.any { it.contains("UID SEARCH UNSEEN SINCE 8-Dec-2026") })
            assertTrue(server.commands.any { it.contains("BODY.PEEK[TEXT]") })
            // Пароль в логе команд тестового сервера заменён: в открытом виде ушёл только в LOGIN.
            assertTrue(server.commands.any { it.startsWith("a1 LOGIN \"me@gmail.com\"") && it.endsWith("\"<password>\"") })
        }
    }

    @Test
    fun `heard letters are not repeated, recent mode reads them again`() = runBlocking {
        FakeImapServer(listOf(ahmed, google)).use { server ->
            val inbox = inbox(server)
            val first = inbox.read(newOnly = true) as MailReadResult.Messages
            inbox.markHeard(first.messages.map { it.key })
            val second = inbox.read(newOnly = true) as MailReadResult.Messages
            assertTrue(second.messages.isEmpty())
            val recent = inbox.read(newOnly = false) as MailReadResult.Messages
            assertEquals(2, recent.messages.size)
        }
    }

    @Test
    fun `sender filter matches spoken name with case ending`() = runBlocking {
        FakeImapServer(listOf(old, ahmed, google)).use { server ->
            val result = inbox(server).read(newOnly = false, sender = "Ахмеда") as MailReadResult.Messages
            assertEquals(listOf(101L), result.messages.map { it.uid })
        }
    }

    @Test
    fun `gmail important uses gmail search`() = runBlocking {
        FakeImapServer(listOf(ahmed)).use { server ->
            inbox(server).read(newOnly = true, important = true)
            assertTrue(server.commands.any { it.contains("X-GM-RAW \"is:important\"") })
        }
    }

    @Test
    fun `important is ignored by servers without gmail extensions`() = runBlocking {
        FakeImapServer(listOf(ahmed), gmail = false).use { server ->
            inbox(server).read(newOnly = true, important = true)
            assertFalse(server.commands.any { it.contains("X-GM-RAW") })
        }
    }

    @Test
    fun `wrong app password is reported as auth`() = runBlocking {
        FakeImapServer(listOf(ahmed)).use { server ->
            val result = inbox(server, password = "wrongpassword123").read(newOnly = true)
            assertEquals(MailReadResult.Failed(MailException.Kind.AUTH), result)
            assertEquals(MailException.Kind.AUTH, inbox(server).verify(MailAccount("me@gmail.com", "nope", "imap.gmail.com")))
            assertNull(inbox(server).verify(MailAccount("me@gmail.com", PASSWORD, "imap.gmail.com")))
        }
    }

    /** 23.12: через VPN первое соединение зависло, а повтор прошёл сразу. */
    @Test
    fun `a hung first connection is tried once more`() = runBlocking {
        FakeImapServer(listOf(ahmed)).use { server ->
            var attempts = 0
            val flaky = MailSocketFactory { host, port, timeoutMs ->
                attempts++
                if (attempts == 1) throw java.net.SocketTimeoutException("hung")
                server.sockets.open(host, port, timeoutMs)
            }
            val inbox = MailInbox(MailAccountStore.InMemory(MailAccount("me@gmail.com", PASSWORD, "imap.gmail.com")), flaky) { now }

            assertTrue(inbox.read(newOnly = true) is MailReadResult.Messages)
            assertEquals(2, attempts)
        }
    }

    @Test
    fun `unreachable server is reported as network`() = runBlocking {
        val dead = MailSocketFactory { _, _, _ -> throw java.net.ConnectException("refused") }
        val inbox = MailInbox(MailAccountStore.InMemory(MailAccount("me@gmail.com", PASSWORD, "imap.gmail.com")), dead) { now }
        assertEquals(MailReadResult.Failed(MailException.Kind.NETWORK), inbox.read(newOnly = true))
    }

    @Test
    fun `no account means not connected`() = runBlocking {
        val inbox = MailInbox(MailAccountStore.InMemory(), MailSocketFactory.TLS) { now }
        assertFalse(inbox.isConnected())
        assertEquals(MailReadResult.NotConnected, inbox.read(newOnly = true))
    }

    @Test
    fun `account toString hides the password`() {
        assertFalse(MailAccount("me@gmail.com", PASSWORD, "imap.gmail.com").toString().contains(PASSWORD))
    }

    @Test
    fun `providers by domain`() {
        assertEquals("imap.gmail.com", MailProviders.knownHost("Me@Gmail.com"))
        assertEquals("imap.mail.ru", MailProviders.knownHost("x@inbox.ru"))
        assertEquals("imap.yandex.ru", MailProviders.knownHost("x@ya.ru"))
        assertNull(MailProviders.knownHost("x@company.tm"))
        assertEquals("imap.company.tm", MailProviders.guessHost("x@company.tm"))
        assertFalse(MailProviders.isValidEmail("not an email"))
        assertTrue(MailProviders.isValidHost("imap.company.tm"))
        assertFalse(MailProviders.isValidHost("imap company"))
    }

    @Test
    fun `check mail reads letters from people and only counts newsletters`() = runBlocking {
        val shop = FakeMail(
            uid = 103,
            header = "From: Shop <deals@shop.example>\r\nSubject: Sale -50%\r\n" +
                "List-Unsubscribe: <mailto:unsub@shop.example>\r\n\r\n",
            text = "Big sale\r\n",
            gmailImportant = false
        )
        val robot = google.copy(gmailImportant = false)
        FakeImapServer(listOf(ahmed, robot, shop)).use { server ->
            val result = inbox(server).read(newOnly = true) as MailReadResult.Messages
            assertEquals(listOf(101L), result.messages.map { it.uid })
            assertEquals(2, result.skippedBulk)
            val speech = MailSpeech.describe(result.messages, result.newOnly, skippedBulk = result.skippedBulk)
            assertTrue(speech, speech.startsWith("Новое важное письмо. От Ахмед Мамедов"))
            assertTrue(speech, speech.endsWith("Ещё 2 рассылки — их не читаю."))
        }
        // Писем от людей нет — читаем рассылки, а не молчим.
        FakeImapServer(listOf(shop)).use { server ->
            val result = inbox(server).read(newOnly = true) as MailReadResult.Messages
            assertEquals(listOf(103L), result.messages.map { it.uid })
            assertEquals(0, result.skippedBulk)
        }
        // Письмо, которое Gmail считает важным, читается, даже если это рассылка.
        FakeImapServer(listOf(ahmed, shop.copy(gmailImportant = true))).use { server ->
            val result = inbox(server).read(newOnly = true) as MailReadResult.Messages
            assertEquals(listOf(101L, 103L), result.messages.map { it.uid })
        }
    }

    @Test
    fun `newsletters and service senders are bulk`() {
        fun bulk(header: String) = MailPriority.isBulk(MimeText.headers(header.toByteArray()))
        assertTrue(bulk("From: a@b.c\r\nList-Unsubscribe: <mailto:x@y>\r\n\r\n"))
        assertTrue(bulk("From: a@b.c\r\nPrecedence: bulk\r\n\r\n"))
        assertTrue(bulk("From: a@b.c\r\nAuto-Submitted: auto-replied\r\n\r\n"))
        assertTrue(bulk("From: Google <no-reply@accounts.google.com>\r\n\r\n"))
        assertTrue(bulk("From: Bank <notifications@bank.tm>\r\n\r\n"))
        assertFalse(bulk("From: Danil <danil.m@gmail.com>\r\n\r\n"))
        assertFalse(bulk("From: Hackathon <info@academy.tm>\r\n\r\n"))
        assertFalse(bulk("From: a@b.c\r\nAuto-Submitted: no\r\n\r\n"))
    }

    @Test
    fun `imap dates`() {
        assertEquals("15-Dec-2026", MailInbox.imapDate(now))
        assertEquals(1_797_321_600_000L, MailInbox.parseInternalDate("15-Dec-2026 08:00:00 +0000"))
        assertNull(MailInbox.parseInternalDate("garbage"))
    }
}
