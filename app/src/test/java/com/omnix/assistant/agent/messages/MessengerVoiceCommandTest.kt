package com.omnix.assistant.agent.messages

import com.omnix.assistant.agent.messages.MessengerVoiceCommand.Command
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessengerVoiceCommandTest {

    private fun read(text: String) = MessengerVoiceCommand.parse(text) as? Command.Read
    private fun reply(text: String) = MessengerVoiceCommand.parse(text) as? Command.Reply

    @Test
    fun `read commands`() {
        assertEquals(Command.Read(null, null, false), read("прочитай сообщения"))
        assertEquals(Command.Read(null, null, false), read("Есть новые сообщения?"))
        assertEquals(Command.Read(null, null, false), read("кто мне писал"))
        assertEquals(MessengerApp.WHATSAPP, read("что в ватсапе")?.app)
        // Слова между вопросом и «сообщениями» (телефон владельца 14.12).
        assertEquals(Command.Read(MessengerApp.GMAIL, null, false), read("Какие важные сообщение пришли мне на почту?"))
        assertEquals(Command.Read(MessengerApp.GMAIL, null, false), read("что пришло на почту"))
        assertEquals(Command.Read(MessengerApp.GMAIL, null, false), read("какие письма мне пришли"))
        assertEquals(Command.Read(MessengerApp.TELEGRAM, null, false), read("есть важные сообщения в телеграме"))
        assertEquals(MessengerApp.TELEGRAM, read("прочитай сообщения из телеграма")?.app)
        assertEquals(MessengerApp.GMAIL, read("прочитай почту")?.app)
        assertEquals(Command.Read(null, null, false), read("read my messages"))
        assertEquals(Command.Read(null, null, false), read("täze habar barmy"))
        // Имя в вопросе о почте — письма этого человека.
        assertEquals(Command.Read(MessengerApp.GMAIL, "давута", true), read("есть письмо от Давута"))
        assertEquals(Command.Read(MessengerApp.GMAIL, "давут", true), read("что мне Давут прислал на почту"))
        assertEquals(Command.Read(MessengerApp.GMAIL, "давут", true), read("что прислал Давут на почту"))
        assertEquals(Command.Read(MessengerApp.GMAIL, null, false), read("что мне прислали на почту"))
        // «Проверь почту» — без облака: OMNIX сам выбирает письма от людей.
        for (phrase in listOf("проверь почту", "проверь мою почту", "посмотри почту", "глянь почту", "что на почте", "check my email", "проверь gmail")) {
            assertEquals(phrase, Command.Read(MessengerApp.GMAIL, null, false), read(phrase))
        }
        assertEquals(Command.Read(MessengerApp.GMAIL, "данила", true), read("проверь почту от Данила"))
    }

    @Test
    fun `read with sender`() {
        assertEquals(Command.Read(null, "мама", true), read("что написала мама"))
        assertEquals(Command.Read(null, "мама", true), read("что мама написала"))
        assertEquals(Command.Read(null, "мамы", true), read("прочитай сообщения от мамы"))
        assertEquals(Command.Read(MessengerApp.TELEGRAM, "ахмед", true), read("что ахмед написал в телеграме"))
        // Местоимение — последний чат, уже прочитанное тоже.
        assertEquals(Command.Read(null, null, true), read("что он написал"))
    }

    @Test
    fun `not message commands`() {
        assertNull(MessengerVoiceCommand.parse("кто написал войну и мир"))
        assertNull(MessengerVoiceCommand.parse("прочитай книгу"))
        assertNull(MessengerVoiceCommand.parse("что нового в мире"))
        assertNull(MessengerVoiceCommand.parse("какие новые функции в телеграме"))
        assertNull(MessengerVoiceCommand.parse("что такое электронная почта"))
        assertNull(MessengerVoiceCommand.parse("какие новые функции в chatgpt"))
        assertNull(MessengerVoiceCommand.parse("ответь мне на вопрос"))
        assertNull(MessengerVoiceCommand.parse("ответь на вопрос про погоду"))
        assertNull(MessengerVoiceCommand.parse("отправь смс маме привет"))
        assertNull(MessengerVoiceCommand.parse("почти пришёл"))
        assertNull(MessengerVoiceCommand.parse("прочитай сообщение на экране"))
    }

    @Test
    fun `reply commands keep original case and strip app`() {
        assertEquals(Command.Reply("маме скоро буду у Ахмеда", null), reply("ответь маме скоро буду у Ахмеда"))
        assertEquals(Command.Reply("Ок", null), reply("Ответь: Ок"))
        assertEquals(Command.Reply("маме что опоздаю", MessengerApp.TELEGRAM), reply("ответь маме в телеграме что опоздаю"))
        assertEquals(Command.Reply("", null), reply("ответь"))
        // Мессенджер в самом тексте ответа остаётся.
        val r = reply("ответь маме скинь фото потом в телеграм")
        assertEquals(null, r?.app)
        assertTrue(r!!.phrase.endsWith("в телеграм"))
    }

    @Test
    fun `app aliases`() {
        assertEquals(MessengerApp.TELEGRAM, MessengerApp.fromSpoken("в тг"))
        assertEquals(MessengerApp.WHATSAPP, MessengerApp.fromSpoken("watsapda"))
        assertEquals(MessengerApp.IMO, MessengerApp.fromSpoken("в имо"))
        assertNull(MessengerApp.fromSpoken("почти"))
        assertNull(MessengerApp.fromSpoken("имон"))
        assertEquals(MessengerApp.TELEGRAM, MessengerApp.fromPackage("org.telegram.messenger"))
        assertNull(MessengerApp.fromPackage("com.android.chrome"))
    }

    @Test
    fun `reply dialog`() {
        assertEquals(MessengerReplyDialog.Kind.AGREE, MessengerReplyDialog.classify("Да.", false))
        assertEquals(MessengerReplyDialog.Kind.CANCEL, MessengerReplyDialog.classify("потом", false))
        assertEquals(MessengerReplyDialog.Kind.CANCEL, MessengerReplyDialog.classify("ýok", true))
        assertEquals(MessengerReplyDialog.Kind.OTHER_COMMAND, MessengerReplyDialog.classify("позвони маме", true))
        assertEquals(MessengerReplyDialog.Kind.TEXT, MessengerReplyDialog.classify("скоро буду", false))
    }

    @Test
    fun `important letters`() {
        assertTrue(MessengerVoiceCommand.isImportant("Какие важные сообщения пришли мне на почту?"))
        assertTrue(MessengerVoiceCommand.isImportant("any important emails"))
        assertTrue(MessengerVoiceCommand.isImportant("möhüm hat barmy"))
        assertEquals(false, MessengerVoiceCommand.isImportant("что пришло на почту"))
    }

    @Test
    fun `important questions in any channel or across all`() {
        fun read(app: MessengerApp?) = MessengerVoiceCommand.Command.Read(app, null, false)
        assertEquals(read(MessengerApp.SMS), MessengerVoiceCommand.parse("Что важного по смс?"))
        assertEquals(read(MessengerApp.TELEGRAM), MessengerVoiceCommand.parse("что важного в телеграме"))
        assertEquals(read(MessengerApp.WHATSAPP), MessengerVoiceCommand.parse("что важного в ватсапе"))
        assertEquals(read(MessengerApp.GMAIL), MessengerVoiceCommand.parse("А что по почте?"))
        listOf("А какие важные напомни", "есть что-то важное?", "что важного пришло", "какие важные?")
            .forEach { assertEquals(it, read(null), MessengerVoiceCommand.parse(it)) }
        assertTrue(MessengerVoiceCommand.isImportant("Какие важрые смс пришли?"))
        listOf("что важного в мире", "какие важные новости", "напомни что важно позвонить маме", "что такое важно",
            "какие важные события сегодня в мире")
            .forEach { assertNull(it, MessengerVoiceCommand.parse(it)) }
    }
}
