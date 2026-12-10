package com.omnix.assistant.voice.stt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadFailureGuardTest {

    @Test
    fun `microphone is lost only after the limit of failures in a row`() {
        val guard = ReadFailureGuard(maxFailures = 3)
        assertFalse(guard.onFailure())
        assertFalse(guard.onFailure())
        assertTrue(guard.onFailure())
    }

    @Test
    fun `a successful read resets the count`() {
        val guard = ReadFailureGuard(maxFailures = 3)
        guard.onFailure()
        guard.onFailure()
        guard.onSuccess()
        assertFalse(guard.onFailure())
        assertFalse(guard.onFailure())
        assertTrue(guard.onFailure())
    }

    @Test
    fun `default limit gives up after about half a second of failures`() {
        val guard = ReadFailureGuard()
        repeat(ReadFailureGuard.MAX_FAILED_READS - 1) { assertFalse(guard.onFailure()) }
        assertTrue(guard.onFailure())
    }
}
