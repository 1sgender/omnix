package com.omnix.assistant.presentation.chat

import com.omnix.assistant.core.locale.AppLanguage
import com.omnix.assistant.voice.stt.SpeechRecognitionEvent
import com.omnix.assistant.voice.stt.SpeechRecognizerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

/** Голосовой ввод в поле чата. */
enum class DictationPhase {
    OFF,
    LISTENING,

    /** «Готово» нажато, телефон дописывает последние слова. */
    FINISHING
}

/**
 * Голосовой ввод: слова дописываются к набранному и остаются в поле, отправляет человек.
 *
 * Распознаватель речи общий с голосовым ассистентом. Чат берёт только ту речь, которую сам начал
 * кнопкой микрофона: раньше любая фраза, услышанная ассистентом (в том числе голос самого OMNIX),
 * уходила в чат как сообщение человека — OMNIX говорил сам с собой (отчёт владельца 2026-10-21).
 */
class ChatDictation(
    private val scope: CoroutineScope,
    private val speech: SpeechRecognizerManager,
    private val state: MutableStateFlow<ChatUiState>,
    private val onText: (String) -> Unit
) {
    /** Громкость голоса 0..1 для волны. */
    val level: StateFlow<Float> get() = speech.audioLevel

    private var before = ""
    private var lastWords: Job? = null

    init {
        scope.launch { speech.speechState.collectLatest(::onSpeech) }
    }

    fun start() {
        if (state.value.isVoiceDictating) return
        before = state.value.inputText
        state.update { it.copy(dictation = DictationPhase.LISTENING, dictationProblem = null) }
        speech.startDictation()
    }

    /** «Готово»: текст остаётся в поле, последние слова допишутся сами. */
    fun finish() {
        if (state.value.dictation != DictationPhase.LISTENING) return
        if (!speech.finishListening()) return end()
        state.update { it.copy(dictation = DictationPhase.FINISHING) }
        lastWords = scope.launch {
            delay(LAST_WORDS_MS)
            speech.stopListening()
            end()
        }
    }

    /** Крестик: в поле снова то, что было до микрофона. */
    fun cancel() {
        if (!state.value.isVoiceDictating) return
        speech.stopListening()
        end()
        write(before)
    }

    private fun onSpeech(event: SpeechRecognitionEvent) {
        if (!state.value.isVoiceDictating) return
        when (event) {
            is SpeechRecognitionEvent.PartialResult -> write(joinDictated(before, event.partialText))
            is SpeechRecognitionEvent.FinalResult -> {
                write(joinDictated(before, event.recognizedText))
                end()
            }
            is SpeechRecognitionEvent.RecognitionError -> {
                val silent = event.heardNothing || state.value.dictation == DictationPhase.FINISHING
                end()
                if (!silent) state.update { it.copy(dictationProblem = event.errorMessage) }
            }
            else -> Unit
        }
    }

    private fun write(text: String) {
        if (state.value.inputText == text) return
        state.update { it.copy(inputText = text) }
        onText(text)
    }

    private fun end() {
        lastWords?.cancel()
        lastWords = null
        state.update { it.copy(dictation = DictationPhase.OFF) }
    }

    private companion object {
        /** Дольше последние слова не ждём: сервер мог не ответить. */
        const val LAST_WORDS_MS = 8_000L
    }
}

/**
 * Продиктованное после набранного. Модель на телефоне отдаёт слова строчными, поэтому новое
 * предложение начинается с большой буквы.
 */
internal fun joinDictated(before: String, spoken: String, locale: Locale = AppLanguage.current().locale): String {
    val start = before.trimEnd()
    val words = spoken.trim()
    if (words.isEmpty()) return before
    val sentence = start.isEmpty() || start.last() in SENTENCE_ENDS || before.endsWith('\n')
    val text = if (sentence) words.replaceFirstChar { it.titlecase(locale) } else words
    return when {
        start.isEmpty() -> text
        before.endsWith('\n') -> before + text
        else -> "$start $text"
    }
}

private const val SENTENCE_ENDS = ".!?…"
