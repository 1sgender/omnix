package com.omnix.assistant.voice.orchestrator

import android.content.Context
import android.speech.SpeechRecognizer
import com.omnix.assistant.R
import com.omnix.assistant.agent.executor.ToolExecutor
import com.omnix.assistant.agent.metrics.VoiceLatencyMetrics
import com.omnix.assistant.agent.translator.LiveTranslatorEngine
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.domain.models.PromptExecutionResult
import com.omnix.assistant.domain.models.VoiceAssistantState
import com.omnix.assistant.domain.models.VoiceSettings
import com.omnix.assistant.domain.usecases.GetSettingsUseCase
import com.omnix.assistant.domain.usecases.SendPromptUseCase
import com.omnix.assistant.voice.audio.BluetoothAudioRouter
import com.omnix.assistant.voice.audio.SoftChime
import com.omnix.assistant.voice.stt.SpeechRecognitionEvent
import com.omnix.assistant.voice.stt.SpeechRecognizerManager
import com.omnix.assistant.voice.tts.TextToSpeechManager
import com.omnix.assistant.voice.tts.TtsState
import com.omnix.assistant.voice.wakeword.WakeWordDetection
import com.omnix.assistant.voice.wakeword.WakeWordEngine
import com.omnix.assistant.voice.wakeword.WakeWordEngineError
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.Runs
import io.mockk.unmockkObject
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * W07: микрофонный хэндофф neural wake word <-> STT.
 *
 * detection → engine.stop() → chime → STT на КОМАНДУ (STT-верификация удалена);
 * дубликаты в не-STANDBY игнорируются; фатальные ошибки движка видны пользователю;
 * возврат в STANDBY перезапускает движок. Android-методы безопасны:
 * testOptions.isReturnDefaultValues=true, ToneGenerator обёрнут в try/catch.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WakeWordHandoffTest {

    private lateinit var context: Context
    private lateinit var engine: WakeWordEngine
    private lateinit var stt: SpeechRecognizerManager
    private lateinit var tts: TextToSpeechManager
    private lateinit var bluetooth: BluetoothAudioRouter
    private lateinit var sendPrompt: SendPromptUseCase
    private lateinit var getSettings: GetSettingsUseCase
    private lateinit var toolExecutor: ToolExecutor
    private lateinit var translator: LiveTranslatorEngine
    private lateinit var latency: VoiceLatencyMetrics

    private lateinit var detections: MutableSharedFlow<WakeWordDetection>
    private lateinit var engineErrors: MutableSharedFlow<WakeWordEngineError>
    private lateinit var ttsStates: MutableStateFlow<TtsState>
    private lateinit var speech: MutableStateFlow<SpeechRecognitionEvent>
    private lateinit var orchestrator: VoiceInteractionOrchestrator

    @Before
    fun setUp() {
        context = mockk()
        engine = mockk()
        stt = mockk()
        tts = mockk()
        bluetooth = mockk()
        sendPrompt = mockk()
        getSettings = mockk()
        toolExecutor = mockk()
        translator = mockk()
        latency = mockk()

        // replay=1 как в проде (там extraBufferCapacity): событие переживает
        // подписку коллектора. Строгие проверки ниже — режим и verify вызовов.
        detections = MutableSharedFlow(replay = 1)
        engineErrors = MutableSharedFlow(replay = 1)

        every { context.getString(any()) } returns ""
        every { engine.detections } returns detections
        every { engine.errors } returns engineErrors
        speech = MutableStateFlow(SpeechRecognitionEvent.Idle)
        every { stt.speechState } returns speech
        every { stt.audioLevel } returns MutableStateFlow(0f)
        ttsStates = MutableStateFlow(TtsState.Idle)
        every { tts.ttsState } returns ttsStates
        every { engine.start() } just Runs
        every { engine.stop() } just Runs
        every { engine.resetDetectionSeries() } just Runs
        every { stt.startListening() } just Runs
        every { stt.stopListening() } just Runs
        every { stt.soundBackInMs() } returns 0L
        every { stt.isDictating } returns false
        every { bluetooth.routeAudioToSpeaker() } just Runs
        every { bluetooth.restoreDefaultRouting() } just Runs
        // Маршрут ожидания «Омни» (StandbyMediaRoute): без наушников — обычный режим.
        every { bluetooth.routeAudioToEarbud() } just Runs
        every { bluetooth.checkHeadsetConnection() } returns false
        every { bluetooth.isHeadsetConnected() } returns false
        coEvery { bluetooth.isMediaPlaying() } returns false
        coEvery { bluetooth.awaitRouted() } just Runs
        every { toolExecutor.clearPendingConfirmation() } just Runs
        coEvery { sendPrompt.getReady(any()) } just Runs
        coEvery { sendPrompt.checkEarly(any()) } just Runs
        coEvery { sendPrompt.prepareAnswer(any()) } just Runs
        every { sendPrompt.expectsDictation() } returns false
        every { tts.getReady() } just Runs
        every { bluetooth.isHeadsetPlugged } returns MutableStateFlow(false)
        every { getSettings() } returns flowOf(VoiceSettings())
        // Часы в тестах стоят, а сигнал один на всё приложение: без подмены он «звучал» бы вечно.
        mockkObject(SoftChime)
        every { SoftChime.play(any(), any()) } just Runs
        every { SoftChime.leftMs() } returns 0L
    }

    @After
    fun tearDown() {
        unmockkObject(SoftChime)
        Dispatchers.resetMain()
    }

    /**
     * Оркестратор конструируется ВНУТРИ runTest после setMain(testScheduler):
     * его коллекторы встают на тот же шедулер, что прокачивает runCurrent().
     * Конструирование в @Before вешало их на чужой шедулер — tryEmit терялся.
     */
    private fun TestScope.buildOrchestrator(
        headsetGate: com.omnix.assistant.agent.decision.VoiceHeadsetGate =
            com.omnix.assistant.agent.decision.VoiceHeadsetGate.OPEN
    ) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        orchestrator = VoiceInteractionOrchestrator(
            context,
            engine,
            stt,
            tts,
            bluetooth,
            sendPrompt,
            getSettings,
            toolExecutor,
            translator,
            latency,
            voiceHeadsetGate = headsetGate,
        )
    }

    /** 14.12: без наушников OMNIX голос закрыт — «Омни» и кнопка наушника не слушают. */
    @Test
    fun `without OMNIX earbuds voice stays closed`() = runTest {
        buildOrchestrator(headsetGate = { false })
        runCurrent()
        orchestrator.startServicePipeline()
        runCurrent()

        assertEquals(OrchestratorMode.PAUSED_CALL_OR_SLEEP, orchestrator.currentMode.value)
        val state = orchestrator.assistantState.value
        assertTrue("ожидалась ошибка наушников: $state", state is VoiceAssistantState.Error && state.kind == com.omnix.assistant.domain.models.VoiceErrorKind.HEADSET)

        assertTrue(detections.tryEmit(WakeWordDetection("Omni", 0.9f, 12345L)))
        runCurrent()
        orchestrator.activateFromHeadsetButton()
        runCurrent()

        assertEquals(OrchestratorMode.PAUSED_CALL_OR_SLEEP, orchestrator.currentMode.value)
        verify(exactly = 0) { stt.startListening() }
        // Остановить сервис: перепроверка наушников не должна жить после теста.
        every { tts.stop() } just Runs
        orchestrator.stopServicePipeline()
    }

    @Test
    fun `detection в STANDBY останавливает движок и стартует STT на команду`() = runTest {
        buildOrchestrator()
        runCurrent()
        assertTrue(detections.tryEmit(WakeWordDetection("Omni", 0.9f, 12345L)))
        runCurrent()

        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        verify { engine.stop() }
        verify { stt.startListening() }
    }

    /** Человек диктует сообщение в чат, и в нём есть слово «Омни»: ввод не обрывается. */
    @Test
    fun `имя в диктуемом сообщении не вызывает ассистента`() = runTest {
        every { stt.isDictating } returns true
        buildOrchestrator()
        runCurrent()
        assertTrue(detections.tryEmit(WakeWordDetection("Omni", 0.9f, 12345L)))
        runCurrent()

        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
        verify(exactly = 0) { stt.startListening() }
    }

    @Test
    fun `долгое нажатие на наушник в STANDBY сразу слушает команду`() = runTest {
        buildOrchestrator()
        every { latency.nowMs() } returns 0L
        runCurrent()
        orchestrator.startServicePipeline()
        runCurrent()

        orchestrator.activateFromHeadsetButton()
        runCurrent()

        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        verify { engine.stop() }
        verify(exactly = 1) { stt.startListening() }
    }

    /** 26.12: первые слова команды не должны уйти в микрофон телефона, пока включается наушник. */
    @Test
    fun `с наушниками запись команды начинается, когда готов их микрофон`() = runTest {
        every { bluetooth.isHeadsetConnected() } returns true
        val micReady = CompletableDeferred<Boolean>()
        coEvery { bluetooth.awaitEarbudMic(any()) } coAnswers { micReady.await() }
        buildOrchestrator()
        every { latency.nowMs() } returns 0L
        runCurrent()
        orchestrator.startServicePipeline()
        runCurrent()

        orchestrator.activateFromHeadsetButton()
        runCurrent()
        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        verify(exactly = 0) { stt.startListening() }

        micReady.complete(true)
        runCurrent()
        verify(exactly = 1) { stt.startListening() }
        every { tts.stop() } just Runs
        orchestrator.stopServicePipeline()
    }

    /** 26.12: сигнал «слушаю» начинался до переключения наушника на микрофон и обрывался на середине. */
    @Test
    fun `с наушниками сигнал звучит после включения их микрофона`() = runTest {
        every { bluetooth.isHeadsetConnected() } returns true
        val micReady = CompletableDeferred<Boolean>()
        coEvery { bluetooth.awaitEarbudMic(any()) } coAnswers { micReady.await() }
        buildOrchestrator()
        every { latency.nowMs() } returns 0L
        runCurrent()
        orchestrator.startServicePipeline()
        runCurrent()

        orchestrator.activateFromHeadsetButton()
        runCurrent()
        verify(exactly = 0) { SoftChime.play(any(), any()) }

        micReady.complete(true)
        runCurrent()
        verifyOrder {
            bluetooth.routeAudioToEarbud()
            SoftChime.play(any(), any())
            stt.startListening()
        }
        verify(exactly = 1) { SoftChime.play(any(), any()) }
        every { tts.stop() } just Runs
        orchestrator.stopServicePipeline()
    }

    private fun verifyChimes(count: Int, samples: ShortArray) =
        verify(exactly = count) { SoftChime.play(match { it.contentEquals(samples) }, any()) }

    private fun TestScope.listenToCommand() {
        buildOrchestrator()
        every { latency.nowMs() } returns 0L
        every { tts.stop() } just Runs
        runCurrent()
        orchestrator.startServicePipeline()
        runCurrent()
        verifyChimes(0, SoftChime.stopped())
        orchestrator.activateFromHeadsetButton()
        runCurrent()
        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        verifyChimes(1, SoftChime.wake())
    }

    /** Просьба владельца 26.12: слышно, что OMNIX перестал слушать. Наушники переключаются после сигнала. */
    @Test
    fun `промолчали — звучит «больше не слушаю», и только потом меняется маршрут`() = runTest {
        every { bluetooth.isHeadsetConnected() } returns true
        every { bluetooth.checkHeadsetConnection() } returns true
        coEvery { bluetooth.awaitEarbudMic(any()) } returns true
        listenToCommand()
        clearMocks(bluetooth, answers = false)
        every { SoftChime.leftMs() } returns 400L

        speech.value = SpeechRecognitionEvent.RecognitionError("", SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        advanceTimeBy(301)
        runCurrent()
        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
        verifyChimes(1, SoftChime.stopped())
        verify(exactly = 0) { bluetooth.routeAudioToEarbud() }

        advanceTimeBy(400)
        runCurrent()
        verify(exactly = 1) { bluetooth.routeAudioToEarbud() }
        orchestrator.stopServicePipeline()
    }

    @Test
    fun `команда принята — звучит «больше не слушаю», когда вернётся громкость`() = runTest {
        coEvery { sendPrompt(any(), any(), any(), any(), any(), any(), any()) } coAnswers { awaitCancellation() }
        listenToCommand()
        every { stt.soundBackInMs() } returns 450L

        speech.value = SpeechRecognitionEvent.FinalResult("расскажи о Луне")
        advanceTimeBy(449)
        runCurrent()
        assertEquals(OrchestratorMode.AI_THINKING, orchestrator.currentMode.value)
        verifyChimes(0, SoftChime.stopped())
        advanceTimeBy(2)
        runCurrent()
        verifyChimes(1, SoftChime.stopped())
        orchestrator.stopServicePipeline()
    }

    @Test
    fun `на «стоп» звучит только сигнал отмены`() = runTest {
        listenToCommand()
        speech.value = SpeechRecognitionEvent.FinalResult("стоп")
        runCurrent()
        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
        verifyChimes(1, SoftChime.cancel())
        verifyChimes(0, SoftChime.stopped())
        orchestrator.stopServicePipeline()
    }

    /** Ответ «играет ли музыка» пришёл, когда человек уже говорит: наушник не отбираем. */
    @Test
    fun `поздний ответ о музыке не сбивает маршрут начатой команды`() = runTest {
        every { bluetooth.isHeadsetConnected() } returns true
        every { bluetooth.checkHeadsetConnection() } returns true
        coEvery { bluetooth.awaitEarbudMic(any()) } returns true
        val playing = CompletableDeferred<Boolean>()
        coEvery { bluetooth.isMediaPlaying() } coAnswers { playing.await() }
        buildOrchestrator()
        every { latency.nowMs() } returns 0L
        runCurrent()
        orchestrator.startServicePipeline()
        runCurrent()
        orchestrator.activateFromHeadsetButton()
        runCurrent()

        playing.complete(true)
        runCurrent()
        verify(exactly = 0) { bluetooth.routeAudioToSpeaker() }
        verify(exactly = 1) { stt.startListening() }
        every { tts.stop() } just Runs
        orchestrator.stopServicePipeline()
    }

    /** Играет видео — ожидание «Омни» снимает режим звонка, звук в наушниках остаётся полным. */
    @Test
    fun `в ожидании при звучащем видео маршрут обычный`() = runTest {
        every { bluetooth.isHeadsetConnected() } returns true
        every { bluetooth.checkHeadsetConnection() } returns true
        coEvery { bluetooth.isMediaPlaying() } returns true
        buildOrchestrator()
        runCurrent()
        orchestrator.startServicePipeline()
        runCurrent()

        verify(exactly = 1) { bluetooth.routeAudioToSpeaker() }
        every { tts.stop() } just Runs
        orchestrator.stopServicePipeline()
    }

    @Test
    fun `кнопка наушника при выключенном ассистенте ничего не делает`() = runTest {
        buildOrchestrator()
        runCurrent()

        orchestrator.activateFromHeadsetButton()
        runCurrent()

        verify(exactly = 0) { stt.startListening() }
    }

    @Test
    fun `дубликат детекции вне STANDBY игнорируется`() = runTest {
        buildOrchestrator()
        runCurrent()
        assertTrue(detections.tryEmit(WakeWordDetection("Omni", 0.9f, 12345L)))
        runCurrent()
        assertTrue(detections.tryEmit(WakeWordDetection("Omni", 0.95f, 12400L)))
        runCurrent()

        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        verify(exactly = 1) { stt.startListening() }
        verify(exactly = 1) { engine.stop() }
    }

    @Test
    fun `ModelMissing показывает ошибку ассистента`() = runTest {
        buildOrchestrator()
        runCurrent()
        assertTrue(engineErrors.tryEmit(WakeWordEngineError.ModelMissing("wakeword/x.onnx")))
        runCurrent()

        assertTrue(orchestrator.assistantState.value is VoiceAssistantState.Error)
    }

    @Test
    fun `сбой инференса показывает ошибку ассистента`() = runTest {
        buildOrchestrator()
        runCurrent()
        assertTrue(engineErrors.tryEmit(WakeWordEngineError.InferenceFailed("OrtException")))
        runCurrent()

        assertTrue(orchestrator.assistantState.value is VoiceAssistantState.Error)
    }

    @Test
    fun `занятый микрофон показывает ошибку ассистента`() = runTest {
        buildOrchestrator()
        runCurrent()
        assertTrue(engineErrors.tryEmit(WakeWordEngineError.MicrophoneUnavailable))
        runCurrent()

        assertTrue(orchestrator.assistantState.value is VoiceAssistantState.Error)
    }

    @Test
    fun `возврат в STANDBY после активации перезапускает движок`() = runTest {
        buildOrchestrator()
        every { bluetooth.checkHeadsetConnection() } returns true
        every { bluetooth.isHeadsetConnected() } returns false
        runCurrent()

        orchestrator.startServicePipeline()
        runCurrent()

        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
        verify { engine.start() }
    }

    @Test
    fun `фраза чата в STANDBY не оставляет движок выключенным`() = runTest {
        buildOrchestrator()
        every { bluetooth.checkHeadsetConnection() } returns true
        every { bluetooth.isHeadsetConnected() } returns false
        runCurrent()
        orchestrator.startServicePipeline()
        runCurrent()
        verify(exactly = 1) { engine.start() }

        // Чат озвучивает ответ через тот же синтезатор: движок гасится на время речи…
        ttsStates.value = TtsState.Speaking
        runCurrent()
        verify(exactly = 1) { engine.stop() }

        // …и включается снова, когда фраза закончилась.
        ttsStates.value = TtsState.Done
        runCurrent()
        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
        verify(exactly = 2) { engine.start() }

        // Прерванная фраза (stop → Ready) — тоже.
        ttsStates.value = TtsState.Speaking
        runCurrent()
        ttsStates.value = TtsState.Ready
        runCurrent()
        verify(exactly = 3) { engine.start() }
    }

    /**
     * Ассистент включён, кнопкой наушника начат запрос и распознана команда «погода»;
     * дальше всё зависит от того, что ответит [sendPrompt] (замокать до вызова).
     */
    private fun TestScope.askWeather() {
        every { latency.nowMs() } returns 0L
        every { latency.record(any(), any(), any()) } just Runs
        every { tts.stop() } just Runs
        every { tts.speak(any(), any(), any(), any(), any()) } just Runs
        every { tts.isBusy() } returns false
        runCurrent()
        orchestrator.startServicePipeline()
        runCurrent()
        orchestrator.activateFromHeadsetButton()
        runCurrent()
        speech.value = SpeechRecognitionEvent.FinalResult("погода")
        runCurrent()
    }

    private fun TestScope.driveToSpeaking() {
        coEvery { sendPrompt(any(), any(), any(), any(), any(), any(), any()) } returns
            Resource.Success(PromptExecutionResult.DirectAnswer("Солнечно"))
        askWeather()
        assertEquals(OrchestratorMode.TTS_SPEAKING, orchestrator.currentMode.value)
    }

    private fun TestScope.driveToThinking() {
        coEvery { sendPrompt(any(), any(), any(), any(), any(), any(), any()) } coAnswers { awaitCancellation() }
        askWeather()
        assertEquals(OrchestratorMode.AI_THINKING, orchestrator.currentMode.value)
    }

    private fun TestScope.driveToFollowUpWindow() {
        driveToSpeaking()
        ttsStates.value = TtsState.Done
        runCurrent()
        assertEquals(OrchestratorMode.CONTINUOUS_CONVERSATION, orchestrator.currentMode.value)
    }

    @Test
    fun `кнопка наушника перебивает ответ и слушает новую команду`() = runTest {
        buildOrchestrator()
        driveToSpeaking()

        orchestrator.activateFromHeadsetButton()
        runCurrent()

        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        verify(atLeast = 2) { tts.stop() }
        verify(exactly = 2) { stt.startListening() }
    }

    @Test
    fun `кнопка наушника во время раздумий отменяет запрос и слушает`() = runTest {
        buildOrchestrator()
        driveToThinking()

        orchestrator.activateFromHeadsetButton()
        runCurrent()

        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        verify(exactly = 2) { stt.startListening() }
    }

    @Test
    fun `кнопка наушника в окне продолжения начинает новую команду`() = runTest {
        buildOrchestrator()
        driveToFollowUpWindow()

        orchestrator.activateFromHeadsetButton()
        runCurrent()

        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        verify(exactly = 3) { stt.startListening() }
    }

    @Test
    fun `тап по ядру во время ответа останавливает OMNIX`() = runTest {
        buildOrchestrator()
        driveToSpeaking()

        orchestrator.toggleListeningFromUi()
        runCurrent()

        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
        verify(atLeast = 2) { tts.stop() }
    }

    @Test
    fun `тап по ядру во время раздумий отменяет запрос`() = runTest {
        buildOrchestrator()
        driveToThinking()

        orchestrator.toggleListeningFromUi()
        runCurrent()

        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
    }

    @Test
    fun `тап по ядру в окне продолжения выключает прослушивание`() = runTest {
        buildOrchestrator()
        driveToFollowUpWindow()

        orchestrator.toggleListeningFromUi()
        runCurrent()

        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
    }

    /** Ассистент включён, кнопкой наушника начат запрос: OMNIX слушает команду. */
    private fun TestScope.startListeningForCommand() {
        every { latency.nowMs() } returns 0L
        every { tts.stop() } just Runs
        runCurrent()
        orchestrator.startServicePipeline()
        runCurrent()
        orchestrator.activateFromHeadsetButton()
        runCurrent()
        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
    }

    @Test
    fun `одно «Омни» с паузой не уходит в ИИ как запрос`() = runTest {
        buildOrchestrator()
        startListeningForCommand()

        speech.value = SpeechRecognitionEvent.PartialResult("Омни")
        runCurrent()
        advanceTimeBy(3_000L)
        runCurrent()

        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        coVerify(exactly = 0) { sendPrompt(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `«Стоп» с точкой в конце отменяет команду без запроса к ИИ`() = runTest {
        buildOrchestrator()
        startListeningForCommand()

        speech.value = SpeechRecognitionEvent.FinalResult("Стоп.")
        runCurrent()

        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
        coVerify(exactly = 0) { sendPrompt(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `полная команда уходит через полсекунды тишины`() = runTest {
        buildOrchestrator()
        coEvery { sendPrompt(any(), any(), any(), any(), any(), any(), any()) } coAnswers { awaitCancellation() }
        startListeningForCommand()

        speech.value = SpeechRecognitionEvent.PartialResult("выключи фонарик")
        advanceTimeBy(300L)
        runCurrent()
        coVerify(exactly = 1) { sendPrompt.checkEarly("выключи фонарик") }
        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        advanceTimeBy(400L)
        runCurrent()
        assertEquals(OrchestratorMode.AI_THINKING, orchestrator.currentMode.value)
    }

    @Test
    fun `незаконченная фраза ждёт прежние две с половиной секунды`() = runTest {
        buildOrchestrator()
        coEvery { sendPrompt(any(), any(), any(), any(), any(), any(), any()) } coAnswers { awaitCancellation() }
        startListeningForCommand()

        speech.value = SpeechRecognitionEvent.PartialResult("напомни мне вечером")
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        coVerify(exactly = 0) { sendPrompt.checkEarly(any()) }

        advanceTimeBy(600L)
        runCurrent()
        assertEquals(OrchestratorMode.AI_THINKING, orchestrator.currentMode.value)
    }

    // ------------------------------------------------ отвечать втрое быстрее (26.12)

    private val question = "какая столица Франции"

    @Test
    fun `пока человек говорит, готовятся связь и голос`() = runTest {
        buildOrchestrator()
        startListeningForCommand()
        coVerify(exactly = 1) { sendPrompt.getReady(com.omnix.assistant.agent.decision.RequestSource.VOICE) }
        verify(exactly = 1) { tts.getReady() }
    }

    @Test
    fun `на законченный вопрос ИИ отвечает уже во время паузы`() = runTest {
        buildOrchestrator()
        var stopped = false
        coEvery { sendPrompt.prepareAnswer(any()) } coAnswers {
            try { awaitCancellation() } finally { stopped = true }
        }
        coEvery { sendPrompt(any(), any(), any(), any(), any(), any(), any()) } coAnswers { awaitCancellation() }
        startListeningForCommand()

        speech.value = SpeechRecognitionEvent.PartialResult(question)
        advanceTimeBy(600L)
        runCurrent()
        coVerify(exactly = 0) { sendPrompt.prepareAnswer(any()) }
        advanceTimeBy(150L)
        runCurrent()
        coVerify(exactly = 1) { sendPrompt.prepareAnswer(question) }
        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)

        advanceTimeBy(500L)
        runCurrent()
        assertEquals(OrchestratorMode.AI_THINKING, orchestrator.currentMode.value)
        assertFalse("ответ, который вот-вот придёт, не бросают", stopped)
    }

    @Test
    fun `человек замолчал — вопрос уходит раньше, а команда не ждёт заново`() = runTest {
        buildOrchestrator()
        coEvery { sendPrompt(any(), any(), any(), any(), any(), any(), any()) } coAnswers { awaitCancellation() }
        startListeningForCommand()

        speech.value = SpeechRecognitionEvent.PartialResult(question)
        advanceTimeBy(400L)
        speech.value = SpeechRecognitionEvent.PartialResult(question, quietMs = 300)
        advanceTimeBy(250L)
        runCurrent()
        coVerify(exactly = 1) { sendPrompt.prepareAnswer(question) }
        advanceTimeBy(600L)
        runCurrent()
        assertEquals("вдох посреди вопроса — ещё не конец", OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(OrchestratorMode.AI_THINKING, orchestrator.currentMode.value)
    }

    /** Слабый телефон читает слова раз в две секунды: пока человек говорит, короткой паузы быть не может. */
    @Test
    fun `пока человек говорит, вопрос не обрывается на середине`() = runTest {
        buildOrchestrator()
        startListeningForCommand()

        speech.value = SpeechRecognitionEvent.PartialResult(question, quietMs = 0)
        advanceTimeBy(2_300L)
        runCurrent()
        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        coVerify(exactly = 0) { sendPrompt.prepareAnswer(any()) }

        speech.value = SpeechRecognitionEvent.PartialResult("$question и Италии", quietMs = 700)
        advanceTimeBy(100L)
        runCurrent()
        coVerify(exactly = 1) { sendPrompt.prepareAnswer("$question и Италии") }
        speech.value = SpeechRecognitionEvent.PartialResult("$question и Италии", quietMs = 0)
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals("заговорил снова", OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
    }

    @Test
    fun `подтверждённая тишина не продлевает паузу после команды`() = runTest {
        buildOrchestrator()
        coEvery { sendPrompt(any(), any(), any(), any(), any(), any(), any()) } coAnswers { awaitCancellation() }
        startListeningForCommand()

        speech.value = SpeechRecognitionEvent.PartialResult("выключи фонарик")
        advanceTimeBy(400L)
        speech.value = SpeechRecognitionEvent.PartialResult("выключи фонарик", quietMs = 300)
        advanceTimeBy(250L)
        runCurrent()
        assertEquals(OrchestratorMode.AI_THINKING, orchestrator.currentMode.value)
    }

    @Test
    fun `паузы посреди мысли не сжигают дневной лимит`() = runTest {
        buildOrchestrator()
        startListeningForCommand()

        listOf("какая столица Франции", "Какая столица Франции?", "какая столица Франции и", "какая столица Франции и Италии",
            "какая столица Франции и Италии сейчас", "какая столица Франции и Италии сейчас зимой").forEach { words ->
            speech.value = SpeechRecognitionEvent.PartialResult(words)
            advanceTimeBy(1_000L)
            runCurrent()
        }
        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        coVerify(exactly = 2) { sendPrompt.prepareAnswer(any()) }
    }

    @Test
    fun `текст сообщения договаривают спокойно, даже если он похож на вопрос`() = runTest {
        buildOrchestrator()
        every { sendPrompt.expectsDictation() } returns true
        startListeningForCommand()

        speech.value = SpeechRecognitionEvent.PartialResult("когда ты приедешь")
        advanceTimeBy(2_200L)
        runCurrent()
        assertEquals(OrchestratorMode.LISTENING_USER_QUERY, orchestrator.currentMode.value)
        coVerify(exactly = 0) { sendPrompt.prepareAnswer(any()) }
    }

    @Test
    fun `отмена на паузе после промежуточного текста не уходит в ИИ`() = runTest {
        buildOrchestrator()
        startListeningForCommand()

        speech.value = SpeechRecognitionEvent.PartialResult("Омни, cancel")
        runCurrent()
        advanceTimeBy(3_000L)
        runCurrent()

        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
        coVerify(exactly = 0) { sendPrompt(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `сбой распознавания после «Омни» озвучивается, а не молча уходит в ожидание`() = runTest {
        buildOrchestrator()
        every { tts.speak(any(), any(), any(), any(), any()) } just Runs
        startListeningForCommand()

        speech.value = SpeechRecognitionEvent.RecognitionError("Нет интернета.", SpeechRecognizer.ERROR_NETWORK)
        runCurrent()

        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
        // Тип сбоя приходит вместе с ошибкой — Главная показывает «нет сети» на любом языке.
        assertEquals(
            VoiceAssistantState.Error("Нет интернета.", kind = com.omnix.assistant.domain.models.VoiceErrorKind.NETWORK),
            orchestrator.assistantState.value
        )
        assertEquals("Нет интернета.", orchestrator.lastAnswer.value)
        verify(exactly = 1) { tts.speak("Нет интернета.", any(), any(), any(), any()) }

        // Сообщение не висит на экране вечно — ядро возвращается в покой.
        advanceTimeBy(6_000L)
        runCurrent()
        assertEquals(VoiceAssistantState.Idle, orchestrator.assistantState.value)
    }

    @Test
    fun `тишина после «Омни» по-прежнему без голосового сообщения`() = runTest {
        buildOrchestrator()
        every { tts.speak(any(), any(), any(), any(), any()) } just Runs
        startListeningForCommand()

        speech.value = SpeechRecognitionEvent.RecognitionError("", SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        runCurrent()
        advanceTimeBy(500L)
        runCurrent()

        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
        verify(exactly = 0) { tts.speak(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `ошибка ИИ звучит своим текстом без русского «Ошибка»`() = runTest {
        buildOrchestrator()
        coEvery { sendPrompt(any(), any(), any(), any(), any(), any(), any()) } returns
            Resource.Error(IllegalStateException("boom"), "Server unavailable")
        askWeather()

        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
        assertEquals(VoiceAssistantState.Error("Server unavailable"), orchestrator.assistantState.value)
        verify(exactly = 1) { tts.speak("Server unavailable", any(), any(), any(), any()) }
    }

    @Test
    fun `исключение в запросе к ИИ не оставляет «Думаю» навсегда`() = runTest {
        buildOrchestrator()
        every { context.getString(R.string.oshibka_svyazi_s_ai) } returns "AI unreachable"
        coEvery { sendPrompt(any(), any(), any(), any(), any(), any(), any()) } throws IllegalStateException("db")
        askWeather()

        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
        assertEquals(VoiceAssistantState.Error("AI unreachable"), orchestrator.assistantState.value)
        verify(exactly = 1) { tts.speak("AI unreachable", any(), any(), any(), any()) }
    }

    @Test
    fun `ответа ИИ нет слишком долго — OMNIX говорит об этом и возвращается в ожидание`() = runTest {
        buildOrchestrator()
        every { context.getString(R.string.voice_answer_timeout) } returns "Too slow"
        driveToThinking()

        advanceTimeBy(40_000L)
        runCurrent()
        assertEquals(OrchestratorMode.AI_THINKING, orchestrator.currentMode.value)

        advanceTimeBy(6_000L)
        runCurrent()
        assertEquals(OrchestratorMode.STANDBY_WAKE_WORD, orchestrator.currentMode.value)
        assertEquals(VoiceAssistantState.Error("Too slow"), orchestrator.assistantState.value)
        verify(exactly = 1) { tts.speak("Too slow", any(), any(), any(), any()) }
    }

    @Test
    fun `страж «Думаю» не обрывает ответ, который уже звучит по предложениям`() = runTest {
        buildOrchestrator()
        every { tts.speakQueued(any(), any(), any(), any()) } just Runs
        coEvery { sendPrompt(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            arg<((String) -> Unit)?>(6)?.invoke("Первое предложение.")
            awaitCancellation()
        }
        askWeather()

        advanceTimeBy(60_000L)
        runCurrent()

        assertEquals(OrchestratorMode.AI_THINKING, orchestrator.currentMode.value)
        verify(exactly = 1) { tts.speakQueued("Первое предложение.", any(), any(), any()) }
        verify(exactly = 0) { tts.speak(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `конец фразы при выключенном ассистенте движок не включает`() = runTest {
        buildOrchestrator()
        runCurrent()

        ttsStates.value = TtsState.Speaking
        runCurrent()
        ttsStates.value = TtsState.Done
        runCurrent()

        verify(exactly = 0) { engine.start() }
    }
}
