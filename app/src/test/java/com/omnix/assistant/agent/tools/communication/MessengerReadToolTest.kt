package com.omnix.assistant.agent.tools.communication

import com.omnix.assistant.agent.messages.IncomingMessageStore
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.messages.MessengerVoiceCommand
import com.omnix.assistant.agent.messages.mail.FakeImapServer
import com.omnix.assistant.agent.messages.mail.FakeMail
import com.omnix.assistant.agent.messages.mail.MailAccount
import com.omnix.assistant.agent.messages.mail.MailAccountStore
import com.omnix.assistant.agent.messages.mail.MailInbox
import com.omnix.assistant.agent.messages.mail.MailSocketFactory
import com.omnix.assistant.agent.messages.sms.FakeSmsSource
import com.omnix.assistant.agent.messages.sms.SmsEntry
import com.omnix.assistant.agent.messages.sms.SmsInbox
import com.omnix.assistant.agent.model.ToolExecutionStatus
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessengerReadToolTest {

    private class Access(var granted: Boolean) : NotificationAccess {
        override fun isGranted(): Boolean = granted
        override fun openSettings(): Boolean = false
    }

    private val now = 1_797_336_000_000L
    private val sms = listOf(
        SmsEntry(1, "+99365000001", "Мама", "Ты где?", now - 50_000, read = false),
        SmsEntry(2, "+99365000002", "Сердар", "Буду в 7", now - 40_000, read = true)
    )

    private fun tool(
        notifications: Boolean = true,
        smsAccess: Boolean = true,
        mail: MailInbox = MailInbox(MailAccountStore.InMemory())
    ) = MessengerReadTool(IncomingMessageStore(), Access(notifications), SmsInbox(FakeSmsSource(smsAccess, sms)), mail)

    private fun args(app: MessengerApp? = null, sender: String? = null, all: Boolean = false): JsonObject = buildJsonObject {
        app?.let { put(MessengerVoiceCommand.ARG_APP, it.name) }
        sender?.let { put(MessengerVoiceCommand.ARG_SENDER, it) }
        put(MessengerVoiceCommand.ARG_ALL, all)
    }

    @Test
    fun `sms without access asks for READ_SMS and needs no notification access`() = runBlocking {
        val result = tool(notifications = false, smsAccess = false).execute(args(MessengerApp.SMS))
        assertEquals(ToolExecutionStatus.PERMISSION_REQUIRED, result.status)
        assertEquals(listOf("android.permission.READ_SMS"), result.missingPermissions)
    }

    @Test
    fun `whole sms inbox is read, then nothing new`() = runBlocking {
        val tool = tool(notifications = false)
        val first = tool.execute(args(MessengerApp.SMS))
        assertEquals(ToolExecutionStatus.SUCCESS, first.status)
        assertEquals("Мама в SMS: «Ты где?».", first.summary)
        assertEquals("Новых сообщений в SMS нет.", tool.execute(args(MessengerApp.SMS)).summary)
        // «Последние смс» — и прочитанные тоже, без «новых».
        assertTrue(tool.execute(args(MessengerApp.SMS, all = true)).summary.startsWith("Мама в SMS"))
    }

    @Test
    fun `named sender found only in sms`() = runBlocking {
        val result = tool(notifications = false).execute(args(sender = "Сердара"))
        assertEquals("Сердар в SMS: «Буду в 7».", result.summary)
    }

    @Test
    fun `mail not connected keeps notification path and hints how to connect`() = runBlocking {
        val result = tool().execute(args(MessengerApp.GMAIL))
        assertEquals(ToolExecutionStatus.SUCCESS, result.status)
        assertTrue(result.summary, result.summary.contains("подключите почту"))
    }

    @Test
    fun `connected mailbox is read over imap`() = runBlocking {
        val letter = FakeMail(
            uid = 7,
            header = "From: Ahmet <ahmet@example.com>\r\nSubject: Plan\r\nContent-Type: text/plain\r\n\r\n",
            text = "See you at 10\r\n"
        )
        FakeImapServer(listOf(letter)).use { server ->
            val account = MailAccount("me@gmail.com", FakeImapServer.PASSWORD, "imap.gmail.com")
            val mail = MailInbox(MailAccountStore.InMemory(account), server.sockets) { now }
            val result = tool(notifications = false, mail = mail).execute(args(MessengerApp.GMAIL))
            assertEquals(ToolExecutionStatus.SUCCESS, result.status)
            assertEquals("Новое письмо. От Ahmet: «Plan». See you at 10.", result.summary)
        }
    }

    @Test
    fun `mail server down is an honest failure`() = runBlocking {
        val account = MailAccount("me@gmail.com", FakeImapServer.PASSWORD, "imap.gmail.com")
        val dead = MailSocketFactory { _, _, _ -> throw java.net.SocketTimeoutException("timeout") }
        val mail = MailInbox(MailAccountStore.InMemory(account), dead) { now }
        val result = tool(mail = mail).execute(args(MessengerApp.GMAIL))
        assertEquals(ToolExecutionStatus.FAILURE, result.status)
        assertTrue(result.summary.contains("VPN"))
    }
}
