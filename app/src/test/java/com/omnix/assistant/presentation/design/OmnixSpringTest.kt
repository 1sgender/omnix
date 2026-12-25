package com.omnix.assistant.presentation.design

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OmnixSpringTest {

    private fun OmnixMotionTokens.springs() = listOf(press, snappy, smooth, bouncy, arrive, sheet)

    @Test
    fun `response is the period of the spring in seconds`() {
        val spec = OmnixSpring(response = 0.5f, damping = 0.8f).spec<Float>() as SpringSpec<Float>
        // (2π / 0,5)² ≈ 157,9
        assertEquals(157.9f, spec.stiffness, 0.1f)
        assertEquals(0.8f, spec.dampingRatio, 0f)
    }

    @Test
    fun `a shorter response is a stiffer spring`() {
        assertTrue(OmnixMotion.press.stiffness > OmnixMotion.smooth.stiffness)
    }

    @Test
    fun `large surfaces never bounce`() {
        assertEquals(1f, OmnixMotion.smooth.damping, 0f)
    }

    @Test
    fun `reduced motion stops every spring`() {
        assertTrue(OmnixMotion.springs().none { it.still })
        assertTrue(OmnixMotion.reduced().springs().all { it.still })
        assertTrue(OmnixMotion.reduced().smooth.spec<Float>() is SnapSpec<Float>)
        assertFalse(OmnixMotion.smooth.spec<Float>() is SnapSpec<Float>)
    }
}
