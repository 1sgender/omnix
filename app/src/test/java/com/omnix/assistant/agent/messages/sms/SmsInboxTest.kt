package com.omnix.assistant.agent.messages.sms

import com.omnix.assistant.agent.messages.MessageSpeech
import com.omnix.assistant.agent.messages.MessengerApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Входящие SMS для тестов: новые первыми, как отдаёт Telephony. */
class FakeSmsSource(var access: Boolean = true, entries: List<SmsEntry> = emptyList()) : SmsInboxSource {
    private val inbox = entries.sortedByDescending { it.dateMs }
    override fun hasAccess(): Boolean = access
    override fun latest(limit: Int): List<SmsEntry> = if (access) inbox.take(limit) else emptyList()
}

class SmsInboxTest {

    private val now = 1_797_336_000_000L

    private val entries = listOf(
        SmsEntry(1, "+99365000001", "Мама", "Ты где? 📞", now - 50_000, read = false),
        SmsEntry(2, "TMCELL", "TMCELL", "Баланс 12 TMT", now - 40_000, read = true),
        SmsEntry(3, "+99365000002", "Сердар Мамедов", "Буду в 7", now - 30_000, read = false),
        SmsEntry(4, "+99365000001", "Мама", "Позвони", now - 20_000, read = true)
    )

    @Test
    fun `unread and not yet heard, oldest first`() {
        val inbox = SmsInbox(FakeSmsSource(entries = entries))
        assertEquals(listOf(1L, 3L), inbox.unheard().map { it.id })
        inbox.markHeard(listOf(1L))
        assertEquals(listOf(3L), inbox.unheard().map { it.id })
    }

    @Test
    fun `sender by spoken name with case ending, by number tail`() {
        val inbox = SmsInbox(FakeSmsSource(entries = entries))
        assertEquals(listOf(1L, 4L), inbox.recent("маме", limit = 5).map { it.id })
        assertEquals(listOf(3L), inbox.recent("Сердару").map { it.id })
        assertEquals(listOf(3L), inbox.recent("0002").map { it.id })
        assertTrue(inbox.knowsSender("tmcell"))
        assertFalse(inbox.knowsSender("Пушкин"))
    }

    @Test
    fun `no access means nothing and unknown sender`() {
        val inbox = SmsInbox(FakeSmsSource(access = false, entries = entries))
        assertFalse(inbox.hasAccess())
        assertTrue(inbox.unheard().isEmpty())
        assertFalse(inbox.knowsSender("Мама"))
    }

    @Test
    fun `spoken like messenger messages`() {
        val spoken = SmsInbox.toSpoken(entries.filter { it.id == 1L || it.id == 4L })
        assertTrue(spoken.all { it.app == MessengerApp.SMS })
        assertEquals("Мама в SMS, 2 сообщения: «Ты где?» «Позвони».", MessageSpeech.describe(spoken, announceCount = false))
    }
}
