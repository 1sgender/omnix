package com.omnix.assistant.voice.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StandbyMediaRouteTest {

    @Test
    fun `video starts - switch to full quality sound after two polls`() {
        val route = StandbyMediaRoute()
        assertFalse(route.observe(true))
        assertTrue(route.observe(true))
        assertTrue(route.mediaMode)
    }

    @Test
    fun `short pause between videos does not bring the call mode back`() {
        val route = StandbyMediaRoute()
        route.enterStandby(true)
        assertFalse(route.observe(false))
        assertFalse(route.observe(false))
        assertFalse(route.observe(true))
        assertFalse(route.observe(false))
        assertTrue(route.mediaMode)
    }

    @Test
    fun `media really stopped - earbud microphone again after three polls`() {
        val route = StandbyMediaRoute()
        route.enterStandby(true)
        assertFalse(route.observe(false))
        assertFalse(route.observe(false))
        assertTrue(route.observe(false))
        assertFalse(route.mediaMode)
    }

    @Test
    fun `player paused by the answer keeps the media route when standby resumes`() {
        val route = StandbyMediaRoute()
        route.enterStandby(true)
        assertTrue(route.enterStandby(false))
    }

    @Test
    fun `quiet phone starts with the earbud microphone`() {
        assertFalse(StandbyMediaRoute().enterStandby(false))
    }
}
