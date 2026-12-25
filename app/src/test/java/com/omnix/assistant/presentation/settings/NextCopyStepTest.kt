package com.omnix.assistant.presentation.settings

import com.omnix.assistant.agent.memory.copy.MemoryCopyState
import org.junit.Assert.assertEquals
import org.junit.Test

class NextCopyStepTest {

    @Test
    fun `the screen leads step by step and then asks for nothing`() {
        val saved = MemoryCopyState(phoneAt = 1)
        listOf(
            MemoryCopyState(enabled = false) to CopyStep.TURN_ON,
            MemoryCopyState() to CopyStep.SAVE,
            saved to CopyStep.WRITE_KEY,
            saved.copy(codeSaved = true) to CopyStep.ADD_CLOUD,
            saved.copy(codeSaved = true, cloudChosen = true, cloudFailed = true) to CopyStep.RETRY_CLOUD,
            saved.copy(codeSaved = true, cloudChosen = true, cloudAt = 1) to CopyStep.NOTHING
        ).forEach { (state, step) -> assertEquals(state.toString(), step, nextCopyStep(state)) }
    }

    @Test
    fun `a copy nobody can open is worse than one without google`() {
        assertEquals(CopyStep.WRITE_KEY, nextCopyStep(MemoryCopyState(phoneAt = 1, cloudChosen = true, cloudFailed = true)))
    }
}
