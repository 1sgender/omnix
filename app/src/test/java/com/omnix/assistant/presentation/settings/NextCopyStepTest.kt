package com.omnix.assistant.presentation.settings

import com.omnix.assistant.agent.memory.copy.MemoryCopyState
import org.junit.Assert.assertEquals
import org.junit.Test

class NextCopyStepTest {

    @Test
    fun `a person who is signed in has nothing to do`() {
        val saved = MemoryCopyState(account = "mergen@example.com", accountAt = 1)
        listOf(
            saved to CopyStep.NOTHING,
            saved.copy(accountLate = true) to CopyStep.SIGN_IN_AGAIN,
            saved.copy(account = null) to CopyStep.SIGN_IN_AGAIN,
            saved.copy(enabled = false, accountLate = true) to CopyStep.TURN_ON
        ).forEach { (state, step) -> assertEquals(state.toString(), step, nextCopyStep(state)) }
    }
}
