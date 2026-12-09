package com.omnix.assistant.voice.wakeword

import com.omnix.assistant.data.preferences.DEFAULT_WAKE_WORD_THRESHOLD
import com.omnix.assistant.data.preferences.MAX_WAKE_WORD_THRESHOLD
import com.omnix.assistant.data.preferences.MIN_WAKE_WORD_THRESHOLD
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A9-7: ползунок «Чувствительность» двигает порог личной модели, не ломая проверенный 0.95. */
class OwnerWakeModelTest {

    @Test
    fun `untouched slider keeps the gate-checked threshold`() {
        assertEquals(OwnerWakeModel.THRESHOLD, OwnerWakeModel.threshold(DEFAULT_WAKE_WORD_THRESHOLD), 1e-6f)
    }

    @Test
    fun `most sensitive slider lowers the threshold but not below 0_8`() {
        assertEquals(0.8f, OwnerWakeModel.threshold(MIN_WAKE_WORD_THRESHOLD), 1e-4f)
        assertTrue(OwnerWakeModel.threshold(0f) >= 0.8f)
    }

    @Test
    fun `strictest slider raises the threshold but keeps it reachable`() {
        assertEquals(0.98f, OwnerWakeModel.threshold(MAX_WAKE_WORD_THRESHOLD), 1e-4f)
        assertTrue(OwnerWakeModel.threshold(1f) <= 0.99f)
    }

    @Test
    fun `more sensitivity means a lower threshold`() {
        assertTrue(OwnerWakeModel.threshold(0.5f) < OwnerWakeModel.threshold(0.8f))
        assertTrue(OwnerWakeModel.threshold(0.9f) > OwnerWakeModel.threshold(0.8f))
    }
}
