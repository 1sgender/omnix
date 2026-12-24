package com.omnix.assistant.agent.messages.autochat

import com.omnix.assistant.agent.messages.MessengerApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoChatCommandTest {

    private fun parse(text: String) = AutoChatCommand.parse(text)

    @Test
    fun `the phrase from the screenshot`() {
        assertEquals(
            AutoChatRequest("zyrokomek", MessengerApp.TELEGRAM, null),
            parse("По общайся с zyrokomek в тг пока я не скажу стоп отвечай на вопросы говори о чем угодно")
        )
    }

    @Test
    fun `other ways to ask`() {
        assertEquals(AutoChatRequest("Давутом", MessengerApp.WHATSAPP, null), parse("Пообщайся с Давутом в ватсапе"))
        assertEquals(AutoChatRequest("Ахмедом", null, "футбол"), parse("попереписывайся с Ахмедом про футбол"))
        assertEquals(AutoChatRequest("маме", MessengerApp.TELEGRAM, null), parse("отвечай маме вместо меня в телеграме"))
        assertEquals(AutoChatRequest("Сердару", null, null), parse("Отвечай за меня Сердару, пока не скажу стоп"))
        assertEquals(AutoChatRequest("Merdan", MessengerApp.TELEGRAM, null), parse("chat with Merdan on telegram until I say stop"))
        assertEquals(AutoChatRequest("Merdan", MessengerApp.TELEGRAM, null), parse("Merdan bilen telegramda gürleş"))
    }

    @Test
    fun `ordinary talk is not a request to write to someone`() {
        assertNull(parse("поговори со мной"))
        assertNull(parse("пообщайся со мной о погоде"))
        assertNull(parse("поговори с мамой"))
        assertNull(parse("напиши маме в телеграм привет"))
        assertNull(parse("отвечай коротко"))
        assertNull(parse("что такое общение"))
    }

    @Test
    fun `answer to where`() {
        val asked = AutoChatRequest("Ахмедом", null, "футбол")
        assertEquals(asked.copy(app = MessengerApp.TELEGRAM), AutoChatCommand.answerWhere(asked, "В телеграм"))
        assertNull(AutoChatCommand.answerWhere(asked, "Какая погода завтра в телеграме"))
        assertNull(AutoChatCommand.answerWhere(asked, "по почте"))
    }

    @Test
    fun `stop words`() {
        listOf("стоп", "Стоп.", "Омни, стоп", "хватит", "хватит общаться", "перестань отвечать", "закончи переписку с zyrokomek", "stop chatting")
            .forEach { assertTrue(it, AutoChatCommand.isStop(it)) }
        listOf("стоп-кран это что", "останови музыку", "что он ответил", "перестань напоминать").forEach { assertFalse(it, AutoChatCommand.isStop(it)) }
    }
}
