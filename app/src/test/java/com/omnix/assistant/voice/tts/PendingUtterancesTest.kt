package com.omnix.assistant.voice.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingUtterancesTest {

    @Test
    fun `answer is finished only after the last queued sentence`() {
        val pending = PendingUtterances()
        pending.add("1", "Первое предложение.")
        pending.add("2", "Второе.")
        pending.add("3", "Третье.")

        assertFalse(pending.finish("1"))
        assertFalse(pending.finish("2"))
        assertTrue(pending.finish("3"))
    }

    @Test
    fun `sentence that finishes before the next is queued ends the answer`() {
        val pending = PendingUtterances()
        pending.add("1", "Да.")
        assertTrue(pending.finish("1"))
    }

    @Test
    fun `late callback of a dropped sentence does not end the new answer`() {
        val pending = PendingUtterances()
        pending.add("1", "Старый ответ.")
        pending.clear()
        pending.add("2", "Новый ответ.")
        pending.add("3", "Продолжение.")

        assertFalse(pending.finish("1"))
        assertFalse(pending.finish("2"))
        assertTrue(pending.finish("3"))
    }

    @Test
    fun `text is known until the sentence finishes`() {
        val pending = PendingUtterances()
        pending.add("1", "Привет.")
        assertEquals("Привет.", pending.textOf("1"))
        pending.finish("1")
        assertNull(pending.textOf("1"))
        assertTrue(pending.finish(null))
    }
}
