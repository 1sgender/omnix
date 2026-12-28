package com.omnix.assistant.domain.chat

import com.omnix.assistant.agent.memory.v2.store.RoomSaidLog
import com.omnix.assistant.data.local.entity.MessageEntity
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Кто звонил и что в календаре, человек видит в чате, а облако с историей чата не получает. */
class PhoneOnlyTextTest {

    private val answer = PhoneOnlyText.mark("Последним звонил Давут, в 14:20.")

    @Test
    fun `the person reads the answer as it is`() {
        assertEquals("Последним звонил Давут, в 14:20.", PhoneOnlyText.plain(answer))
        assertEquals(answer, PhoneOnlyText.mark(answer))
        assertFalse(PhoneOnlyText.isMarked("Привет!"))
    }

    @Test
    fun `the mark survives gluing with other answers`() {
        assertTrue(PhoneOnlyText.isMarked("Включил музыку. $answer Готово."))
    }

    @Test
    fun `the model sees that there was an answer but not what it says`() {
        val history = ChatHistoryWindow.select(
            listOf(
                Message(id = 1, role = MessageRole.USER, text = "кто звонил"),
                Message(id = 2, role = MessageRole.ASSISTANT, text = answer),
                Message(id = 3, role = MessageRole.USER, text = "напиши ему")
            ),
            "напиши ему"
        )
        assertEquals(listOf("кто звонил", PhoneOnlyText.FOR_MODEL), history.map { it.text })
    }

    @Test
    fun `memory of talks does not repeat it either`() {
        assertNull(RoomSaidLog.turnOf(MessageEntity(id = 2, role = "assistant", text = answer, timestamp = 1)))
    }
}
