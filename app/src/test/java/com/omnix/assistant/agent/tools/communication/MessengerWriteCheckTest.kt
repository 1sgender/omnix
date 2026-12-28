package com.omnix.assistant.agent.tools.communication

import com.omnix.assistant.agent.messages.MessengerApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** «Напиши в ватсап Давуту привет» предлагало напечатать «привет» в поле самого OMNIX (Alcatel, 25.12). */
class MessengerWriteCheckTest {

    private class Phone(val installed: Set<MessengerApp> = emptySet(), val open: MessengerApp? = null) : NotificationAccess {
        override fun isGranted(): Boolean = true
        override fun openSettings(): Boolean = false
        override fun isInstalled(app: MessengerApp): Boolean = app in installed
        override fun isOpen(app: MessengerApp): Boolean = app == open
    }

    private val typing = listOf("accessibility.type_text")
    private val whatsapp = setOf(MessengerApp.WHATSAPP)

    private fun refusal(phrase: String, phone: Phone = Phone(), tools: List<String> = typing) = OpenMessengerWriteCheck(phone).refusal(phrase, tools)

    @Test
    fun `a messenger that is not on the phone is named`() {
        assertEquals("WhatsApp не установлен на этом телефоне.", refusal("напиши в ватсап Давуту привет"))
        assertEquals("Telegram не установлен на этом телефоне.", refusal("напиши Давуту в телеграм привет"))
    }

    @Test
    fun `a closed messenger gets an explanation instead of typing into another app`() {
        val answer = refusal("напиши в ватсап Давуту привет", Phone(installed = whatsapp))
        assertEquals(MessengerToolText.cannotStart(MessengerApp.WHATSAPP), answer)
        val viber = refusal("напиши в вайбер Давуту привет", Phone(installed = setOf(MessengerApp.VIBER)))
        assertEquals(
            "В Viber я могу только ответить на новое сообщение, написать первым не умею. " +
                "Могу отправить SMS, написать в Telegram или WhatsApp.",
            viber
        )
    }

    /** ИИ придумал инструмент по образцу Telegram, человек увидел его служебное имя (Alcatel, 987). */
    @Test
    fun `an invented messenger tool gets the same explanation`() {
        val invented = listOf("communication.whatsapp_send")
        assertEquals("WhatsApp не установлен на этом телефоне.", refusal("напиши в ватсап Давуту привет", tools = invented))
        assertEquals("Viber не установлен на этом телефоне.", refusal("напиши Давуту привет", tools = listOf("communication.viber_send")))
        assertEquals(
            "imo не установлен на этом телефоне.",
            refusal("напиши Давуту в имо привет", tools = listOf("communication.contacts", "communication.imo"))
        )
        val open = Phone(installed = whatsapp, open = MessengerApp.WHATSAPP)
        assertEquals(MessengerToolText.cannotStart(MessengerApp.WHATSAPP), refusal("напиши в ватсап Давуту привет", open, invented))
    }

    @Test
    fun `real communication tools are not taken for invented ones`() {
        val real = listOf(
            "communication.telegram", "communication.sms", "communication.call", "communication.contacts", "communication.share",
            "communication.calls", "communication.whatsapp",
            "communication.auto_chat", "communication.auto_chat_stop", "communication.messenger_read", "communication.messenger_reply"
        )
        real.forEach { assertNull(it, refusal("напиши в ватсап Давуту привет", tools = listOf(it))) }
    }

    @Test
    fun `typing into an open chat, other actions and other phrases are left alone`() {
        assertNull(refusal("напиши в ватсап привет", Phone(installed = whatsapp, open = MessengerApp.WHATSAPP)))
        assertNull(refusal("напиши в ватсап Давуту привет", tools = listOf("communication.sms")))
        assertNull(refusal("открой ватсап и напиши привет", tools = listOf("device.open_app", "accessibility.type_text")))
        assertNull(refusal("введи в поле смешные коты"))
        assertNull(refusal("отправь смс Давуту привет"))
    }
}
