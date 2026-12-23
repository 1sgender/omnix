package com.omnix.assistant.presentation.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkFramePauseTest {

    @Test
    fun `waiting draws every second frame`() {
        val idle = markFramePauseMs(MarkMode.IDLE, settled = true, level = 0f)
        // Больше одного кадра 60 Гц и меньше двух: следующий кадр — второй.
        assertTrue(idle in 17..33)
        assertEquals(idle, markFramePauseMs(MarkMode.LISTEN, settled = true, level = 0f))
    }

    @Test
    fun `speech, thinking and answering keep the full frame rate`() {
        assertEquals(0L, markFramePauseMs(MarkMode.LISTEN, settled = true, level = 0.3f))
        assertEquals(0L, markFramePauseMs(MarkMode.THINK, settled = true, level = 0f))
        assertEquals(0L, markFramePauseMs(MarkMode.SPEAK, settled = true, level = 0f))
    }

    @Test
    fun `a change of state is never slowed down`() {
        assertEquals(0L, markFramePauseMs(MarkMode.IDLE, settled = false, level = 0f))
    }
}
