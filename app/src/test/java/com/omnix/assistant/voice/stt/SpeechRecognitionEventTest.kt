package com.omnix.assistant.voice.stt

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SpeechRecognitionEventTest {

    @Test
    fun `identical recognition errors are distinct events`() {
        val first = SpeechRecognitionEvent.RecognitionError("Ошибка распознавания", 5)
        val second = SpeechRecognitionEvent.RecognitionError("Ошибка распознавания", 5)
        assertNotEquals(first, second)
    }

    @Test
    fun `a repeated error reaches the collector of the state flow`() = runTest(UnconfinedTestDispatcher()) {
        val state = MutableStateFlow<SpeechRecognitionEvent>(SpeechRecognitionEvent.Idle)
        val errors = mutableListOf<Int>()
        val job = state.onEach { if (it is SpeechRecognitionEvent.RecognitionError) errors += it.errorCode }
            .launchIn(this)

        state.value = SpeechRecognitionEvent.RecognitionError("busy", 8)
        state.value = SpeechRecognitionEvent.RecognitionError("busy", 8)

        assertEquals(listOf(8, 8), errors)
        job.cancel()
    }
}
