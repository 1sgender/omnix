package com.omnix.assistant.voice.service

import com.omnix.assistant.voice.orchestrator.OrchestratorMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StayAwakeTest {

    /** Alcatel, 24.12: «Омни» выключен, а блокировка сна держалась 25 минут подряд. */
    @Test
    fun `the phone may sleep when nothing listens`() {
        assertFalse(OrchestratorMode.STANDBY_WAKE_WORD.needsCpu(phraseListens = false))
        assertFalse(OrchestratorMode.PAUSED_CALL_OR_SLEEP.needsCpu(phraseListens = true))
    }

    @Test
    fun `waiting for the phrase and a conversation keep it awake`() {
        assertTrue(OrchestratorMode.STANDBY_WAKE_WORD.needsCpu(phraseListens = true))
        val talking = OrchestratorMode.entries - OrchestratorMode.STANDBY_WAKE_WORD - OrchestratorMode.PAUSED_CALL_OR_SLEEP
        for (mode in talking) assertTrue("$mode", mode.needsCpu(phraseListens = false))
    }
}
