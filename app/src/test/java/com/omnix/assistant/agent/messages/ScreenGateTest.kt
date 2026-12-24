package com.omnix.assistant.agent.messages

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Сообщения вслух — только пока пользователь не смотрит в телефон (владелец 22.12). */
class ScreenGateTest {

    @Test
    fun `screen off means reading aloud`() {
        assertTrue(ScreenGate.decide(wasOff = true, screenOn = false, locked = true))
        assertTrue(ScreenGate.decide(wasOff = false, screenOn = false, locked = false))
    }

    @Test
    fun `screen on means silence, even on the lock screen`() {
        assertFalse(ScreenGate.decide(wasOff = false, screenOn = true, locked = false))
        assertFalse(ScreenGate.decide(wasOff = false, screenOn = true, locked = true))
    }

    @Test
    fun `screen lit by the notification itself does not silence the message`() {
        assertTrue(ScreenGate.decide(wasOff = true, screenOn = true, locked = true))
        assertFalse(ScreenGate.decide(wasOff = true, screenOn = true, locked = false))
    }
}
