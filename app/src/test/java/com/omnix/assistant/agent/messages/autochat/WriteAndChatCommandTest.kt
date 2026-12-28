package com.omnix.assistant.agent.messages.autochat

import com.omnix.assistant.agent.messages.MessengerApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** «Напиши ему, и если ответит, веди диалог сам»: вторая половина просьбы терялась (28.12). */
class WriteAndChatCommandTest {

    private fun parse(text: String) = AutoChatCommand.parse(text)

    private fun request(contact: String, app: MessengerApp? = null, text: String? = null) =
        AutoChatRequest(contact, app, topic = null, firstText = text, writesFirst = true)

    @Test
    fun `the phrase of the owner`() {
        assertEquals(request("Давуту"), parse("напиши Давуту и если он ответит самостоятельно веди с ним диалог"))
        assertEquals(request("Давуту"), parse("Напиши Давуту, и если он ответит, самотоятельно веди сним диалог"))
    }

    @Test
    fun `the first message is kept word for word`() {
        assertEquals(
            request("Давуту", MessengerApp.TELEGRAM, "Привет, ты где?"),
            parse("Напиши Давуту в телеграм Привет, ты где? И если ответит, дальше общайся с ним сам")
        )
        assertEquals(
            request("Мерету", MessengerApp.WHATSAPP, "Скоро буду"),
            parse("напиши Мерету в ватсап что скоро буду, а когда ответит, продолжай переписку сам")
        )
        assertEquals(
            request("Merdan", MessengerApp.TELEGRAM, "hello"),
            parse("write Merdan on telegram hello and if he replies, keep the conversation going for me")
        )
    }

    @Test
    fun `the last caller can be written to as well`() {
        val request = parse("напиши последнему звонившему привет и если ответит веди диалог сам")
        assertEquals(request("последнему звонившему", text = "Привет"), request)
    }

    @Test
    fun `a paid sms is not used for a dialogue`() {
        val sms = parse("отправь смс Давуту привет и если ответит веди диалог сам")
        assertFalse("где общаться, спросит OMNIX", sms!!.writesFirst)
        assertNull(sms.app)
    }

    @Test
    fun `a plain message stays a plain message`() {
        listOf(
            "напиши маме в телеграм привет",
            "напиши Давуту что если он ответит я приеду",
            "напиши Давуту и купи хлеба",
            "напиши ему и если он ответит веди диалог сам",
            "напиши стих про море и продолжай",
            "напиши план и если что поговори"
        ).forEach { assertNull(it, parse(it)) }
    }
}
