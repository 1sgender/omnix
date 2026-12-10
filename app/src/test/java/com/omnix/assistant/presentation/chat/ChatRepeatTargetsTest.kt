package com.omnix.assistant.presentation.chat

import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * «Повторить» под ошибкой заменяет неудачную пару «вопрос + ошибка», а не
 * задваивает вопрос в ленте; «Ещё раз» под ответом ничего не убирает (A5-4).
 */
class ChatRepeatTargetsTest {

    private fun msg(id: Long, role: MessageRole, text: String = "t$id") =
        Message(id = id, role = role, text = text, timestamp = id)

    @Test
    fun `error right after its question replaces the pair`() {
        val targets = chatRepeatTargets(
            listOf(msg(1, MessageRole.USER, "погода?"), msg(2, MessageRole.ERROR))
        )

        assertEquals(ChatRepeatTarget("погода?", listOf(1L, 2L)), targets[2L])
    }

    @Test
    fun `answer repeat keeps the history`() {
        val targets = chatRepeatTargets(
            listOf(msg(1, MessageRole.USER, "анекдот"), msg(2, MessageRole.ASSISTANT))
        )

        assertEquals(ChatRepeatTarget("анекдот", emptyList()), targets[2L])
    }

    @Test
    fun `error after an answer does not delete the answered question`() {
        val targets = chatRepeatTargets(
            listOf(
                msg(1, MessageRole.USER, "вопрос"),
                msg(2, MessageRole.ASSISTANT),
                msg(3, MessageRole.ERROR)
            )
        )

        assertEquals(ChatRepeatTarget("вопрос", emptyList()), targets[3L])
    }

    @Test
    fun `message without a question before it has no repeat`() {
        val targets = chatRepeatTargets(listOf(msg(1, MessageRole.ERROR)))

        assertNull(targets[1L])
    }
}
