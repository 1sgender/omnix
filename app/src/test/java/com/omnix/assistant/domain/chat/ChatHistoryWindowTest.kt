package com.omnix.assistant.domain.chat

import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatHistoryWindowTest {

    private fun messages(count: Int, chars: Int) = List(count) { i ->
        Message(id = i.toLong(), role = if (i % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT, text = "x".repeat(chars))
    }

    private val question = Message(role = MessageRole.USER, text = "вопрос")

    @Test
    fun `short replies fill the whole window and the question is not repeated`() {
        val window = ChatHistoryWindow.select(messages(30, 20) + question, "вопрос")
        assertEquals(20, window.size)
        assertEquals(29L, window.last().id)
    }

    @Test
    fun `long replies keep only the last ten`() {
        assertEquals(10, ChatHistoryWindow.select(messages(30, 1_000) + question, "вопрос").size)
    }

    @Test
    fun `older replies are added while they fit the budget`() {
        // 10 × 300 = 3000, ещё три по 300 = 3900, четвёртая не помещается.
        assertEquals(13, ChatHistoryWindow.select(messages(30, 300), "вопрос").size)
    }

    private fun said(role: MessageRole, text: String) = Message(role = role, text = text)

    @Test
    fun `a failed question is closed so the model does not answer it later`() {
        val turns = ChatHistoryWindow.forModel(
            listOf(
                said(MessageRole.USER, "Какая погода в Ашхабаде?"),
                said(MessageRole.ERROR, "Не дождался ответа"),
                said(MessageRole.ERROR, "Не дождался ответа"),
                said(MessageRole.USER, "Реши: 15% от 2400")
            )
        )

        assertEquals(listOf(MessageRole.USER, MessageRole.ASSISTANT, MessageRole.USER), turns.map { it.role })
        assertEquals(ChatHistoryWindow.FAILED_ANSWER, turns[1].text)
    }

    @Test
    fun `a reminder card tells the model that the request is done`() {
        val turns = ChatHistoryWindow.forModel(
            listOf(
                said(MessageRole.USER, "Напомни через минуту выпить воды"),
                said(MessageRole.REMINDER, "reminder:7"),
                said(MessageRole.USER, "Кто президент Франции?")
            )
        )

        assertEquals(listOf(MessageRole.USER, MessageRole.ASSISTANT, MessageRole.USER), turns.map { it.role })
        assertEquals(ChatHistoryWindow.REMINDER_SET, turns[1].text)
    }

    @Test
    fun `service lines and empty replies never reach the model`() {
        val turns = ChatHistoryWindow.forModel(
            listOf(
                said(MessageRole.SYSTEM, "служебное"),
                said(MessageRole.ERROR, "ошибка без вопроса"),
                said(MessageRole.USER, "Привет"),
                said(MessageRole.ASSISTANT, " "),
                said(MessageRole.ASSISTANT, "Здравствуйте")
            )
        )

        assertEquals(listOf("Привет", "Здравствуйте"), turns.map { it.text })
    }

    @Test
    fun `an empty chat has no history`() {
        assertEquals(emptyList<Message>(), ChatHistoryWindow.select(listOf(question), "вопрос"))
    }
}
