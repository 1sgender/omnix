package com.omnix.assistant.presentation.overlay

import com.omnix.assistant.agent.tools.accessibility.screen.ScreenRunStep
import com.omnix.assistant.domain.models.VoiceAssistantState
import com.omnix.assistant.presentation.home.MarkMode
import com.omnix.assistant.voice.orchestrator.OrchestratorMode

/** Что показывает капсула поверх приложений. */
data class CapsuleState(val mark: MarkMode, val text: CapsuleText, val asksPermission: Boolean = false)

sealed interface CapsuleText {
    /** Слова человека, ответ OMNIX или вопрос «подтвердите» — как есть. */
    data class Words(val text: String) : CapsuleText
    data object Listening : CapsuleText
    data object Thinking : CapsuleText
    data object Speaking : CapsuleText
    data class Step(val run: ScreenRunStep) : CapsuleText
}

/** Всё, от чего зависит капсула, в один момент времени. */
data class CapsuleInput(
    val mode: OrchestratorMode = OrchestratorMode.STANDBY_WAKE_WORD,
    val state: VoiceAssistantState = VoiceAssistantState.Idle,
    val spoken: String? = null,
    val question: String? = null,
    val run: ScreenRunStep? = null,
    /** Экран OMNIX и так всё показывает. */
    val omnixOnScreen: Boolean = false,
    /** На заблокированном экране чужие глаза: ни слов, ни кнопок. */
    val locked: Boolean = false
)

/** null — капсулы нет: OMNIX ничего не делает или показывать её здесь нельзя. */
fun capsuleOf(input: CapsuleInput): CapsuleState? {
    if (input.locked) return null
    input.run?.let { return CapsuleState(MarkMode.THINK, CapsuleText.Step(it)) }
    if (input.omnixOnScreen) return null
    return when (input.mode) {
        OrchestratorMode.LISTENING_USER_QUERY, OrchestratorMode.CONTINUOUS_CONVERSATION -> {
            val heard = (input.state as? VoiceAssistantState.Recognizing)?.partialText.orEmpty().trim()
            CapsuleState(MarkMode.LISTEN, if (heard.isEmpty()) CapsuleText.Listening else CapsuleText.Words(heard))
        }
        OrchestratorMode.AI_THINKING -> CapsuleState(MarkMode.THINK, CapsuleText.Thinking)
        OrchestratorMode.TTS_SPEAKING -> {
            val said = input.spoken.orEmpty().trim()
            CapsuleState(MarkMode.SPEAK, if (said.isEmpty()) CapsuleText.Speaking else CapsuleText.Words(said))
        }
        OrchestratorMode.AWAITING_CONFIRMATION ->
            input.question?.takeIf { it.isNotBlank() }
                ?.let { CapsuleState(MarkMode.LISTEN, CapsuleText.Words(it.trim()), asksPermission = true) }
        OrchestratorMode.STANDBY_WAKE_WORD, OrchestratorMode.AWAITING_PRIVACY_CONSENT,
        OrchestratorMode.LIVE_EAR_INTERPRETER, OrchestratorMode.PAUSED_CALL_OR_SLEEP -> null
    }
}
