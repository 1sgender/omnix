package com.omnix.assistant.domain.chat

import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Test

class FollowUpTest {

    private val history = listOf(
        Message(role = MessageRole.USER, text = "где живёт мой брат?", timestamp = 1L),
        Message(role = MessageRole.ASSISTANT, text = "В Ашхабаде.", timestamp = 2L)
    )

    @Test
    fun `a question that refers back is searched with the previous one`() {
        assertEquals("где живёт мой брат?\nа где он жил раньше?", FollowUp.searchText("а где он жил раньше?", history))
        assertEquals("где живёт мой брат?\nOl nirede? Onuň işi näme?", FollowUp.searchText("Ol nirede? Onuň işi näme?", history))
    }

    @Test
    fun `a question of its own is searched alone`() {
        assertEquals("какая завтра погода", FollowUp.searchText("какая завтра погода", history))
        assertEquals("а где он?", FollowUp.searchText("а где он?", emptyList()))
    }
}
