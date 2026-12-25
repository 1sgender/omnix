package com.omnix.assistant.presentation.chat

import android.speech.SpeechRecognizer
import com.omnix.assistant.voice.stt.SpeechRecognitionEvent
import com.omnix.assistant.voice.stt.SpeechRecognitionEvent.FinalResult
import com.omnix.assistant.voice.stt.SpeechRecognitionEvent.PartialResult
import com.omnix.assistant.voice.stt.SpeechRecognitionEvent.RecognitionError
import com.omnix.assistant.voice.stt.SpeechRecognizerManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

/** Голосовой ввод: слова дописываются к набранному и остаются в поле, отправляет человек. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatDictationTest {

    private val events = MutableStateFlow<SpeechRecognitionEvent>(SpeechRecognitionEvent.Idle)
    private val speech = mockk<SpeechRecognizerManager>(relaxed = true) {
        every { speechState } returns events
        every { finishListening() } returns true
    }
    private val state = MutableStateFlow(ChatUiState())
    private val text get() = state.value.inputText
    private val phase get() = state.value.dictation

    private fun dictation(typed: String = "", check: TestScope.(ChatDictation) -> Unit) =
        runTest(UnconfinedTestDispatcher()) {
            state.value = ChatUiState(inputText = typed)
            check(ChatDictation(backgroundScope, speech, state) {})
        }

    @Test
    fun `words follow the typed text and stay in the field`() = dictation("Привет.") { voice ->
        voice.start()
        events.value = PartialResult("как")
        assertEquals("Привет. Как", text)
        events.value = PartialResult("как дела")
        voice.finish()
        assertEquals(DictationPhase.FINISHING, phase)
        events.value = FinalResult("как дела сегодня")
        assertEquals("Привет. Как дела сегодня", text)
        assertEquals(DictationPhase.OFF, phase)
    }

    @Test
    fun `cancel brings back what was typed before`() = dictation("Купить") { voice ->
        voice.start()
        events.value = PartialResult("молоко")
        assertEquals("Купить молоко", text)
        voice.cancel()
        assertEquals("Купить", text)
        assertEquals(DictationPhase.OFF, phase)
        verify { speech.stopListening() }
        events.value = PartialResult("опоздавшие слова")
        assertEquals("Купить", text)
    }

    @Test
    fun `words of the assistant never get into the field`() = dictation {
        events.value = PartialResult("который час")
        events.value = FinalResult("который час")
        assertEquals("", text)
    }

    @Test
    fun `silence ends quietly and a real problem is shown`() = dictation { voice ->
        voice.start()
        events.value = RecognitionError("Вы ничего не сказали", SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertEquals(DictationPhase.OFF, phase)
        assertNull(state.value.dictationProblem)

        voice.start()
        events.value = RecognitionError("Микрофон занят", -1)
        assertEquals("Микрофон занят", state.value.dictationProblem)
        voice.start()
        assertNull(state.value.dictationProblem)
    }

    @Test
    fun `finishing does not wait forever for the last words`() = dictation { voice ->
        voice.start()
        events.value = PartialResult("напомни завтра")
        voice.finish()
        advanceUntilIdle()
        testScheduler.advanceTimeBy(LONG_WAIT_MS)
        testScheduler.runCurrent()
        assertEquals(DictationPhase.OFF, phase)
        assertEquals("Напомни завтра", text)
    }

    @Test
    fun `finishing after the phrase has ended closes at once`() = dictation { voice ->
        every { speech.finishListening() } returns false
        voice.start()
        voice.finish()
        assertEquals(DictationPhase.OFF, phase)
    }

    @Test
    fun `a new sentence starts with a capital letter`() {
        val ru = Locale.forLanguageTag("ru")
        assertEquals("Напиши маме", joinDictated("", "напиши маме", ru))
        assertEquals("Напиши маме что я еду", joinDictated("Напиши маме ", "что я еду", ru))
        assertEquals("Готово! Теперь дальше", joinDictated("Готово!", "теперь дальше", ru))
        assertEquals("Список:\nХлеб", joinDictated("Список:\n", "хлеб", ru))
        assertEquals("Набрано", joinDictated("Набрано", "  ", ru))
        assertEquals("İyi", joinDictated("", "iyi", Locale.forLanguageTag("tr")))
    }

    private companion object {
        const val LONG_WAIT_MS = 10_000L
    }
}
