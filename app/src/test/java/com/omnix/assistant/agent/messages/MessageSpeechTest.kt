package com.omnix.assistant.agent.messages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageSpeechTest {

    private var id = 0L
    private fun msg(key: String, sender: String, text: String, app: MessengerApp = MessengerApp.TELEGRAM, group: String? = null) =
        IncomingMessage(++id, key, app, sender, group, text, 0L)

    @Test
    fun `one message`() {
        assertEquals("Мама в Telegram: «Ты где?».", MessageSpeech.describe(listOf(msg("k1", "Мама", "Ты где?"))))
    }

    @Test
    fun `same chat is grouped and count is said`() {
        val text = MessageSpeech.describe(
            listOf(
                msg("k1", "Мама", "Ты где"),
                msg("k1", "Мама", "Позвони"),
                msg("k2", "Сердар", "Ужин в 7", MessengerApp.WHATSAPP, "Семья")
            )
        )
        assertEquals(
            "3 новых сообщения.\nМама в Telegram, 2 сообщения: «Ты где» «Позвони».\nСердар в группе «Семья», WhatsApp: «Ужин в 7».",
            text
        )
    }

    @Test
    fun `announce offers reply and long text is shortened`() {
        val long = "слово ".repeat(80).trim()
        val text = MessageSpeech.announce(listOf(msg("k1", "Ахмед", long)), offerReply = true)
        assertTrue(text.endsWith("Ответить?"))
        assertTrue(text.contains("…"))
        assertTrue(text.length < 300)
    }

    @Test
    fun `plurals`() {
        assertEquals("1 новое сообщение", MessageSpeech.countPhrase(1))
        assertEquals("4 новых сообщения", MessageSpeech.countPhrase(4))
        assertEquals("11 новых сообщений", MessageSpeech.countPhrase(11))
        assertEquals("22 новых сообщения", MessageSpeech.countPhrase(22))
        assertEquals("Новых сообщений в WhatsApp нет.", MessageSpeech.noNew(MessengerApp.WHATSAPP, null))
    }
}
