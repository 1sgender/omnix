package com.omnix.assistant.presentation.overlay

import com.omnix.assistant.agent.tools.accessibility.screen.ScreenRunStep
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStep
import com.omnix.assistant.domain.models.VoiceAssistantState
import com.omnix.assistant.presentation.home.MarkMode
import com.omnix.assistant.voice.orchestrator.OrchestratorMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleStateTest {

    private val listening = CapsuleInput(mode = OrchestratorMode.LISTENING_USER_QUERY, state = VoiceAssistantState.Listening)

    @Test
    fun `shows what is heard thought and said`() {
        assertEquals(CapsuleState(MarkMode.LISTEN, CapsuleText.Listening), capsuleOf(listening))
        assertEquals(
            CapsuleText.Words("открой ютуб"),
            capsuleOf(listening.copy(state = VoiceAssistantState.Recognizing("открой ютуб ")))?.text
        )
        assertEquals(CapsuleState(MarkMode.THINK, CapsuleText.Thinking), capsuleOf(CapsuleInput(OrchestratorMode.AI_THINKING)))
        assertEquals(
            CapsuleState(MarkMode.SPEAK, CapsuleText.Words("Сейчас 12:00.")),
            capsuleOf(CapsuleInput(OrchestratorMode.TTS_SPEAKING, spoken = "Сейчас 12:00."))
        )
    }

    @Test
    fun `question comes with yes and no`() {
        val asked = capsuleOf(CapsuleInput(OrchestratorMode.AWAITING_CONFIRMATION, question = "Нажать «Отправить»? Подтвердите."))
        assertTrue(asked!!.asksPermission)
        assertNull(capsuleOf(CapsuleInput(OrchestratorMode.AWAITING_CONFIRMATION, question = null)))
    }

    @Test
    fun `nothing is shown when idle on our own screen or on the lock screen`() {
        assertNull(capsuleOf(CapsuleInput()))
        assertNull(capsuleOf(listening.copy(omnixOnScreen = true)))
        assertNull(capsuleOf(listening.copy(locked = true)))
    }

    @Test
    fun `work on screen is visible even over OMNIX but not on the lock screen`() {
        val run = ScreenRunStep(1, 3, ScreenStep.Open("YouTube"))
        assertEquals(CapsuleText.Step(run), capsuleOf(CapsuleInput(run = run, omnixOnScreen = true))?.text)
        assertNull(capsuleOf(CapsuleInput(run = run, locked = true)))
    }
}
