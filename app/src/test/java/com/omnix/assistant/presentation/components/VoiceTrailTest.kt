package com.omnix.assistant.presentation.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Волна голоса: громкость становится штрихами, новый — первый. */
class VoiceTrailTest {

    @Test
    fun `a rustle stays a dot and a loud voice fills the height`() {
        assertEquals(0f, VoiceTrail.height(0f), 0f)
        assertEquals(0f, VoiceTrail.height(0.03f), 0f)
        assertEquals(1f, VoiceTrail.height(1f), 0f)
        assertTrue(VoiceTrail.height(0.2f) > 0.3f)
    }

    @Test
    fun `strokes move back as time passes`() {
        val trail = VoiceTrail()
        trail.advance(VoiceTrail.STEP_MS, 1f)
        assertEquals(1f, trail.at(0), 0f)
        trail.advance(VoiceTrail.STEP_MS, 0f)
        assertEquals(0f, trail.at(0), 0f)
        assertEquals(1f, trail.at(1), 0f)
        assertEquals(0f, trail.at(500), 0f)
    }

    @Test
    fun `the loudest moment of a step is kept`() {
        val trail = VoiceTrail()
        trail.advance(VoiceTrail.STEP_MS, 0f)
        for (level in listOf(0.2f, 1f, 0.1f)) trail.advance(16, level)
        assertEquals(1f, trail.at(0), 0f)
        assertTrue(trail.drift in 0.5f..0.7f)
    }
}
