package com.omnix.assistant.presentation.settings

import com.omnix.assistant.data.preferences.SettingsDataStore
import com.omnix.assistant.testing.MainDispatcherRule
import com.omnix.assistant.voice.wakeword.WakeWordConfig
import com.omnix.assistant.voice.wakeword.WakeWordEngine
import com.omnix.assistant.voice.wakeword.personal.PersonalWakeStore
import com.omnix.assistant.voice.wakeword.personal.WakeTrainer
import com.omnix.assistant.voice.wakeword.phrase.WakeEngineKind
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    private val wakeConfig = MutableStateFlow(WakeWordConfig())
    private val settings = mockk<SettingsDataStore>(relaxed = true).also {
        every { it.wakeWordConfig } returns wakeConfig
    }

    private fun viewModel(engineRunning: Boolean = true): WakeTrainingViewModel {
        every { engine.isRunning() } returns engineRunning
        return WakeTrainingViewModel(trainer, store, engine, settings)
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

    @Test
    fun `personal filter is shown as active only for the legacy model`() =
        runTest(mainDispatcher.dispatcher) {
            val vm = viewModel()
            advanceUntilIdle()
            assertFalse(vm.state.value.filterActive)

            wakeConfig.value = WakeWordConfig(engine = WakeEngineKind.LEGACY_OMNI)
            advanceUntilIdle()
            assertTrue(vm.state.value.filterActive)
        }
}
