package com.omnix.assistant.presentation.settings

import com.omnix.assistant.testing.MainDispatcherRule
import com.omnix.assistant.voice.wakeword.WakeWordEngine
import com.omnix.assistant.voice.wakeword.personal.PersonalWakeStore
import com.omnix.assistant.voice.wakeword.personal.WakeTrainer
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * Экран тренировки забирает микрофон у фонового «Омни» и обязан вернуть его, когда приложение
 * свернули или погас экран — раньше «Омни» оставался выключенным, пока не закроешь экран.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WakeTrainingViewModelTest {

    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    private val trainer = mockk<WakeTrainer>(relaxed = true)
    private val store = mockk<PersonalWakeStore>(relaxed = true)
    private val engine = mockk<WakeWordEngine>(relaxed = true)

    private fun viewModel(engineRunning: Boolean = true): WakeTrainingViewModel {
        every { engine.isRunning() } returns engineRunning
        return WakeTrainingViewModel(trainer, store, engine)
    }

    @Test
    fun `repeated show and hide hand the microphone over exactly once`() {
        val vm = viewModel()

        vm.onShown()
        vm.onShown()
        vm.onHidden()
        vm.onHidden()
        vm.onClosed()

        verify(exactly = 1) { engine.stop() }
        verify(exactly = 1) { engine.start() }
    }

    @Test
    fun `coming back to the screen takes the microphone again`() {
        val vm = viewModel()

        vm.onShown()
        vm.onHidden()
        vm.onShown()

        verify(exactly = 2) { engine.stop() }
        verify(exactly = 1) { engine.start() }
    }

    @Test
    fun `wake engine that was off stays off after the screen`() {
        val vm = viewModel(engineRunning = false)

        vm.onShown()
        vm.onHidden()
        vm.onClosed()

        verify(exactly = 0) { engine.start() }
    }

    @Test
    fun `background check keeps the microphone while hidden and returns it when done`() =
        runTest(mainDispatcher.dispatcher) {
            val finish = CompletableDeferred<Unit>()
            coEvery { trainer.backgroundTest(any(), any()) } coAnswers {
                finish.await()
                0
            }
            val vm = viewModel()
            vm.onShown()
            vm.toggleBackgroundTest()
            advanceUntilIdle()

            vm.onHidden()
            verify(exactly = 0) { engine.start() }

            finish.complete(Unit)
            advanceUntilIdle()
            verify(exactly = 1) { engine.start() }
        }
}
