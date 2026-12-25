package com.omnix.assistant.core.permission

import android.graphics.Rect
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** На занятом телефоне капсула исчезала позже нажатия, и оно доставалось ей (эмулятор, 25.12). */
@OptIn(ExperimentalCoroutinesApi::class)
class OmnixOverlayTest {

    @After
    fun tearDown() {
        OmnixOverlay.bounds = null
    }

    @Test
    fun `nothing happens until the capsule has really left the screen`() = runTest {
        OmnixOverlay.bounds = Rect()
        var done = false
        launch { OmnixOverlay.outOfScreenshot { done = true } }

        advanceTimeBy(1_000)
        assertTrue(OmnixOverlay.hidden.value)
        assertFalse(done)

        OmnixOverlay.bounds = null
        advanceTimeBy(200)
        assertTrue(done)
    }

    @Test
    fun `a capsule that never leaves does not stop the work`() = runTest {
        OmnixOverlay.bounds = Rect()
        var done = false
        launch { OmnixOverlay.outOfScreenshot { done = true } }

        advanceTimeBy(3_000)
        assertTrue(done)
        assertFalse(OmnixOverlay.hidden.value)
    }
}
