package com.omnix.assistant.voice.wakeword

import org.junit.Assert.assertEquals
import org.junit.Test

class WakeListeningTest {

    @Test
    fun `switched off means the microphone is closed for everyone but the admin`() {
        assertEquals(WakeListening.OFF, wakeListening(enabled = false, isAdmin = false))
        assertEquals(WakeListening.SHADOW, wakeListening(enabled = false, isAdmin = true))
    }

    @Test
    fun `switched on listens on every phone`() {
        assertEquals(WakeListening.NORMAL, wakeListening(enabled = true, isAdmin = false))
        assertEquals(WakeListening.NORMAL, wakeListening(enabled = true, isAdmin = true))
    }
}
