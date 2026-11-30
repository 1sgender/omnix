package com.omnix.assistant.voice.tts

import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenSentenceTest {

    private val answer = "Я умею звонить и писать сообщения. Ещё ставлю будильники! Что сделать?"

    @Test
    fun `start of the answer shows the first sentence`() {
        assertEquals("Я умею звонить и писать сообщения.", SpokenSentence.at(answer, 0))
    }

    @Test
    fun `offset inside the second sentence shows it`() {
        assertEquals("Ещё ставлю будильники!", SpokenSentence.at(answer, answer.indexOf("будильники")))
    }

    @Test
    fun `last sentence and out of range offsets`() {
        assertEquals("Что сделать?", SpokenSentence.at(answer, answer.length + 10))
        assertEquals("Я умею звонить и писать сообщения.", SpokenSentence.at(answer, -5))
    }

    @Test
    fun `text without punctuation is shown whole`() {
        assertEquals("включаю музыку", SpokenSentence.at("включаю музыку", 3))
        assertEquals("", SpokenSentence.at("   ", 0))
    }
}
