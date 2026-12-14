package com.omnix.assistant.voice.orchestrator

import android.speech.SpeechRecognizer
import com.omnix.assistant.domain.models.VoiceErrorKind

/** Код ошибки распознавателя → тип сбоя для подсказки на Главной (не зависит от языка текста). */
internal object SttErrorKinds {
    fun of(errorCode: Int): VoiceErrorKind? = when (errorCode) {
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> VoiceErrorKind.NETWORK
        SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceErrorKind.MICROPHONE
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> VoiceErrorKind.NOT_UNDERSTOOD
        else -> null
    }
}
