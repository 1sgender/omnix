package com.omnix.assistant.voice.orchestrator

import com.omnix.assistant.R
import android.content.Context
import android.media.ToneGenerator
import com.omnix.assistant.voice.audio.Haptics
import com.omnix.assistant.voice.audio.SoftChime
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.util.Log
import com.omnix.assistant.core.request.RequestIds
import com.omnix.assistant.agent.decision.PrivacyClassification
import com.omnix.assistant.agent.decision.PrivacyClassifier
import com.omnix.assistant.agent.decision.PrivacyContent
import com.omnix.assistant.agent.decision.PrivacyReason
import com.omnix.assistant.agent.decision.PrivacyLevel
import com.omnix.assistant.agent.decision.RequestSource
import com.omnix.assistant.agent.metrics.VoiceLatencyMetrics
import com.omnix.assistant.agent.executor.ConfirmationOwner
import com.omnix.assistant.agent.executor.ToolExecutor
import com.omnix.assistant.agent.fast.CommandPace
import com.omnix.assistant.agent.fast.FastCommandRouter
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.translator.LiveEarSession
import com.omnix.assistant.agent.translator.LiveInterpretCommand
import com.omnix.assistant.agent.translator.LiveTranslatorEngine
import com.omnix.assistant.agent.translator.TranslationLanguages
import com.omnix.assistant.core.locale.AppLanguage
import com.omnix.assistant.voice.live.LiveAudioCapture
import com.omnix.assistant.voice.live.LiveMicMode
import com.omnix.assistant.voice.live.PcmPipeFeeder
import com.omnix.assistant.voice.conversation.TranslatorScreenRequest
import com.omnix.assistant.voice.bargein.BargeInListener
import com.omnix.assistant.voice.bargein.BargeInPhrases
import com.omnix.assistant.voice.bargein.ResumePoint
import com.omnix.assistant.agent.translator.EchoGuard
import com.omnix.assistant.core.confirmation.ConfirmationIntent
import com.omnix.assistant.core.crash.CrashCapture
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.domain.models.PromptExecutionResult
import com.omnix.assistant.domain.models.VoiceAssistantState
import com.omnix.assistant.domain.models.VoiceErrorKind
import com.omnix.assistant.domain.usecases.GetSettingsUseCase
import com.omnix.assistant.domain.usecases.SendPromptUseCase
import com.omnix.assistant.voice.audio.BluetoothAudioRouter
import com.omnix.assistant.voice.stt.AsrPostProcessor
import com.omnix.assistant.core.permission.AppVisibility
import com.omnix.assistant.core.permission.PermissionPrompts
import com.omnix.assistant.core.permission.PermissionRequestNotifier
import com.omnix.assistant.core.permission.PermissionTexts
import com.omnix.assistant.voice.stt.SpeechRecognitionEvent
import com.omnix.assistant.voice.stt.SpeechRecognizerManager
import com.omnix.assistant.voice.tts.TextToSpeechManager
import com.omnix.assistant.voice.tts.TtsState
import com.omnix.assistant.voice.wakeword.WakeWordDetection
import com.omnix.assistant.voice.wakeword.WakeWordEngine
import com.omnix.assistant.voice.wakeword.WakeWordEngineError
import com.omnix.assistant.voice.wakeword.WakeWordExtractor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

enum class OrchestratorMode {
    STANDBY_WAKE_WORD,        // Ожидание «Джарвис»
    LISTENING_USER_QUERY,     // Запись голоса
    CONTINUOUS_CONVERSATION,  // Диалоговое окно (без повтора «Джарвис»)
    AI_THINKING,              // Запрос AI / Fast Router
    TTS_SPEAKING,             // Озвучивание ответа
    AWAITING_CONFIRMATION,    // Ожидание голосового подтверждения действия (Да/Нет)
    AWAITING_PRIVACY_CONSENT, // C-02: ожидание согласия на отправку приватного запроса в облако
    LIVE_EAR_INTERPRETER,     // Непрерывный синхронный перевод речи собеседника прямо в ухо
    PAUSED_CALL_OR_SLEEP      // Пауза
}

@Singleton
class VoiceInteractionOrchestrator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val wakeWordEngine: WakeWordEngine,
    private val speechRecognizerManager: SpeechRecognizerManager,
    private val textToSpeechManager: TextToSpeechManager,
    private val bluetoothAudioRouter: BluetoothAudioRouter,
    private val sendPromptUseCase: SendPromptUseCase,
    private val getSettingsUseCase: GetSettingsUseCase,
    private val toolExecutor: ToolExecutor,
    private val translatorEngine: LiveTranslatorEngine,
    private val latencyMetrics: VoiceLatencyMetrics,
    private val planContinuation: com.omnix.assistant.agent.engine.PlanContinuation =
        com.omnix.assistant.agent.engine.PlanContinuation(),
    /** Голос только с наушниками OMNIX (14.12); в проде — ClipVoiceHeadsetGate. */
    private val voiceHeadsetGate: com.omnix.assistant.agent.decision.VoiceHeadsetGate =
        com.omnix.assistant.agent.decision.VoiceHeadsetGate.OPEN,
    /** Идёт ли переписка вместо пользователя: «стоп» тогда заканчивает её. */
    private val autoChat: com.omnix.assistant.agent.messages.autochat.AutoChatState =
        com.omnix.assistant.agent.messages.autochat.AutoChatState(),
    /** Законченную команду выполняем быстрее, чем фразу, которую ещё могут продолжить. */
    private val commandPace: CommandPace = CommandPace(FastCommandRouter())
) {
    companion object {
        private const val TAG = "VoiceOrchestrator"

        /** Пока голос закрыт без наушников OMNIX: как часто перепроверять (привязка пары идёт с сервера). */
        private const val HEADSET_RECHECK_MS = 3_000L
        private const val HEADSET_RECHECK_ATTEMPTS = 40
        
        /** Слова не меняются столько — спрашиваем ИИ о команде, не дожидаясь конца паузы. */
        private const val EARLY_CHECK_AFTER_MS = 200L

        /**
         * Вопрос уходит ИИ раньше конца паузы, но не на каждом вдохе: лишний ответ тратит дневной лимит.
         * Распознаватель Android о тишине не говорит, поэтому без её подтверждения ждём дольше.
         */
        private const val EARLY_ANSWER_AFTER_MS = 700L
        private const val EARLY_ANSWER_QUIET_MS = 500L

        /** Сколько раз за одну реплику ИИ может ответить на вопрос, который потом продолжили. */
        private const val MAX_EARLY_ANSWERS = 2
        private val NOT_IN_WORD = Regex("[^\\p{L}\\p{N}]+")

        /** Перевод в ухо чуть быстрее обычной речи, чтобы не отставать от собеседника. */
        private const val LIVE_SPEECH_RATE = 1.15f
        private const val LIVE_WATCHDOG_TICK_MS = 1_000L
        private const val LIVE_WATCHDOG_VOICED_MS = 5_000L
        /**
         * Сколько после ответа OMNIX ждёт, что человек заговорит без «Омни» (владелец
         * 2026-11-26: «выполняет и сразу выключается», но 10 с — много). Пока человек говорит,
         * отсчёт продлевается: фраза слушается до конца.
         */
        private const val FOLLOW_UP_WINDOW_MS = 5_000L
        private const val FOLLOW_UP_RESTART_MS = 200L
        /**
         * После события плеера (старт/пауза/стоп) проверяем, играет ли звук, [MEDIA_ROUTE_CHECKS]
         * раз с шагом [MEDIA_ROUTE_POLL_MS] — этого хватает на подтверждение [StandbyMediaRoute].
         */
        private const val MEDIA_ROUTE_POLL_MS = 1_000L
        private const val MEDIA_ROUTE_CHECKS = 4
        private const val LISTEN_TICK_MS = 100L
        /** Начало своей фразы не слушаем: щелчок старта синтеза — не человек. */
        private const val BARGE_IN_START_DELAY_MS = 300L
        /** Сколько ждать слов после перебивания, прежде чем продолжить свою фразу. */
        private const val BARGE_IN_LISTEN_MS = 4_000L
        private const val MAX_FALSE_BARGE_INS = 2
        private const val CONFIRMATION_TIMEOUT_MS = 10000L
        /** Сколько сообщение о сбое видно на экране, прежде чем ядро вернётся в покой. */
        private const val FAILURE_SHOWN_MS = 5_000L
        /** Сколько держать на экране ответ, который не удалось озвучить. */
        private const val UNSPOKEN_ANSWER_SHOWN_MS = 20_000L
        /**
         * Сколько ждать ответа ИИ, пока ничего не прозвучало (сетевой вызов сам
         * обрывается за 30 с). Дольше — говорим, что не успели, а не висим в «Думаю».
         */
        private const val THINKING_TIMEOUT_MS = 45_000L

        /** Паузы перед повторным запуском движка фразы после его ошибки. */
        private val WAKE_RETRY_DELAYS_MS = longArrayOf(1_000L, 2_000L, 5_000L, 15_000L, 60_000L)

        /**
         * CR-01: режимы, в которых FinalResult speech-распознавателя ДОЛЖЕН
         * обрабатываться. В STANDBY/AI_THINKING/TTS_SPEAKING/PAUSED финальный
         * результат игнорируется — он обычно является эхом/остаточным callback
         * от ПРЕДЫДУЩЕГО распознавания и приводит к двойной обработке команд,
         * «оживающим» ответам и несанкционированным AI/TTS вызовам.
         */
        /** Где OMNIX можно перебить: обычный ответ и вопрос-подтверждение. */
        private val BARGE_IN_MODES = setOf(OrchestratorMode.TTS_SPEAKING, OrchestratorMode.AWAITING_CONFIRMATION)

        private val ALLOWED_FINAL_RESULT_MODES = setOf(
            OrchestratorMode.LISTENING_USER_QUERY,
            OrchestratorMode.CONTINUOUS_CONVERSATION,
            OrchestratorMode.AWAITING_CONFIRMATION,
            OrchestratorMode.AWAITING_PRIVACY_CONSENT, // C-02: ловим «да/нет» в ответ на cloud-consent
            OrchestratorMode.LIVE_EAR_INTERPRETER
        )
    }

    private var orchestratorJob = SupervisorJob()

    // Ошибка в наблюдателе или запросе не должна ронять приложение вместе со
    // службой: логируем, пишем в «Диагностику», голосовой режим продолжает жить.
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "orchestrator coroutine failed", throwable)
        CrashCapture.recordHandled("orchestrator", throwable)
    }

    private var scope = CoroutineScope(Dispatchers.Main.immediate + orchestratorJob + exceptionHandler)

    private val _currentMode = MutableStateFlow(OrchestratorMode.STANDBY_WAKE_WORD)
    val currentMode: StateFlow<OrchestratorMode> = _currentMode.asStateFlow()

    private val _assistantState = MutableStateFlow<VoiceAssistantState>(VoiceAssistantState.Idle)
    /** Предложение ответа, которое звучит сейчас: субтитры идут за речью, а не стоят на начале ответа. */
    val spokenSentence: StateFlow<String?> get() = textToSpeechManager.spokenSentence

    val assistantState: StateFlow<VoiceAssistantState> = _assistantState.asStateFlow()

    private val _lastQuery = MutableStateFlow("")
    val lastQuery: StateFlow<String> = _lastQuery.asStateFlow()

    private val _lastAnswer = MutableStateFlow("")
    val lastAnswer: StateFlow<String> = _lastAnswer.asStateFlow()

    private val _privacyClassification = MutableStateFlow(
        PrivacyClassification.unknown(PrivacyReason.NOT_CLASSIFIED)
    )
    val privacyClassification: StateFlow<PrivacyClassification> =
        _privacyClassification.asStateFlow()

    /**
     * Live microphone amplitude, 0..1, taken straight from the recogniser.
     *
     * Exposed so the UI Core can be audio reactive with a real signal instead
     * of a fabricated animation (frontend specification §16, §33).
     */
    val audioLevel: StateFlow<Float> = speechRecognizerManager.audioLevel

    /**
     * The tool call OMNIX is currently executing or awaiting confirmation for,
     * or null when nothing is in flight.
     *
     * The UI turns this into a sentence such as "Calling Alex…"; the
     * orchestrator remains the only owner of the truth (specification §16).
     */
    private val _currentToolCall = MutableStateFlow<ToolCall?>(null)
    val currentToolCall: StateFlow<ToolCall?> = _currentToolCall.asStateFlow()

    /** Result of the last executed tool call, paired with [currentToolCall]. */
    private val _lastToolResult = MutableStateFlow<ToolExecutionResult?>(null)
    val lastToolResult: StateFlow<ToolExecutionResult?> = _lastToolResult.asStateFlow()

    /** Human prompt of the confirmation currently awaiting a decision. */
    private val _confirmationPrompt = MutableStateFlow<String?>(null)
    val confirmationPrompt: StateFlow<String?> = _confirmationPrompt.asStateFlow()

    private var toneGenerator: ToneGenerator? = null
    private var aiJob: Job? = null
    private var silenceJob: Job? = null
    private var earlyCheckJob: Job? = null

    /** О чём ИИ уже спросили, не дождавшись конца паузы: те же слова с точкой в конце — не новый вопрос. */
    private var askedEarly: List<String> = emptyList()
    private var earlyAnswersLeft = MAX_EARLY_ANSWERS
    private var followUpWindowJob: Job? = null
    private val standbyMediaRoute = com.omnix.assistant.voice.audio.StandbyMediaRoute()
    private var mediaRouteJob: Job? = null
    private var standbyRouteJob: Job? = null
    private var mediaRouteCallbackRegistered = false
    private val mediaRouteCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<android.media.AudioPlaybackConfiguration>?) {
            scheduleMediaRouteCheck()
        }
    }
    private var confirmationTimeoutJob: Job? = null
    private var failureClearJob: Job? = null

    /** CR-22: актуальный job перевода в режиме LIVE_EAR_INTERPRETER. Новый перевод
     * отменяет предыдущий — «последний побеждает». Без этого параллельные
     * переводы могут завершиться в неправильном порядке и перекрыться в TTS. */
    private var translationJob: Job? = null

    /**
     * Синхронный перевод в ухо: сессия (куски перевода по ходу речи), язык собеседника и
     * флаг «распознавание ещё не запущено» (стартует после фразы о включении режима).
     */
    private var liveSession: LiveEarSession? = null
    private var liveSessionViewJob: Job? = null
    private var liveSourceLang: String = LiveInterpretCommand.DEFAULT_SOURCE
    private var liveTargetLang: String = "ru"
    private var liveListenPending = false

    /** Микрофон, названный в команде («переводчик через наушник»); null — из настройки. */
    private var liveMicOverride: LiveMicMode? = null
    private var liveCapture: LiveAudioCapture? = null
    private var liveFeeder: PcmPipeFeeder? = null
    private var liveCaptureJob: Job? = null
    private var liveWatchdogJob: Job? = null
    private var liveTtsJob: Job? = null

    /**
     * Срабатывание «Омни» ждёт разметки для личного фильтра: команда прозвучала — настоящее,
     * тишина — ложное (из этого фильтр учится узнавать хозяина).
     */
    private var wakeLabelPending = false

    /** Музыка и видео на паузе, пока идёт разговор с OMNIX (от «Омни» до возврата в ожидание). */
    private val interactionFocus by lazy { com.omnix.assistant.voice.audio.InteractionAudioFocus(context) }

    // ── Перебивание (barge-in): пока OMNIX говорит, человек может его перебить. ──
    /** Текст, который сейчас озвучивается и который можно перебить; null — перебивать нельзя. */
    private var bargeInArmedText: String? = null
    private var speakingStartedAt = 0L
    private var bargeInListener: BargeInListener? = null
    /** Пишется с главного потока, читается потоком записи. */
    @Volatile
    private var bargeInFeeder: PcmPipeFeeder? = null
    private var bargeInStartJob: Job? = null
    private var bargeInTimeoutJob: Job? = null
    /** Перебили — ждём, что скажет человек (эхо/тишина → продолжаем свою фразу). */
    private var bargeInPending = false
    private var bargeInText = ""
    private var bargeInSpokenMs = 0L
    private var bargeInEcho: EchoGuard? = null
    /** Ложных перебиваний в текущем ответе: после двух перебивание для него выключается. */
    private var falseBargeIns = 0

    /** Фильтр языка (встроенная модель); null — не загрузился, куски не фильтруются. */
    @Volatile
    private var liveGuard: com.omnix.assistant.voice.live.LanguageGuard? = null

    /** Перевод озвучивается потоком звонка (наушник в режиме гарнитуры). */
    @Volatile
    private var liveSpeakViaCall = false

    /** Распознаватель уже прислал хоть что-то в этой сессии перевода. */
    @Volatile
    private var liveHeardSomething = false

    private val _serviceActive = MutableStateFlow(false)

    /**
     * Включён ли ассистент на самом деле: служба поднята и голосовой пайплайн
     * запущен. Это источник правды для переключателя на главном экране
     * (нажатие на логотип), а не состояние кнопки.
     */
    val serviceActive: StateFlow<Boolean> = _serviceActive.asStateFlow()

    private var isServiceActive: Boolean
        get() = _serviceActive.value
        set(value) {
            _serviceActive.value = value
        }

    private val isProcessingQuery = AtomicBoolean(false)

    /**
     * CR-07: поколение (эпоха) голосового сеанса. Стартует в 0, инкрементируется
     * при каждом входе в STANDBY. processUserQuery запоминает эпоху на старте и
     * отбрасывает любые поздние результаты, если эпоха успела смениться
     * (т.е. пользователь нажал «стоп» / перешёл в standby).
     */
    private val sessionEpoch = AtomicInteger(0)

    private var pendingToolCall: ToolCall? = null
    private var pendingConfirmationPrompt: String = ""

    /** Одноразовый токен подтверждения (пункт аудита #5). */
    private var pendingConfirmationToken: String? = null

    /**
     * C-02: ожидание голосового ответа на privacy-consent вопрос
     * («отправить в облако?»). Отдельное поле, а не часть pendingToolCall —
     * в этом состоянии голосовой оркестратор НЕ вызывает ToolExecutor,
     * а должен повторно вызвать sendPromptUseCase с cloudExplicitlyAllowed=true.
     */
    private var pendingCloudConsentQuery: String? = null
    private var pendingCloudConsentLevel: PrivacyLevel = PrivacyLevel.UNKNOWN
    private var pendingCloudConsentCaptureEpoch: Int = 0

    private var speechRate = 1.05f
    private var speechPitch = 0.90f
    private var systemPrompt = ""

    private val wakeKeywords = WakeWordExtractor.DEFAULT_WAKE_WORDS

    init {
        initToneGenerator()
        observePipelines()
    }

    private fun initToneGenerator() {
        try {
            toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85)
        } catch (e: Exception) {
            Log.e(TAG, "initToneGenerator: не удалось инициализировать ToneGenerator", e)
        }
    }

    private fun observePipelines() {
        observeSettings()
        observeHeadsetPlugging()
        observeWakeEngine()
        observeSpeechRecognizer()
        observeTtsEngine()
        observeSpeakingWatchdog()
        observePermissionOutcomes()
    }

    /** Голосовой запрос ждёт ответа на системное окно разрешений. */
    @Volatile
    private var awaitingPermissionOutcome = false
    private var awaitingExpiryJob: Job? = null

    /**
     * Начало обработки текущей реплики: запрос разрешения, сделанный ДО неё
     * (другой командой), не должен подменять ответ на эту.
     */
    @Volatile
    private var commandStartedAtMs = 0L

    /** Новая реплика: ожидание итога прошлого запроса доступа больше не актуально. */
    private fun beginCommand() {
        commandStartedAtMs = System.currentTimeMillis()
        awaitingPermissionOutcome = false
        awaitingExpiryJob?.cancel()
    }

    /**
     * Инструмент упёрся в разрешение: вместо сухого ответа инструмента говорим,
     * что разрешить и где. Экран закрыт: окно показать нельзя, зовём
     * уведомлением (его тап запускает приложение законно). Подсказка привязана
     * к запросу, сделанному при обработке этой реплики ([sinceMs]); ожидание
     * итога само гаснет через срок годности повтора.
     */
    private fun permissionHintOr(text: String, sinceMs: Long = commandStartedAtMs): String {
        val requested = PermissionPrompts.consumeRecent(System.currentTimeMillis(), sinceMs) ?: return text
        awaitingPermissionOutcome = true
        awaitingExpiryJob?.cancel()
        awaitingExpiryJob = scope.launch {
            delay(PermissionPrompts.RETRY_TTL_MS)
            awaitingPermissionOutcome = false
        }
        val label = PermissionTexts.describe(context, requested)
        if (AppVisibility.isForeground) {
            return context.getString(R.string.omnix_perm_voice_request, label)
        }
        PermissionRequestNotifier.show(context, label)
        return context.getString(R.string.omnix_perm_voice_notification, label)
    }

    /** Итог запроса (повтор команды или отказ) озвучиваем, если команда была голосовой. */
    private fun observePermissionOutcomes() {
        scope.launch {
            PermissionPrompts.outcomes.collect { message ->
                if (!awaitingPermissionOutcome || !isServiceActive) return@collect
                awaitingPermissionOutcome = false
                speechRecognizerManager.stopListening()
                _currentMode.value = OrchestratorMode.TTS_SPEAKING
                _assistantState.value = VoiceAssistantState.Speaking(message)
                _lastAnswer.value = message
                textToSpeechManager.speak(message, speechRate, speechPitch)
            }
        }
    }

    /**
     * Страж субтитров ответа: режим TTS_SPEAKING выходит только по событию
     * синтезатора «Done». Если оно не пришло (стрим дозвучал раньше, чем режим
     * сменился, или озвучку прервала система), текст ответа висел на экране
     * бесконечно. Страж возвращает ассистента в слушающий режим.
     */
    private fun observeSpeakingWatchdog() {
        scope.launch {
            _currentMode.collectLatest { mode ->
                if (mode != OrchestratorMode.TTS_SPEAKING) return@collectLatest
                // Текст ответа перечитываем каждый тик и держим самый длинный: в момент смены
                // режима он бывал ещё пустым, лимит выходил 8 с, и страж обрывал длинный ответ
                // на полуслове и включал слушание (владелец 13.12).
                var text = ""
                var elapsed = 0L
                while (_currentMode.value == OrchestratorMode.TTS_SPEAKING) {
                    delay(SubtitleLifecycle.WATCHDOG_POLL_MS)
                    elapsed += SubtitleLifecycle.WATCHDOG_POLL_MS
                    val now = (_assistantState.value as? VoiceAssistantState.Speaking)?.answerText.orEmpty()
                    if (now.length > text.length) text = now
                    val ttsState = textToSpeechManager.ttsState.value
                    val engaged = SubtitleLifecycle.isTtsEngaged(
                        stateSpeaking = ttsState is TtsState.Speaking || ttsState is TtsState.Initializing,
                        utterancesPending = textToSpeechManager.isBusy()
                    )
                    if (SubtitleLifecycle.isSpeakingStuck(elapsed, engaged, text)) {
                        Log.w(TAG, "speaking watchdog: no TTS completion event, releasing subtitles")
                        // Жёсткий лимит при всё ещё занятом синтезаторе: глушим его,
                        // иначе голос зазвучит поверх прослушивания.
                        if (SubtitleLifecycle.shouldStopTtsBeforeListening(engaged)) textToSpeechManager.stop()
                        openContinuousConversationWindow()
                        return@collectLatest
                    }
                }
            }
        }
    }

    fun startServicePipeline() {
        // H-04: защита от двойного/повторного старта при прямом вызове
        // (например из ManualWakeWordTrigger до того, как сервис поднялся,
        // или при race между resumeAfterPhoneCall и onServiceConnected).
        if (isServiceActive) {
            Log.d(TAG, "startServicePipeline: already active — skip")
            return
        }

        if (!orchestratorJob.isActive) {
            orchestratorJob = SupervisorJob()
            scope = CoroutineScope(Dispatchers.Main.immediate + orchestratorJob + exceptionHandler)
            observePipelines()
        }

        if (toneGenerator == null) initToneGenerator()
        isServiceActive = true
        enterActivePipeline()
    }

    /**
     * Маршрут звука и вход в STANDBY для уже включённого ассистента. Отдельно от
     * [startServicePipeline], чтобы возврат после звонка не упирался в защиту
     * от повторного старта (раньше resumeAfterPhoneCall оставлял ассистента на паузе).
     */
    private fun enterActivePipeline() {
        bluetoothAudioRouter.checkHeadsetConnection()

        if (!voiceHeadsetGate.isReady()) {
            blockVoiceUntilHeadset(R.string.podklyuchite_naushniki_dlya_raboty)
            return
        }

        if (bluetoothAudioRouter.isHeadsetConnected()) {
            bluetoothAudioRouter.routeAudioToEarbud()
        } else {
            bluetoothAudioRouter.routeAudioToSpeaker()
        }
        startStandbyMode()
    }

    fun stopServicePipeline() {
        isServiceActive = false
        stopAll()
        // EAR-MODE (speaker): на паузе/сне не держим коммуникационный
        // аудиорежим — медиа возвращаются к обычному маршруту (на наушники
        // A2DP придет сам, без SCO).
        bluetoothAudioRouter.routeAudioToSpeaker()
        _currentMode.value = OrchestratorMode.PAUSED_CALL_OR_SLEEP
        _assistantState.value = VoiceAssistantState.Idle
    }

    private var headsetRecheckJob: Job? = null

    /**
     * Голос закрыт: нет подключённых наушников OMNIX (решение владельца 14.12).
     * Пока какие-то наушники подключены, перепроверяем: адрес профиля HEADSET и
     * привязка пары на сервере появляются через секунды после подключения.
     * Новое подключение придёт событием [observeHeadsetPlugging].
     */
    private fun blockVoiceUntilHeadset(messageRes: Int) {
        wakeWordEngine.stop()
        _currentMode.value = OrchestratorMode.PAUSED_CALL_OR_SLEEP
        _assistantState.value = VoiceAssistantState.Error(context.getString(messageRes), kind = VoiceErrorKind.HEADSET)
        headsetRecheckJob?.cancel()
        headsetRecheckJob = scope.launch {
            repeat(HEADSET_RECHECK_ATTEMPTS) {
                delay(HEADSET_RECHECK_MS)
                val stillBlocked = (_assistantState.value as? VoiceAssistantState.Error)?.kind == VoiceErrorKind.HEADSET
                if (!isServiceActive || !stillBlocked || !bluetoothAudioRouter.isHeadsetConnected()) return@launch
                if (voiceHeadsetGate.isReady()) {
                    Log.i(TAG, "OMNIX earbuds recognised — voice unlocked")
                    enterActivePipeline()
                    return@launch
                }
            }
        }
    }

    private fun observeHeadsetPlugging() {
        scope.launch {
            bluetoothAudioRouter.isHeadsetPlugged.collectLatest { isPlugged ->
                if (isServiceActive) {
                    if (isPlugged) {
                        bluetoothAudioRouter.routeAudioToEarbud()
                        startStandbyMode(stopSignal = false)
                        // Чужие наушники: звук «слушаю» не играем — голос всё равно закрыт.
                        if (voiceHeadsetGate.isReady()) {
                            standbyRouteJob?.join()
                            bluetoothAudioRouter.awaitEarbudMic()
                            Haptics.tick(context)
                            playWakeChime()
                        }
                    } else {
                        bluetoothAudioRouter.routeAudioToSpeaker()
                        if (!voiceHeadsetGate.isReady()) {
                            stopAll()
                            blockVoiceUntilHeadset(R.string.naushniki_otklyucheny_ozhidanie)
                        } else {
                            // Потеря аудиопути: недетектированную до этого
                            // patience-серию сбрасываем явно (owner review
                            // 2026-09-26, п.6) — «Omni», ударенное в старой
                            // акустике, не должно подтвердиться в новой.
                            wakeWordEngine.resetDetectionSeries()
                            startStandbyMode()
                        }
                    }
                }
            }
        }
    }

    private fun observeSettings() {
        scope.launch {
            getSettingsUseCase().collectLatest { settings ->
                speechRate = settings.speechRate
                // Голос OMNIX зафиксирован: тембр из настроек больше не применяется.
                systemPrompt = settings.systemPrompt
            }
        }
    }

    private fun observeWakeEngine() {
        scope.launch {
            wakeWordEngine.detections.collectLatest { detection ->
                wakeRetryAttempt = 0
                // Человек диктует сообщение, и в нём есть слово «Омни».
                if (speechRecognizerManager.isDictating) return@collectLatest
                // Единственная точка маршрутизации wake-детекта (чистая логика,
                // JVM-тест): STANDBY — обычное слушание; AI_THINKING — барридж-ин.
                when (resolveWakeDetectionAction(_currentMode.value)) {
                    WakeDetectionAction.START_LISTENING -> {
                        if (voiceHeadsetGate.isReady()) {
                            onWakeWordDetected(detection)
                        }
                    }
                    WakeDetectionAction.CANCEL_THINKING_AND_LISTEN ->
                        onWakeWordDetectedDuringThinking(detection)
                    WakeDetectionAction.IGNORE -> Unit
                }
            }
        }
        scope.launch {
            wakeWordEngine.errors.collectLatest { error ->
                Log.e(TAG, "wakeword engine error: $error")
                // Любая ошибка движка останавливает распознавание «Omni»:
                // повреждённая модель, мёртвый или занятый микрофон, сбой
                // инференса. Раньше сбой инференса и занятый микрофон не
                // показывались — OMNIX выглядел включённым, но не слышал.
                _assistantState.value = VoiceAssistantState.Error(
                    context.getString(R.string.wakeword_engine_unavailable),
                )
                // Занятый/«мёртвый» микрофон и сбой инференса часто проходят сами
                // (закончился чужой звонок, вернули доступ к микрофону): пробуем
                // снова, пока ассистент включён. Битая или отсутствующая модель
                // сама не починится — её не перезапускаем.
                if (error !is WakeWordEngineError.ModelMissing && error !is WakeWordEngineError.ModelCorrupted) {
                    scheduleWakeRetry()
                }
            }
        }
    }

    private var wakeRetryJob: Job? = null
    private var wakeRetryAttempt = 0

    private fun scheduleWakeRetry() {
        val delayMs = WAKE_RETRY_DELAYS_MS[minOf(wakeRetryAttempt, WAKE_RETRY_DELAYS_MS.lastIndex)]
        wakeRetryAttempt++
        wakeRetryJob?.cancel()
        wakeRetryJob = scope.launch {
            delay(delayMs)
            if (isServiceActive && _currentMode.value == OrchestratorMode.STANDBY_WAKE_WORD && !wakeWordEngine.isRunning()) {
                Log.i(TAG, "wakeword engine retry #$wakeRetryAttempt after ${delayMs}ms")
                _assistantState.value = VoiceAssistantState.Idle
                wakeWordEngine.start()
            }
        }
    }

    /** [stopSignal] — если OMNIX слушал, прозвучит «больше не слушаю»; false — вместо него уже есть другой звук или голос. */
    fun startStandbyMode(stopSignal: Boolean = true) {
        interactionFocus.release()
        if (!isServiceActive) return

        if (!voiceHeadsetGate.isReady()) {
            blockVoiceUntilHeadset(R.string.podklyuchite_naushniki)
            return
        }

        followUpWindowJob?.cancel()
        confirmationTimeoutJob?.cancel()
        stopLiveSession()
        disarmBargeIn()
        // Разговор окончен — музыка и видео продолжают играть.
        interactionFocus.release()
        confirmationTimeoutJob = null
        silenceJob?.cancel()
        silenceJob = null

        // CR-07: отмена активного AI-запроса при уходе в STANDBY. Инкрементируем
        // эпоху — старый aiJob, даже если он вернётся после IO, не сможет
        // мутировать UI/TTS состояние (см. проверку captureEpoch ниже).
        sessionEpoch.incrementAndGet()
        aiJob?.cancel()
        aiJob = null
        pendingToolCall = null
        pendingConfirmationToken = null
        pendingConfirmationPrompt = ""
        _currentToolCall.value = null
        _confirmationPrompt.value = null
        _lastToolResult.value = null
        // C-02: при уходе в standby сбрасываем и privacy-consent.
        pendingCloudConsentQuery = null
        pendingCloudConsentLevel = PrivacyLevel.UNKNOWN
        pendingCloudConsentCaptureEpoch = 0
        toolExecutor.clearPendingConfirmation()
        isProcessingQuery.set(false)

        val wasListening = isListeningToCommand()
        _currentMode.value = OrchestratorMode.STANDBY_WAKE_WORD
        speechRecognizerManager.stopListening()
        if (wasListening && stopSignal) playStoppedChime()
        enterStandbyRoute()
        _assistantState.value = VoiceAssistantState.Idle
        wakeWordEngine.start()
        ensureMediaRouteCallback()
        scheduleMediaRouteCheck()
    }

    /**
     * EAR-MODE (speaker): возврат в STANDBY — это и есть «return idle» для аудио:
     * коммуникационный режим/SCO не живут дольше сессии переводчика. Владелец 2026-12-07:
     * пока играет видео, режим звонка не держим ([StandbyMediaRoute]).
     *
     * «Играет ли звук» спрашиваем не из потока экрана. Если за это время человек уже позвал
     * OMNIX, маршрут выбирает [startCommandListening].
     */
    private fun enterStandbyRoute() {
        standbyRouteJob?.cancel()
        standbyRouteJob = scope.launch {
            // Сигнал ещё звучит: переключение наушников его оборвало бы.
            stoppedChimeJob?.join()
            delay(SoftChime.leftMs())
            val playing = bluetoothAudioRouter.isMediaPlaying()
            if (_currentMode.value != OrchestratorMode.STANDBY_WAKE_WORD) return@launch
            routeForStandby(standbyMediaRoute.enterStandby(playing))
        }
    }

    /**
     * Маршрут ожидания «Омни»: тихо — микрофон наушника (режим гарнитуры), играет видео или
     * музыка — обычный режим: звук в наушниках в полном качестве, слушает микрофон телефона.
     */
    private fun routeForStandby(media: Boolean) {
        // Переводчик сам выбрал маршрут (обычный звук, микрофон телефона) — не трогаем.
        if (com.omnix.assistant.voice.conversation.TranslatorMicHold.held) return
        if (!media && bluetoothAudioRouter.checkHeadsetConnection()) {
            bluetoothAudioRouter.routeAudioToEarbud()
        } else {
            bluetoothAudioRouter.routeAudioToSpeaker()
        }
    }

    /** Системные события плееров (любое приложение) будят проверку маршрута ожидания. */
    private fun ensureMediaRouteCallback() {
        if (mediaRouteCallbackRegistered) return
        runCatching {
            (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                .registerAudioPlaybackCallback(mediaRouteCallback, null)
        }.onSuccess { mediaRouteCallbackRegistered = true }
    }

    /** Несколько замеров после события плеера: в ожидании «Омни» переключает микрофон. */
    private fun scheduleMediaRouteCheck() {
        mediaRouteJob?.cancel()
        mediaRouteJob = scope.launch {
            repeat(MEDIA_ROUTE_CHECKS) {
                delay(MEDIA_ROUTE_POLL_MS)
                if (!isServiceActive || _currentMode.value != OrchestratorMode.STANDBY_WAKE_WORD) return@launch
                if (!bluetoothAudioRouter.isHeadsetConnected()) return@launch
                val playing = bluetoothAudioRouter.isMediaPlaying()
                if (_currentMode.value != OrchestratorMode.STANDBY_WAKE_WORD) return@launch
                if (standbyMediaRoute.observe(playing)) {
                    val media = standbyMediaRoute.mediaMode
                    Log.i(TAG, "standby route: media=$media -> ${if (media) "phone mic, full-quality sound" else "earbud mic"}")
                    wakeWordEngine.stop()
                    routeForStandby(media)
                    // Отдельной задачей: само переключение будит плееры и отменяет эту проверку,
                    // а «Омни» обязан снова слушать.
                    scope.launch {
                        bluetoothAudioRouter.awaitRouted()
                        if (_currentMode.value == OrchestratorMode.STANDBY_WAKE_WORD) wakeWordEngine.start()
                    }
                    return@launch
                }
            }
        }
    }

    /**
     * Синхронный перевод в ухо: собеседник говорит на [sourceLang], перевод на язык приложения
     * звучит кусками по ходу его речи (не дожидаясь конца фразы).
     *
     * Звук идёт обычным путём (A2DP): слушает микрофон телефона, а не наушника — наушник в ухе
     * владельца слышит его самого, а не собеседника. Без наушника перевод только на экране:
     * голос из динамика микрофон услышал бы и стал «переводить» обратно.
     */
    fun startLiveEarInterpreter(sourceLang: String = liveSourceLang, mic: LiveMicMode? = liveMicOverride) {
        silenceJob?.cancel()
        followUpWindowJob?.cancel()
        confirmationTimeoutJob?.cancel()
        translationJob?.cancel()
        translationJob = null
        stopLiveSession()
        wakeWordEngine.stop()
        speechRecognizerManager.stopListening()

        liveSourceLang = sourceLang
        liveMicOverride = mic
        val appLang = AppLanguage.current().code
        liveTargetLang = if (appLang != sourceLang) appLang else if (sourceLang == "ru") "en" else "ru"
        val source = sourceLang
        val target = liveTargetLang
        val session = LiveEarSession(
            scope = scope,
            translate = { fragment, previous -> translatorEngine.translateFragment(fragment, previous, source, target) },
            speak = { text ->
                if (bluetoothAudioRouter.isHeadsetConnected()) {
                    textToSpeechManager.speak(
                        text,
                        LIVE_SPEECH_RATE,
                        speechPitch,
                        TextToSpeech.QUEUE_ADD,
                        stream = if (liveSpeakViaCall) AudioManager.STREAM_VOICE_CALL else null
                    )
                }
            },
            describeFailure = translatorEngine::describeFailure,
            isForeign = { liveGuard?.isForeign(source) == true }
        )
        liveSession = session
        liveSessionViewJob = scope.launch {
            session.view.collect { view ->
                _lastQuery.value = view.source
                _lastAnswer.value = view.error ?: view.translation
            }
        }

        _currentMode.value = OrchestratorMode.LIVE_EAR_INTERPRETER
        bluetoothAudioRouter.routeAudioToSpeaker()
        val msg = context.getString(
            if (bluetoothAudioRouter.isHeadsetConnected()) R.string.live_ear_started else R.string.live_ear_started_no_headset,
            TranslationLanguages.displayName(sourceLang)
        )
        _assistantState.value = VoiceAssistantState.Speaking(msg)
        liveListenPending = true
        textToSpeechManager.speak(msg, speechRate, speechPitch)
    }

    /** Язык распознавания речи собеседника (локаль Android, например en-US). */
    private fun liveRecognitionTag(): String =
        TranslationLanguages.SUPPORTED.firstOrNull { it.code == liveSourceLang }?.localeTag ?: "en-US"

    /**
     * Запуск распознавания речи собеседника. На Android 13+ звук берётся своим захватом
     * ([LiveAudioCapture]: телефон, наушник или оба) и подаётся распознавателю каналом; на
     * старых версиях распознаватель слушает сам (микрофон наушника — через режим гарнитуры).
     */
    private fun startLiveListening() {
        liveListenPending = false
        wakeWordEngine.stop()
        stopLiveCapture()
        liveHeardSomething = false
        val requested = liveMicOverride ?: LiveMicMode.DEFAULT
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val earbud = requested == LiveMicMode.EARBUD && bluetoothAudioRouter.isHeadsetConnected()
            if (earbud) bluetoothAudioRouter.routeAudioToEarbud() else bluetoothAudioRouter.routeAudioToSpeaker()
            liveSpeakViaCall = earbud
            if (requested == LiveMicMode.BOTH && bluetoothAudioRouter.isHeadsetConnected()) {
                announceLive(R.string.live_ear_dual_unavailable)
            }
            speechRecognizerManager.startListening(liveRecognitionTag(), continuous = true)
            return
        }
        val capture = LiveAudioCapture(context, bluetoothAudioRouter)
        val feeder = PcmPipeFeeder()
        liveCapture = capture
        liveFeeder = feeder
        liveTtsJob = scope.launch {
            // Во время перевода в ухо смеситель отсекает наушник строже (эхо перевода).
            textToSpeechManager.ttsState.collect { capture.mixer.ttsActive = it is TtsState.Speaking }
        }
        liveCaptureJob = scope.launch {
            feeder.start()
            // Открытие микрофонов не прерывается на полпути: иначе запись осталась бы открытой.
            val guard = withContext(NonCancellable + Dispatchers.IO) { openLanguageGuard() }
            val started = withContext(NonCancellable + Dispatchers.IO) {
                capture.start(requested) { frame ->
                    feeder.push(frame)
                    guard?.push(frame)
                }
            }
            if (_currentMode.value != OrchestratorMode.LIVE_EAR_INTERPRETER || liveCapture !== capture) {
                withContext(NonCancellable + Dispatchers.IO) { capture.stop() }
                feeder.stop()
                guard?.release()
                return@launch
            }
            liveGuard = guard
            if (started == null) {
                // Свой захват не открылся: распознаватель слушает сам.
                stopLiveCapture()
                speechRecognizerManager.startListening(liveRecognitionTag(), continuous = true)
                return@launch
            }
            liveSpeakViaCall = capture.speaksThroughHeadset
            if (started.fellBack && requested != LiveMicMode.PHONE && bluetoothAudioRouter.isHeadsetConnected()) {
                announceLive(
                    if (requested == LiveMicMode.BOTH) R.string.live_ear_dual_unavailable else R.string.live_ear_earbud_unavailable
                )
            }
            speechRecognizerManager.startListening(
                liveRecognitionTag(),
                continuous = true,
                audioSource = { feeder.newSession() }
            )
            startLiveWatchdog(capture)
        }
    }

    /**
     * Если распознаватель не принимает наш звук (не все движки поддерживают
     * EXTRA_AUDIO_SOURCE), он молчит, хотя человек говорит. Через несколько секунд речи без
     * единого слова переключаемся на прямой микрофон телефона и честно говорим об этом.
     */
    private fun startLiveWatchdog(capture: LiveAudioCapture) {
        liveWatchdogJob?.cancel()
        liveWatchdogJob = scope.launch {
            while (_currentMode.value == OrchestratorMode.LIVE_EAR_INTERPRETER && liveCapture === capture) {
                delay(LIVE_WATCHDOG_TICK_MS)
                if (liveHeardSomething) return@launch
                if (capture.voicedMs >= LIVE_WATCHDOG_VOICED_MS) {
                    Log.w(TAG, "recognizer ignores own audio source — falling back to direct microphone")
                    stopLiveCapture()
                    liveSpeakViaCall = false
                    announceLive(R.string.live_ear_own_audio_unsupported)
                    speechRecognizerManager.startListening(liveRecognitionTag(), continuous = true)
                    return@launch
                }
            }
        }
    }

    /**
     * Ошибка распознавателя: перезапускаем только его, а захват звука (и режим гарнитуры)
     * не трогаем — звук за время перезапуска ждёт в очереди канала.
     */
    private fun restartLiveRecognizer() {
        val feeder = liveFeeder
        if (liveCapture != null && feeder != null) {
            speechRecognizerManager.startListening(
                liveRecognitionTag(),
                continuous = true,
                audioSource = { feeder.newSession() }
            )
        } else {
            speechRecognizerManager.startListening(liveRecognitionTag(), continuous = true)
        }
    }

    /** Короткое сообщение в режиме перевода: на экран и голосом (тем же путём, что и перевод). */
    private fun announceLive(resId: Int) {
        val msg = context.getString(resId)
        _lastAnswer.value = msg
        textToSpeechManager.speak(
            msg,
            speechRate,
            speechPitch,
            TextToSpeech.QUEUE_ADD,
            stream = if (liveSpeakViaCall) AudioManager.STREAM_VOICE_CALL else null
        )
    }

    private fun openLanguageGuard(): com.omnix.assistant.voice.live.LanguageGuard? =
        com.omnix.assistant.voice.live.LanguageGuard.open(context.assets)

    private fun stopLiveCapture() {
        liveGuard?.release()
        liveGuard = null
        liveWatchdogJob?.cancel()
        liveWatchdogJob = null
        liveCaptureJob?.cancel()
        liveCaptureJob = null
        liveTtsJob?.cancel()
        liveTtsJob = null
        liveCapture?.stop()
        liveCapture = null
        liveFeeder?.stop()
        liveFeeder = null
        liveSpeakViaCall = false
    }

    private fun stopLiveSession() {
        liveSession?.stop()
        liveSession = null
        liveSessionViewJob?.cancel()
        liveSessionViewJob = null
        liveListenPending = false
        stopLiveCapture()
    }

    /** OBSERVABILITY: request id текущей голосовой реплики. */
    @Volatile
    private var voiceRequestId: String = RequestIds.newId()

    /** Voice Latency: момент детекта wake-word (monotonic clock). */
    private var wakeDetectedAtMs: Long = 0L

    /** Voice Latency: момент финального STT-результата текущего запроса. */
    private var sttFinalAtMs: Long = 0L

    /**
     * Neural wake word подтверждён движком — STT-верификация больше не нужна:
     * сразу chime и слушаем КОМАНДУ. Микрофон: движок останавливается ПЕРЕД
     * chime и STT — двух захватов нет по построению.
     */
    private fun onWakeWordDetected(detection: WakeWordDetection) {
        wakeWordEngine.stop()
        // Voice Latency: сегмент «Wake → STT» начинается меткой детекции
        // (elapsedRealtime, те же часы, что latencyMetrics.nowMs()).
        wakeDetectedAtMs = detection.timestampMs
        _currentMode.value = OrchestratorMode.LISTENING_USER_QUERY
        _assistantState.value = VoiceAssistantState.Listening
        wakeLabelPending = true
        interactionFocus.hold()
        Log.i(
            TAG,
            "wakeword '${detection.wakeWord}' score=${detection.score} " +
                "infer=${detection.inferenceLatencyMs}ms",
        )
        startCommandListening(chime = true)
    }

    /**
     * Долгое нажатие на наушник (системная голосовая команда гарнитуры, см.
     * HeadsetAssistActivity): то же, что «Омни», только без слова. Работает и когда играет
     * музыка, а телефон в кармане и микрофон телефона «Омни» не слышит.
     *
     * Нажатие — явное намерение: пока OMNIX говорит, думает или ждёт продолжения, оно
     * перебивает его и сразу слушает новую команду. Подтверждение «да/нет» и переводчик
     * нажатием не прерываются.
     */
    fun activateFromHeadsetButton() {
        if (!isServiceActive) return
        when (_currentMode.value) {
            OrchestratorMode.STANDBY_WAKE_WORD -> {
                Log.i(TAG, "activated by headset button")
                activateByUser()
            }
            OrchestratorMode.TTS_SPEAKING,
            OrchestratorMode.AI_THINKING,
            OrchestratorMode.CONTINUOUS_CONVERSATION -> {
                Log.i(TAG, "headset button interrupts ${_currentMode.value}")
                cancelInFlightInteraction()
                activateByUser()
            }
            // Уже слушаем: звук подтверждает, что нажатие услышано.
            OrchestratorMode.LISTENING_USER_QUERY -> {
                Haptics.tick(context)
                playWakeChime()
            }
            else -> Log.d(TAG, "headset button ignored in ${_currentMode.value}")
        }
    }

    /**
     * «Пишет первым»: OMNIX сам произносит [text] (новое сообщение в мессенджере) и
     * после фразы слушает ответ без «Омни» — как после обычного ответа.
     *
     * Только когда OMNIX свободен и ждёт «Омни»: разговор, звонок, переводчик и
     * подтверждение не перебиваются. @return false — сейчас говорить нельзя.
     */
    fun announceProactively(text: String): Boolean {
        if (!isServiceActive || text.isBlank()) return false
        if (_currentMode.value != OrchestratorMode.STANDBY_WAKE_WORD) return false
        if (textToSpeechManager.ttsState.value is TtsState.Speaking) return false
        Log.i(TAG, "proactive announcement (chars=${text.length})")
        interactionFocus.hold()
        _lastAnswer.value = text
        _currentMode.value = OrchestratorMode.TTS_SPEAKING
        _assistantState.value = VoiceAssistantState.Speaking(text)
        falseBargeIns = 0
        armBargeIn(text)
        // Мягкий сигнал напоминаний, а не звук «слушаю»: OMNIX заговорил сам.
        runCatching { SoftChime.play(SoftChime.reminder()) }
        textToSpeechManager.speak(text, speechRate, speechPitch)
        return true
    }

    /** Активация без слова «Омни» (тап по ядру, кнопка наушника). */
    private fun activateByUser() {
        wakeLabelPending = false
        interactionFocus.hold()
        switchToSpeechRecognition(chime = true)
    }

    /**
     * Слушаем команду. С наушниками команду берём их микрофоном, даже если ожидание шло в
     * режиме «медиа» (звук в полном качестве, «Омни» слушал микрофон телефона): музыка уже на
     * паузе, а телефон может лежать в кармане. Распознаватель стартует, когда микрофон наушника
     * готов; уже включённый микрофон ожидания не добавляет.
     *
     * [chime] — сигнал «слушаю». Он звучит, когда микрофон наушника уже включён: само включение
     * обрывало сигнал на середине (26.12).
     */
    private fun startCommandListening(chime: Boolean = false) {
        if (chime) Haptics.tick(context)
        getReadyToAnswer()
        if (!bluetoothAudioRouter.isHeadsetConnected() || com.omnix.assistant.voice.conversation.TranslatorMicHold.held) {
            if (chime) playWakeChime()
            speechRecognizerManager.startListening()
            return
        }
        bluetoothAudioRouter.routeAudioToEarbud()
        val epoch = sessionEpoch.get()
        scope.launch {
            val ready = bluetoothAudioRouter.awaitEarbudMic()
            if (!ready) Log.w(TAG, "earbud mic not ready in time, listening anyway")
            if (sessionEpoch.get() == epoch && _currentMode.value == OrchestratorMode.LISTENING_USER_QUERY) {
                if (chime) playWakeChime()
                speechRecognizerManager.startListening()
            }
        }
    }

    /** Пока человек говорит, открывается связь с сервером или загружается модель на телефоне, а с ней и голос. */
    private fun getReadyToAnswer() {
        earlyAnswersLeft = MAX_EARLY_ANSWERS
        askedEarly = emptyList()
        textToSpeechManager.getReady()
        scope.launch { sendPromptUseCase.getReady(RequestSource.VOICE) }
    }

    /**
     * Tap on the Core (design v2). From standby it takes the same path as a
     * confirmed wake word; while OMNIX is listening (a query or the follow-up
     * window, both shown as "Listening") it goes back to standby; while it is
     * thinking or speaking the tap stops it, like "stop". A pending
     * confirmation and the live interpreter have their own buttons and are
     * left alone.
     */
    fun toggleListeningFromUi() {
        if (!isServiceActive) return
        when (_currentMode.value) {
            OrchestratorMode.STANDBY_WAKE_WORD -> activateByUser()
            OrchestratorMode.LISTENING_USER_QUERY,
            OrchestratorMode.CONTINUOUS_CONVERSATION -> startStandbyMode()
            OrchestratorMode.TTS_SPEAKING,
            OrchestratorMode.AI_THINKING -> handleCancel()
            else -> Unit
        }
    }

    private fun switchToSpeechRecognition(chime: Boolean = false) {
        wakeWordEngine.stop()
        wakeDetectedAtMs = latencyMetrics.nowMs()
        _currentMode.value = OrchestratorMode.LISTENING_USER_QUERY
        _assistantState.value = VoiceAssistantState.Listening
        startCommandListening(chime)
    }

    private fun observeSpeechRecognizer() {
        scope.launch {
            speechRecognizerManager.speechState.collectLatest { event ->
                when (event) {
                    is SpeechRecognitionEvent.PartialResult -> {
                        if (bargeInPending) bargeInTimeoutJob?.cancel()
                        if (_currentMode.value == OrchestratorMode.LIVE_EAR_INTERPRETER) {
                            liveHeardSomething = true
                            _assistantState.value = VoiceAssistantState.Recognizing(event.partialText)
                            liveSession?.onPartial(event.partialText)
                            return@collectLatest
                        }
                        if (_currentMode.value == OrchestratorMode.LISTENING_USER_QUERY ||
                            _currentMode.value == OrchestratorMode.CONTINUOUS_CONVERSATION) {
                            // Одно «Омни» без команды — пустая строка, а не сырое «Омни»: иначе
                            // по таймеру тишины имя ассистента уходило в ИИ как запрос.
                            val cleaned = WakeWordExtractor.extractQuery(AsrPostProcessor.process(event.partialText), wakeKeywords)
                                .orEmpty()
                            // Человек говорит в окне продолжения — не обрываем его на середине.
                            if (_currentMode.value == OrchestratorMode.CONTINUOUS_CONVERSATION) armFollowUpWindow()
                            _assistantState.value = VoiceAssistantState.Recognizing(event.partialText)
                            val sameWords = cleaned == _lastQuery.value
                            _lastQuery.value = cleaned

                            val readiness = commandPace.readiness(cleaned)
                                .let { if (it.isTalk && sendPromptUseCase.expectsDictation()) CommandPace.Readiness.OPEN else it }
                            val forOmnix = !bargeInPending && (_currentMode.value == OrchestratorMode.LISTENING_USER_QUERY ||
                                isAddressedFollowUp(event.partialText, cleaned))
                            val quietMs = event.quietMs
                            checkEarly(cleaned, readiness, quietMs, mayAnswer = forOmnix)
                            // Человек замолчал, слова те же: пауза после команды уже идёт.
                            if (quietMs != null && quietMs > 0 && sameWords && !readiness.isTalk && silenceJob?.isActive == true) return@collectLatest
                            silenceJob?.cancel()
                            silenceJob = scope.launch {
                                delay(
                                    when {
                                        !readiness.isTalk || quietMs == null -> readiness.silenceMs
                                        // Ещё говорит: на слабом телефоне следующие слова придут нескоро, и короткая
                                        // пауза оборвала бы вопрос на середине.
                                        quietMs == 0 -> CommandPace.Readiness.OPEN.silenceMs
                                        else -> (readiness.silenceMs - quietMs).coerceAtLeast(0L)
                                    }
                                )
                                val current = _currentMode.value
                                val listening = current == OrchestratorMode.LISTENING_USER_QUERY ||
                                    current == OrchestratorMode.CONTINUOUS_CONVERSATION
                                if (listening && SubtitleLifecycle.shouldDropEmptyRecognition(cleaned)) {
                                    // Одно имя ассистента без команды: субтитр не оставляем.
                                    _assistantState.value = VoiceAssistantState.Listening
                                } else if (listening) {
                                    speechRecognizerManager.stopListening()
                                    if (bargeInPending && handleBargeInUtterance(cleaned)) {
                                        // Перебивание оказалось эхом/«стоп» — обработано.
                                    } else if (BargeInPhrases.isCancel(cleaned)) {
                                        cancelOrStopAutoChat(cleaned)
                                    } else if (current == OrchestratorMode.CONTINUOUS_CONVERSATION &&
                                        !isAddressedFollowUp(event.partialText, cleaned)
                                    ) {
                                        startStandbyMode()
                                    } else {
                                        processUserQuery(cleaned)
                                    }
                                }
                            }
                        }
                    }
                    is SpeechRecognitionEvent.FinalResult -> {
                        // CR-01: игнорируем FinalResult, если мы не в слушающем режиме
                        // (STANDBY/AI_THINKING/TTS_SPEAKING/PAUSED). Приходит от старого
                        // распознавания после перехода на другой режим и провоцирует
                        // двойную обработку.
                        if (_currentMode.value !in ALLOWED_FINAL_RESULT_MODES) {
                            Log.d(TAG, "FinalResult ignored in mode=${_currentMode.value} (CR-01 guard)")
                            return@collectLatest
                        }

                        silenceJob?.cancel()
                        followUpWindowJob?.cancel()
                        val text = event.recognizedText.trim()
                        if (bargeInPending && _currentMode.value == OrchestratorMode.LISTENING_USER_QUERY &&
                            handleBargeInUtterance(text)
                        ) {
                            return@collectLatest
                        }
                        finishBargeInCapture()

                        // «Стоп.», «Омни, отмена», «stop», «bes», «iptal»… — на всех языках приложения.
                        // Только пока слушаем команду: у переводчика свои слова выхода (речь
                        // собеседника «wait» не должна его выключать), «да/нет» разбирает
                        // ConfirmationIntent («стоп» там — отказ).
                        val listeningMode = _currentMode.value == OrchestratorMode.LISTENING_USER_QUERY ||
                            _currentMode.value == OrchestratorMode.CONTINUOUS_CONVERSATION
                        if (listeningMode && BargeInPhrases.isCancel(text)) {
                            cancelOrStopAutoChat(text)
                            return@collectLatest
                        }

                        // Синхронный перевод в ухо: остаток фразы уходит в перевод, сессия
                        // распознавания перезапускается сама (continuous).
                        if (_currentMode.value == OrchestratorMode.LIVE_EAR_INTERPRETER) {
                            if (LiveInterpretCommand.isStop(text)) {
                                handleCancel()
                                return@collectLatest
                            }
                            liveHeardSomething = true
                            _privacyClassification.value =
                                PrivacyClassifier.classifySafely(PrivacyContent(text))
                            liveSession?.onFinal(text)
                            return@collectLatest
                        }

                        if (_currentMode.value == OrchestratorMode.AWAITING_PRIVACY_CONSENT) {
                            handlePrivacyConsentResponse(text)
                            return@collectLatest
                        }

                        if (_currentMode.value == OrchestratorMode.AWAITING_CONFIRMATION) {
                            handleConfirmationResponse(text)
                            return@collectLatest
                        }

                        // CR-02: вместо чистки с ifEmpty { raw } используем extractQuery,
                        // который возвращает null при пустом результате — не дёргаем
                        // processUserQuery с сырым wake-word.
                        val query = WakeWordExtractor.extractQuery(text, wakeKeywords)
                        if (query != null &&
                            _currentMode.value == OrchestratorMode.CONTINUOUS_CONVERSATION &&
                            !isAddressedFollowUp(text, query)
                        ) {
                            // Фраза в окне продолжения сказана не OMNIX — молча ждём «Омни».
                            startStandbyMode()
                        } else if (query != null) {
                            processUserQuery(query)
                        } else {
                            // Прозвучало только имя ассистента — переходим в LISTENING
                            // за командой (без AI-вызова/TTS).
                            switchToSpeechRecognition()
                        }
                    }
                    is SpeechRecognitionEvent.RecognitionError -> {
                        silenceJob?.cancel()
                        finishBargeInCapture()
                        if (bargeInPending && _currentMode.value == OrchestratorMode.LISTENING_USER_QUERY) {
                            // Перебили, но слов нет (шум, эхо) — продолжаем свою фразу.
                            resumeAfterFalseBargeIn()
                        } else if (_currentMode.value == OrchestratorMode.LIVE_EAR_INTERPRETER) {
                            // В режиме переводчика продолжаем слушать дальше
                            delay(500)
                            if (_currentMode.value == OrchestratorMode.LIVE_EAR_INTERPRETER) {
                                restartLiveRecognizer()
                            }
                        } else if ((_currentMode.value == OrchestratorMode.AWAITING_CONFIRMATION ||
                                _currentMode.value == OrchestratorMode.AWAITING_PRIVACY_CONSENT) &&
                            FollowUpWindow.isRestartable(event.errorCode)
                        ) {
                            // Ждём «да/нет»: распознаватель закрылся на паузе или шуме (часто —
                            // на хвосте своего же вопроса). Без перезапуска «да» уже никто не
                            // слышал, и через 10 с звучало «время ожидания истекло».
                            val waitingMode = _currentMode.value
                            scope.launch {
                                delay(FOLLOW_UP_RESTART_MS)
                                if (_currentMode.value == waitingMode) speechRecognizerManager.startListening()
                            }
                        } else if (_currentMode.value == OrchestratorMode.CONTINUOUS_CONVERSATION &&
                            FollowUpWindow.isRestartable(event.errorCode)
                        ) {
                            // Окно продолжения: распознаватель Android сам закрывает сессию после
                            // нескольких секунд тишины или шума. Это не конец разговора — слушаем
                            // снова, пока не истечёт окно (его закрывает таймер).
                            _assistantState.value = VoiceAssistantState.Listening
                            scope.launch {
                                delay(FOLLOW_UP_RESTART_MS)
                                if (_currentMode.value == OrchestratorMode.CONTINUOUS_CONVERSATION) {
                                    speechRecognizerManager.startListening()
                                }
                            }
                        } else if (_currentMode.value == OrchestratorMode.LISTENING_USER_QUERY &&
                            FollowUpWindow.shouldAnnounce(event.errorCode)
                        ) {
                            // После «Омни» распознавание сломалось (нет интернета, микрофона,
                            // модели языка) — говорим об этом, а не молча уходим в ожидание.
                            announceFailure(event.errorMessage, SttErrorKinds.of(event.errorCode))
                        } else if (_currentMode.value == OrchestratorMode.LISTENING_USER_QUERY ||
                            _currentMode.value == OrchestratorMode.CONTINUOUS_CONVERSATION) {
                            if (wakeLabelPending && _currentMode.value == OrchestratorMode.LISTENING_USER_QUERY &&
                                FollowUpWindow.isQuietError(event.errorCode)
                            ) {
                                // После «Омни» тишина — вероятно, ложное включение.
                                wakeLabelPending = false
                                wakeWordEngine.labelLastDetection(false)
                            }
                            // Субтитр распознавания убираем сразу. Отложенный возврат в
                            // standby идёт отдельной корутиной: collectLatest отменял
                            // блок с delay при любом новом событии распознавателя, и
                            // ассистент навсегда оставался в Recognizing.
                            _assistantState.value = VoiceAssistantState.Listening
                            scope.launch {
                                delay(300)
                                val now = _currentMode.value
                                if (now == OrchestratorMode.LISTENING_USER_QUERY ||
                                    now == OrchestratorMode.CONTINUOUS_CONVERSATION
                                ) {
                                    startStandbyMode()
                                }
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    /**
     * Пока идёт пауза, ИИ уже проверяет команду или отвечает на вопрос. Сказали что-то ещё — вопрос
     * устарел и отменяется. [quietMs] — сколько он уже молчит, см. [SpeechRecognitionEvent.PartialResult].
     * [mayAnswer] false — фраза может быть не к OMNIX: заранее она никуда не уходит.
     */
    private fun checkEarly(phrase: String, readiness: CommandPace.Readiness, quietMs: Int?, mayAnswer: Boolean) {
        val words = phrase.lowercase().split(NOT_IN_WORD).filter { it.isNotEmpty() }
        if (words.isNotEmpty() && words == askedEarly) return
        earlyCheckJob?.cancel()
        askedEarly = emptyList()
        if (readiness == CommandPace.Readiness.OPEN || BargeInPhrases.isCancel(phrase)) return
        if (readiness.isTalk && quietMs == 0) return
        earlyCheckJob = scope.launch {
            delay(
                when {
                    !readiness.isTalk -> EARLY_CHECK_AFTER_MS
                    quietMs == null -> EARLY_ANSWER_AFTER_MS
                    else -> (EARLY_ANSWER_QUIET_MS - quietMs).coerceAtLeast(0L)
                }
            )
            askedEarly = words
            sendPromptUseCase.checkEarly(phrase)
            // Каждый такой вопрос тратит дневной лимит: человек, который думает вслух, не должен сжечь его паузами.
            if (readiness.isTalk && mayAnswer && earlyAnswersLeft > 0) {
                earlyAnswersLeft--
                sendPromptUseCase.prepareAnswer(phrase)
            }
        }
    }

    /** «Стоп» во время переписки вместо пользователя — команда закончить её, а не отмена слушания. */
    private fun cancelOrStopAutoChat(text: String) {
        if (autoChat.active) processUserQuery(text) else handleCancel()
    }

    private fun processUserQuery(query: String) {
        // Voice Latency: финальный STT — точка отсчёта «STT → Router»
        // (originTimestampMs протаскивается в ExecutionRequest) и конец
        // сегмента «Wake → STT».
        sttFinalAtMs = latencyMetrics.nowMs()

        // OBSERVABILITY: id запроса рождается здесь (начало «Voice» этапа) и
        // идёт через SendPromptUseCase → Router/Tool/AI → сервер — по нему
        // собирается весь путь одной реплики.
        voiceRequestId = RequestIds.newId()
        Log.d(TAG, "voice query accepted | requestId=$voiceRequestId | chars=${query.length}")
        if (wakeDetectedAtMs > 0L) {
            latencyMetrics.record(
                VoiceLatencyMetrics.VoiceStage.WAKE_TO_STT,
                sttFinalAtMs - wakeDetectedAtMs
            )
        }
        val clean = query.trim()
        if (wakeLabelPending && clean.isNotBlank()) {
            // После «Омни» прозвучала команда — срабатывание было настоящим.
            wakeLabelPending = false
            wakeWordEngine.labelLastDetection(true)
        }
        if (clean.isBlank()) {
            _privacyClassification.value =
                PrivacyClassification.unknown(PrivacyReason.EMPTY_INPUT)
            startStandbyMode()
            return
        }
        // H-02: text-only быстрая метка для UI/логов (без systemPrompt/истории).
        // Полная контекстная классификация (prompt+systemPrompt+history) будет
        // сделана ровно один раз в SendPromptUseCase — мы не дублируем её здесь.
        val quickClassification = PrivacyClassifier.classifySafely(PrivacyContent(clean))
        _privacyClassification.value = quickClassification

        // Команда активации режима синхронного переводчика
        // Команда переводчика открывает экран переводчика (распознавание сервером, перевод
        // собеседника в наушник, «стоп» — выход). Старый режим со своим распознавателем
        // на телефоне владельца не слышал речь (17.12).
        if (LiveInterpretCommand.parse(clean) != null) {
            TranslatorScreenRequest.open(context, LiveInterpretCommand.namedLanguage(clean), LiveInterpretCommand.parseMic(clean))
            startStandbyMode()
            return
        }

        if (!isProcessingQuery.compareAndSet(false, true)) {
            Log.d(
                TAG,
                "Query already processing; duplicate skipped | chars=${clean.length} | " +
                    "privacy=${quickClassification.level}"
            )
            return
        }

        silenceJob?.cancel()
        followUpWindowJob?.cancel()
        confirmationTimeoutJob?.cancel()
        // Следующая реплика — новый разговор. Сам ответ, который уже готовится, не отменяется: он сейчас пригодится.
        askedEarly = emptyList()
        earlyAnswersLeft = MAX_EARLY_ANSWERS

        val wasListening = isListeningToCommand()
        _currentMode.value = OrchestratorMode.AI_THINKING
        if (wasListening) playStoppedChime()
        _assistantState.value = VoiceAssistantState.Thinking
        _lastQuery.value = clean
        // Fresh query ⇒ the previous action display is stale: without this a
        // follow-up inside the conversation window would re-render the old
        // Executing/Success (the UI mapper keys off these two flows).
        _currentToolCall.value = null
        _lastToolResult.value = null

        aiJob?.cancel()
        // §13: новый запрос останавливает очередь TTS — недосказанное
        // от прошлого ответа не должно доигрываться поверх нового.
        textToSpeechManager.stop()
        // think-phase: движок живёт и в AI_THINKING (тёплая ONNX-сессия —
        // без перечитывания ассетов, см. «Холодный старт» в
        // docs/WAKEWORD_NEURAL.md): «Omni» во время раздумий = барридж-ин отмена.
        // Self-voice guard — в observeTtsEngine: на TtsState.Speaking движок
        // гасится (стриминг §13 запускает TTS, не меняя режим).
        wakeWordEngine.start()
        val captureEpoch = sessionEpoch.get()
        // §13: счётчик предложений, уже озвученных стримом (см. onSentence
        // ниже). Если > 0 — финальный speak целиком пропускаем, чтобы не
        // дублировать ответ.
        val streamedSentences = AtomicInteger(0)
        beginCommand()
        aiJob = scope.launch {
            val thinkingWatchdog = launchThinkingWatchdog(captureEpoch, streamedSentences)
            try {
                // CR-07: если пользователь успел перейти в standby до отправки запроса,
                // выходим, не тратя ресурсы на AI-вызов.
                if (sessionEpoch.get() != captureEpoch) {
                    Log.d(TAG, "Discarding late AI result (epoch mismatch: $captureEpoch vs ${sessionEpoch.get()})")
                    return@launch
                }

                // H-02: передаём quick-уровень как hint — authoritative classification
                // сделает SendPromptUseCase (с контекстом systemPrompt+history) и вернёт
                // NeedsConsent при необходимости; мы не дублируем classifySafely здесь.
                val result = try {
                    sendPromptUseCase(
                        clean,
                        source = RequestSource.VOICE,
                        privacyLevel = quickClassification.level,
                        originTimestampMs = sttFinalAtMs,
                        requestId = voiceRequestId,
                        // §13 ТЗ: TTS-стриминг — каждое готовое предложение
                        // локального ответа озвучивается сразу (QUEUE_ADD, без
                        // прерывания). Вызывается НЕ на Main — speakQueued
                        // потокобезопасен. Облако стрим не поддерживает:
                        // там onSentence не вызывается и ответ звучит целиком.
                        onSentence = { sentence ->
                            // Запрос уже отменён или не дождались ответа — его хвост не озвучиваем.
                            if (sessionEpoch.get() == captureEpoch) {
                                streamedSentences.incrementAndGet()
                                textToSpeechManager.speakQueued(sentence, speechRate, speechPitch)
                            }
                        }
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Сбой внутри запроса (база, память, сеть) — не висим в «Думаю», а говорим об этом.
                    Log.e(TAG, "voice query failed", e)
                    CrashCapture.recordHandled("voice_query", e)
                    Resource.Error(e, context.getString(R.string.oshibka_svyazi_s_ai))
                }
                val resultReceivedAt = latencyMetrics.nowMs()

                // CR-07: вторая точка проверки эпохи — после сетевого/AI-вызова.
                if (sessionEpoch.get() != captureEpoch) {
                    Log.d(TAG, "Discarding late AI result post-sendPrompt (epoch mismatch)")
                    return@launch
                }

                when (result) {
                    is Resource.Success -> {
                        when (val execution = result.data) {
                            is PromptExecutionResult.ConfirmationRequired -> {
                                pendingToolCall = execution.toolCall
                                pendingConfirmationPrompt = execution.promptMessage
                                // UI mirror: the pending call and its prompt.
                                _currentToolCall.value = execution.toolCall
                                _confirmationPrompt.value = execution.promptMessage
                                _lastToolResult.value = null
                                // CR-04: забираем вызов у CHAT_UI под управление голоса
                                // (чтобы «да» из TTS-потока не подтвердило чат-запрос),
                                // а токен берём ПО callId, а не с головы очереди.
                                toolExecutor.claimPendingConfirmation(
                                    execution.toolCall.callId,
                                    ConfirmationOwner.VOICE
                                )
                                pendingConfirmationToken =
                                    toolExecutor.confirmationTokenFor(execution.toolCall.callId)

                                _lastAnswer.value = pendingConfirmationPrompt
                                _currentMode.value = OrchestratorMode.AWAITING_CONFIRMATION
                                _assistantState.value = VoiceAssistantState.Speaking(pendingConfirmationPrompt)

                                falseBargeIns = 0
                                armBargeIn(pendingConfirmationPrompt)
                                textToSpeechManager.speak(pendingConfirmationPrompt, speechRate, speechPitch)

                                confirmationTimeoutJob?.cancel()
                                confirmationTimeoutJob = scope.launch {
                                    awaitListeningTime(CONFIRMATION_TIMEOUT_MS)
                                    // CR-07: таймер подтверждения тоже уважает эпоху.
                                    if (sessionEpoch.get() != captureEpoch) return@launch
                                    if (_currentMode.value == OrchestratorMode.AWAITING_CONFIRMATION) {
                                        val timeoutMsg = context.getString(R.string.vremya_ozhidaniya_isteklo)
                                        _lastAnswer.value = timeoutMsg
                                        _assistantState.value = VoiceAssistantState.Speaking(timeoutMsg)
                                        textToSpeechManager.speak(timeoutMsg, speechRate, speechPitch)
                                        val timedOut = pendingToolCall
                                        pendingToolCall = null
                                        pendingConfirmationToken = null
                                        if (timedOut != null) toolExecutor.removePendingConfirmation(timedOut)
                                        delay(2000)
                                        startStandbyMode()
                                    }
                                }
                            }
                            is PromptExecutionResult.DirectAnswer -> {
                                val answer = permissionHintOr(execution.text)
                                _lastAnswer.value = answer
                                // Voice Latency «Tool → TTS»: от получения
                                // результата до вызова озвучки.
                                latencyMetrics.record(
                                    VoiceLatencyMetrics.VoiceStage.TOOL_TO_TTS,
                                    latencyMetrics.nowMs() - resultReceivedAt
                                )
                                _currentMode.value = OrchestratorMode.TTS_SPEAKING
                                _assistantState.value = VoiceAssistantState.Speaking(answer)
                                // §13: стрим уже озвучил ответ — целиком не повторяем.
                                if (streamedSentences.get() == 0) {
                                    falseBargeIns = 0
                                    armBargeIn(answer)
                                    textToSpeechManager.speak(answer, speechRate, speechPitch)
                                }
                            }
                        }
                    }
                    // C-02: use case просит согласия на облачную отправку —
                    // переключаемся в режим ожидания голосового «да/нет».
                    is Resource.NeedsConsent -> {
                        pendingCloudConsentQuery = clean
                        pendingCloudConsentLevel = result.privacyLevel
                        pendingCloudConsentCaptureEpoch = captureEpoch

                        val voicePrompt = when (result.privacyLevel) {
                            PrivacyLevel.SENSITIVE -> context.getString(R.string.cloud_consent_voice_sensitive)
                            else -> context.getString(R.string.cloud_consent_voice_private)
                        }
                        _lastAnswer.value = voicePrompt
                        _currentMode.value = OrchestratorMode.AWAITING_PRIVACY_CONSENT
                        _assistantState.value = VoiceAssistantState.Speaking(voicePrompt)

                        textToSpeechManager.speak(voicePrompt, speechRate, speechPitch)

                        // Таймаут — как у tool-confirmation: N секунд и авто-отказ.
                        confirmationTimeoutJob?.cancel()
                        confirmationTimeoutJob = scope.launch {
                            awaitListeningTime(CONFIRMATION_TIMEOUT_MS)
                            if (sessionEpoch.get() != captureEpoch) return@launch
                            if (_currentMode.value == OrchestratorMode.AWAITING_PRIVACY_CONSENT) {
                                val timeoutMsg = context.getString(R.string.cloud_consent_timeout)
                                _lastAnswer.value = timeoutMsg
                                _assistantState.value = VoiceAssistantState.Speaking(timeoutMsg)
                                textToSpeechManager.speak(timeoutMsg, speechRate, speechPitch)
                                pendingCloudConsentQuery = null
                                pendingCloudConsentLevel = PrivacyLevel.UNKNOWN
                                pendingCloudConsentCaptureEpoch = 0
                                delay(2000)
                                startStandbyMode()
                            }
                        }
                    }
                    is Resource.Error -> {
                        // Текст ошибки уже на языке приложения — без русского «Ошибка:».
                        announceFailure(
                            result.message.orEmpty().ifBlank { context.getString(R.string.oshibka_svyazi_s_ai) }
                        )
                    }
                    is Resource.Loading -> {
                        _assistantState.value = VoiceAssistantState.Thinking
                    }
                }
            } finally {
                thinkingWatchdog.cancel()
                // CR-07: флаг сбрасываем только для «нашей» эпохи, чтобы не
                // сломать флаг нового сеанса, запущенного поверх отмены.
                if (sessionEpoch.get() == captureEpoch) {
                    isProcessingQuery.set(false)
                }
            }
        }
    }

    private fun handleConfirmationResponse(response: String) {
        // Единый источник распознавания «да/нет» — ConfirmationIntent
        // (общий для голосового флоу и текстового чата).
        handleConfirmationDecision(
            isYes = ConfirmationIntent.isYes(response),
            isNo = ConfirmationIntent.isNo(response)
        )
    }

    /**
     * Подтверждение действия, пришедшее из UI (кнопка в bottom sheet), а не
     * голосом. Спецификация фронтенда (§17) требует, чтобы подтвердить можно
     * было и голосом, и касанием; обе двери ведут в один и тот же код.
     */
    fun confirmPendingToolCallFromUi() {
        if (_currentMode.value != OrchestratorMode.AWAITING_CONFIRMATION) return
        handleConfirmationDecision(isYes = true, isNo = false)
    }

    /** Отмена ожидающего действия из UI. */
    fun cancelPendingToolCallFromUi() {
        if (_currentMode.value != OrchestratorMode.AWAITING_CONFIRMATION) return
        handleConfirmationDecision(isYes = false, isNo = true)
    }

    private fun handleConfirmationDecision(isYes: Boolean, isNo: Boolean) {
        confirmationTimeoutJob?.cancel()

        when {
            // N-02: захватываем pendingToolCall в локальную val ДО ветвления,
            // чтобы не использовать !! и не словить NPE между проверкой
            // `!= null` и smart-cast в многопоточном контексте.
            // Отказ сильнее согласия: «нет, не звони» никогда не выполняет действие.
            isYes && !isNo -> {
                val callToExecute = pendingToolCall
                if (callToExecute == null) {
                    // Гонка: pending сбросили другим cancellation-path —
                    // возвращаемся в standby без краша.
                    startStandbyMode()
                    return
                }
                // Пункт аудита #5: сохраняем токен ДО сброса состояния.
                val tokenToUse = pendingConfirmationToken
                pendingToolCall = null
                pendingConfirmationToken = null
                // Пункт аудита #4: НЕ чистим всю очередь — executeWithBypass
                // извлечёт из неё именно этот вызов, остальные останутся ждать.

                _currentMode.value = OrchestratorMode.AI_THINKING
                _assistantState.value = VoiceAssistantState.Thinking
                // UI mirror: confirmation resolved, execution starts.
                _confirmationPrompt.value = null
                _currentToolCall.value = callToExecute
                // Подтверждённое действие доводится до конца, но если за это время начался
                // новый разговор («Омни, …»), его итог не перебивает новый запрос (аудит 13.12).
                val confirmedEpoch = sessionEpoch.get()

                scope.launch {
                    val confirmedStartedAtMs = System.currentTimeMillis()
                    val result = try {
                        toolExecutor.executeWithBypass(
                            call = callToExecute,
                            confirmationToken = tokenToUse,
                            source = "voice_orchestrator"
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Сбой подтверждённого действия — не висим в «Думаю», а говорим об этом.
                        Log.e(TAG, "confirmed tool call failed", e)
                        CrashCapture.recordHandled("voice_tool", e)
                        null
                    }
                    _lastToolResult.value = result
                    // Остаток многошагового плана после подтверждённого шага.
                    val rest = planContinuation.take(callToExecute.callId)
                    val restText = if (result?.isSuccess == true && rest != null) {
                        try {
                            rest()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e(TAG, "plan continuation failed", e)
                            ""
                        }
                    } else {
                        ""
                    }
                    val voiceResponse = when {
                        result == null -> context.getString(R.string.oshibka_vypolneniya_zaprosa)
                        result.isSuccess && restText.isNotBlank() -> "${result.summary}. $restText"
                        result.isSuccess -> "${result.summary}."
                        // Разрешение/системный UI/неподдерживаемая возможность —
                        // это не «ошибка выполнения», а понятное объяснение.
                        result.isBlockedByAndroid -> permissionHintOr(result.summary, confirmedStartedAtMs)
                        else -> context.getString(R.string.ne_udalos_vypolnit, result.error ?: result.summary)
                    }
                    if (sessionEpoch.get() != confirmedEpoch) {
                        Log.i(TAG, "confirmed action finished after a new interaction started; not announcing")
                        return@launch
                    }
                    _lastAnswer.value = voiceResponse
                    _currentMode.value = OrchestratorMode.TTS_SPEAKING
                    _assistantState.value = VoiceAssistantState.Speaking(voiceResponse)
                    textToSpeechManager.speak(voiceResponse, speechRate, speechPitch)

                    // Пункт аудита #4: следующий запрос подтверждения из очереди.
                    // Голос забирает его себе (owner=VOICE) и токен берёт по callId.
                    toolExecutor.peekPendingConfirmation()?.let { head ->
                        toolExecutor.claimPendingConfirmation(head.toolCall.callId, ConfirmationOwner.VOICE)
                        val next = toolExecutor.findPendingConfirmation(head.toolCall.callId) ?: head
                        pendingToolCall = next.toolCall
                        pendingConfirmationPrompt = next.promptMessage
                        _currentToolCall.value = next.toolCall
                        _confirmationPrompt.value = next.promptMessage
                        _lastToolResult.value = null
                        pendingConfirmationToken =
                            toolExecutor.confirmationTokenFor(next.toolCall.callId)
                        _currentMode.value = OrchestratorMode.AWAITING_CONFIRMATION
                        _assistantState.value = VoiceAssistantState.Speaking(next.promptMessage)
                        textToSpeechManager.speak(next.promptMessage, speechRate, speechPitch)
                    }
                }
            }
            isNo -> {
                val cancelled = pendingToolCall
                pendingToolCall = null
                pendingConfirmationToken = null
                if (cancelled != null) toolExecutor.removePendingConfirmation(cancelled)
                _confirmationPrompt.value = null
                _currentToolCall.value = null
                val cancelMsg = context.getString(R.string.operaciya_otmenena_sir)
                _lastAnswer.value = cancelMsg
                _currentMode.value = OrchestratorMode.TTS_SPEAKING
                _assistantState.value = VoiceAssistantState.Speaking(cancelMsg)
                textToSpeechManager.speak(cancelMsg, speechRate, speechPitch)
            }
            else -> {
                val retryMsg = context.getString(R.string.ne_ponyal_skazhite_da_ili_net)
                _assistantState.value = VoiceAssistantState.Speaking(retryMsg)
                textToSpeechManager.speak(retryMsg, speechRate, speechPitch)

                confirmationTimeoutJob?.cancel()
                confirmationTimeoutJob = scope.launch {
                    awaitListeningTime(CONFIRMATION_TIMEOUT_MS)
                    if (_currentMode.value == OrchestratorMode.AWAITING_CONFIRMATION) {
                        val timeoutMsg = context.getString(R.string.vremya_ozhidaniya_isteklo)
                        _lastAnswer.value = timeoutMsg
                        _assistantState.value = VoiceAssistantState.Speaking(timeoutMsg)
                        textToSpeechManager.speak(timeoutMsg, speechRate, speechPitch)
                        val timedOut = pendingToolCall
                        pendingToolCall = null
                        pendingConfirmationToken = null
                        if (timedOut != null) toolExecutor.removePendingConfirmation(timedOut)
                        _confirmationPrompt.value = null
                        _currentToolCall.value = null
                        delay(2000)
                        startStandbyMode()
                    }
                }
            }
        }
    }

    /**
     * C-02: обработка голосового ответа «да/нет» на вопрос об отправке приватного
     * запроса в облако. Аналогично [handleConfirmationResponse], но вместо вызова
     * инструмента делает повторный вызов [SendPromptUseCase] с флагом
     * cloudExplicitlyAllowed=true.
     */
    private fun handlePrivacyConsentResponse(response: String) {
        confirmationTimeoutJob?.cancel()

        val isYes = ConfirmationIntent.isYes(response)
        val isNo = ConfirmationIntent.isNo(response)
        val consentQuery = pendingCloudConsentQuery
        val consentCaptureEpoch = pendingCloudConsentCaptureEpoch

        when {
            isYes && !isNo -> {
                if (consentQuery == null) {
                    // Гонка — consent уже сброшен (таймаут / отмена / новая сессия).
                    startStandbyMode()
                    return
                }
                // Запоминаем уровень с пришедшего consent, чтобы не
                // пересчитывать классификатор на повторе (H-02), и сбрасываем
                // pending СРАЗУ перед запуском aiJob — чтобы гонка с новым
                // запросом не подхватила чужое состояние.
                val consentLevel = pendingCloudConsentLevel
                pendingCloudConsentQuery = null
                pendingCloudConsentLevel = PrivacyLevel.UNKNOWN
                pendingCloudConsentCaptureEpoch = 0

                _currentMode.value = OrchestratorMode.AI_THINKING
                _assistantState.value = VoiceAssistantState.Thinking

                aiJob?.cancel()
                // §13: повтор после consent — тоже новый запрос: очередь TTS
                // останавливаем, счётчик стрим-предложений заводим заново.
                textToSpeechManager.stop()
                // think-phase: то же, что в processUserQuery — движок жив в
                // AI_THINKING, self-voice guard тот же (TtsState.Speaking).
                wakeWordEngine.start()
                val consentStreamedSentences = AtomicInteger(0)

                aiJob = scope.launch {
                    // Важно: после «да» контекст/эпоха должны совпадать с той,
                    // в которой мы задавали вопрос. Если пользователь уже ушёл
                    // в standby — не выполняем ничего.
                    if (sessionEpoch.get() != consentCaptureEpoch) return@launch
                    val thinkingWatchdog = launchThinkingWatchdog(consentCaptureEpoch, consentStreamedSentences)

                    // H-02: передаём сохранённый уровень как hint; authoritative
                    // classification с учётом systemPrompt+history будет сделана
                    // один раз в SendPromptUseCase.
                    val result = try {
                        sendPromptUseCase(
                            userPrompt = consentQuery,
                            source = RequestSource.VOICE,
                            privacyLevel = consentLevel,
                            cloudExplicitlyAllowed = true,
                            // §13: тот же TTS-стриминг, что и в основном пути.
                            onSentence = { sentence ->
                                if (sessionEpoch.get() == consentCaptureEpoch) {
                                    consentStreamedSentences.incrementAndGet()
                                    textToSpeechManager.speakQueued(sentence, speechRate, speechPitch)
                                }
                            }
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "voice query after cloud consent failed", e)
                        CrashCapture.recordHandled("voice_query", e)
                        Resource.Error(e, context.getString(R.string.oshibka_svyazi_s_ai))
                    }
                    thinkingWatchdog.cancel()
                    if (sessionEpoch.get() != consentCaptureEpoch) return@launch

                    when (result) {
                        is Resource.Success -> {
                            when (val execution = result.data) {
                                is PromptExecutionResult.ConfirmationRequired -> {
                                    // Может потребоваться подтверждение действия (звонок/SMS)
                                    // — делегируем в существующий confirmation-flow.
                                    pendingToolCall = execution.toolCall
                                    pendingConfirmationPrompt = execution.promptMessage
                                    toolExecutor.claimPendingConfirmation(
                                        execution.toolCall.callId,
                                        ConfirmationOwner.VOICE
                                    )
                                    pendingConfirmationToken =
                                        toolExecutor.confirmationTokenFor(execution.toolCall.callId)
                                    _lastAnswer.value = pendingConfirmationPrompt
                                    _currentMode.value = OrchestratorMode.AWAITING_CONFIRMATION
                                    _assistantState.value = VoiceAssistantState.Speaking(pendingConfirmationPrompt)
                                    falseBargeIns = 0
                                armBargeIn(pendingConfirmationPrompt)
                                textToSpeechManager.speak(pendingConfirmationPrompt, speechRate, speechPitch)
                                }
                                is PromptExecutionResult.DirectAnswer -> {
                                    _lastAnswer.value = execution.text
                                    _currentMode.value = OrchestratorMode.TTS_SPEAKING
                                    _assistantState.value = VoiceAssistantState.Speaking(execution.text)
                                    // §13: стрим уже озвучил ответ — целиком не повторяем.
                                    if (consentStreamedSentences.get() == 0) {
                                        textToSpeechManager.speak(execution.text, speechRate, speechPitch)
                                    }
                                }
                            }
                        }
                        is Resource.NeedsConsent -> {
                            // Не должно случиться (cloudExplicitlyAllowed=true),
                            // но fail-safe — возвращаемся в standby.
                            startStandbyMode()
                        }
                        is Resource.Error -> {
                            announceFailure(
                                result.message.orEmpty().ifBlank { context.getString(R.string.oshibka_svyazi_s_ai) }
                            )
                        }
                        is Resource.Loading -> Unit
                    }
                }
            }
            isNo -> {
                pendingCloudConsentQuery = null
                pendingCloudConsentLevel = PrivacyLevel.UNKNOWN
                pendingCloudConsentCaptureEpoch = 0
                val declineMsg = context.getString(R.string.cloud_consent_declined)
                _lastAnswer.value = declineMsg
                _currentMode.value = OrchestratorMode.TTS_SPEAKING
                _assistantState.value = VoiceAssistantState.Speaking(declineMsg)
                textToSpeechManager.speak(declineMsg, speechRate, speechPitch)
            }
            else -> {
                val retryMsg = context.getString(R.string.ne_ponyal_skazhite_da_ili_net)
                _assistantState.value = VoiceAssistantState.Speaking(retryMsg)
                textToSpeechManager.speak(retryMsg, speechRate, speechPitch)

                confirmationTimeoutJob?.cancel()
                confirmationTimeoutJob = scope.launch {
                    awaitListeningTime(CONFIRMATION_TIMEOUT_MS)
                    if (sessionEpoch.get() != consentCaptureEpoch) return@launch
                    if (_currentMode.value == OrchestratorMode.AWAITING_PRIVACY_CONSENT) {
                        val timeoutMsg = context.getString(R.string.cloud_consent_timeout)
                        _lastAnswer.value = timeoutMsg
                        _assistantState.value = VoiceAssistantState.Speaking(timeoutMsg)
                        textToSpeechManager.speak(timeoutMsg, speechRate, speechPitch)
                        pendingCloudConsentQuery = null
                        pendingCloudConsentLevel = PrivacyLevel.UNKNOWN
                        pendingCloudConsentCaptureEpoch = 0
                        delay(2000)
                        startStandbyMode()
                    }
                }
            }
        }
    }

    private fun observeTtsEngine() {
        scope.launch {
            textToSpeechManager.ttsState.collectLatest { ttsState ->
                when (ttsState) {
                    is TtsState.Speaking -> onSpeechStartedForBargeIn()
                    is TtsState.Done, is TtsState.Ready, is TtsState.Error -> onSpeechStoppedForBargeIn()
                    else -> Unit
                }
                when (ttsState) {
                    is TtsState.Speaking -> {
                        // Self-voice guard (think-phase): собственное аудио OMNIX
                        // не должно попадать в wake-движок — «Omni» из уст
                        // ассистента = self-trigger. Одна точка покрывает все
                        // места старта TTS, включая стриминг §13 (speakQueued
                        // при режиме, который всё ещё AI_THINKING).
                        wakeWordEngine.stop()
                    }
                    is TtsState.Done -> {
                        when (_currentMode.value) {
                            OrchestratorMode.TTS_SPEAKING -> {
                                openContinuousConversationWindow()
                            }
                            OrchestratorMode.AWAITING_CONFIRMATION -> {
                                wakeWordEngine.stop()
                                speechRecognizerManager.startListening()
                            }
                            // C-02: после фразы «отправить в облако?» начинаем слушать ответ.
                            OrchestratorMode.AWAITING_PRIVACY_CONSENT -> {
                                wakeWordEngine.stop()
                                speechRecognizerManager.startListening()
                            }
                            OrchestratorMode.LIVE_EAR_INTERPRETER -> {
                                // Распознавание идёт параллельно с переводом в ухо и не
                                // перезапускается после каждого куска (иначе терялись бы слова).
                                // Запускаем его один раз — после фразы о включении режима.
                                if (liveListenPending) startLiveListening()
                            }
                            OrchestratorMode.STANDBY_WAKE_WORD -> resumeWakeWordAfterSpeech()
                            else -> Unit
                        }
                    }
                    // Речь прервана (stop) — тоже конец фразы.
                    is TtsState.Ready -> resumeWakeWordAfterSpeech()
                    // Озвучка не удалась (нет движка или голоса). Раньше любой режим уходил в
                    // standby: ответ исчезал с экрана, а вопрос «Отправить SMS маме?» молча
                    // сбрасывался (аудит 13.12).
                    is TtsState.Error -> when (_currentMode.value) {
                        OrchestratorMode.LIVE_EAR_INTERPRETER -> Unit
                        // Вопрос виден на экране — слушаем ответ, как после озвучки.
                        OrchestratorMode.AWAITING_CONFIRMATION,
                        OrchestratorMode.AWAITING_PRIVACY_CONSENT -> {
                            wakeWordEngine.stop()
                            speechRecognizerManager.startListening()
                        }
                        OrchestratorMode.TTS_SPEAKING -> keepAnswerOnScreen(_lastAnswer.value)
                        else -> startStandbyMode()
                    }
                    else -> Unit
                }
            }
        }
    }

    /**
     * Фраза закончилась, а ассистент ждёт «Omni»: движок, остановленный на
     * время речи, включаем обратно. Синтезатор общий — ответы чата и
     * автоматизаций тоже озвучиваются, — и раньше после такой фразы движок
     * оставался выключенным: режим «жду Omni», но никто не слушал
     * (отчёт владельца 2026-10-21, v305).
     */
    private fun resumeWakeWordAfterSpeech() {
        if (isServiceActive && _currentMode.value == OrchestratorMode.STANDBY_WAKE_WORD) {
            wakeWordEngine.start()
        }
    }

    private fun openContinuousConversationWindow() {
        if (!isServiceActive) return
        _currentMode.value = OrchestratorMode.CONTINUOUS_CONVERSATION
        // На экране видно, что OMNIX ещё слушает и можно говорить без «Омни».
        _assistantState.value = VoiceAssistantState.Listening
        wakeWordEngine.stop()
        speechRecognizerManager.startListening()
        armFollowUpWindow()
    }

    /**
     * Фраза в окне продолжения (без обязательного «Омни») адресована OMNIX: есть «Омни» или
     * она похожа на вопрос, команду или продолжение разговора ([FollowUpAddressee]), либо
     * последний ответ OMNIX сам был вопросом — тогда фраза считается ответом на него.
     */
    private fun isAddressedFollowUp(raw: String, query: String): Boolean {
        val addressed = WakeWordExtractor.containsWakeWord(raw, wakeKeywords) ||
            FollowUpAddressee.isForAssistant(query, assistantAsked = _lastAnswer.value.trimEnd().endsWith("?"))
        if (!addressed) Log.d(TAG, "follow-up ignored: not addressed to the assistant (chars=${query.length})")
        return addressed
    }

    /**
     * Ждёт [ms] времени, когда OMNIX молчит и слушает ответ. Пока звучит его собственный
     * вопрос («Позвонить маме? Подтвердите»), время не идёт: раньше 10 с считались с начала
     * вопроса, и на «да» оставалось несколько секунд (отчёт владельца 2026-11-26:
     * «Время ожидания истекло. Операция отменена»).
     */
    private suspend fun awaitListeningTime(ms: Long) {
        var listened = 0L
        while (listened < ms) {
            delay(LISTEN_TICK_MS)
            if (textToSpeechManager.ttsState.value !is TtsState.Speaking) listened += LISTEN_TICK_MS
        }
    }

    /** Следующую фразу OMNIX ([text]) можно перебить. */
    private fun armBargeIn(text: String) {
        bargeInArmedText = text.takeIf { it.isNotBlank() && falseBargeIns < MAX_FALSE_BARGE_INS }
        speakingStartedAt = 0L
    }

    /** OMNIX начал говорить: через мгновение начинаем слушать, не перебивают ли его. */
    private fun onSpeechStartedForBargeIn() {
        val mode = _currentMode.value
        if (bargeInArmedText == null || bargeInListener != null) return
        if (mode != OrchestratorMode.TTS_SPEAKING && mode != OrchestratorMode.AWAITING_CONFIRMATION) return
        // Без наушников ответ идёт из динамика телефона, и микрофон слышит самого OMNIX:
        // «перебивание» срабатывало на собственный голос и обрывало ответ.
        if (!bluetoothAudioRouter.isHeadsetConnected()) return
        speakingStartedAt = latencyMetrics.nowMs()
        bargeInStartJob?.cancel()
        bargeInStartJob = scope.launch {
            delay(BARGE_IN_START_DELAY_MS)
            val now = _currentMode.value
            if (bargeInArmedText == null ||
                (now != OrchestratorMode.TTS_SPEAKING && now != OrchestratorMode.AWAITING_CONFIRMATION)
            ) return@launch
            val listener = BargeInListener(
                onBargeIn = { preRoll -> scope.launch { onBargeIn(preRoll) } },
                onFrameAfterTrigger = { frame -> bargeInFeeder?.push(frame) }
            )
            val opened = withContext(Dispatchers.IO) { listener.start() }
            if (!opened) return@launch
            if (bargeInArmedText == null || _currentMode.value !in BARGE_IN_MODES) {
                withContext(Dispatchers.IO) { listener.stop() }
                return@launch
            }
            bargeInListener = listener
        }
    }

    /** OMNIX договорил (или его остановили): слушать перебивание больше не нужно. */
    private fun onSpeechStoppedForBargeIn() {
        // После перебивания запись продолжает кормить распознаватель — её не трогаем.
        if (bargeInPending || bargeInFeeder != null) return
        bargeInStartJob?.cancel()
        bargeInArmedText = null
        stopBargeInListener()
    }

    /**
     * Человек перебил: OMNIX сразу замолкает и слушает. Последняя секунда звука уходит в
     * распознаватель вместе с продолжением (Android 13+), чтобы не потерять начало фразы.
     */
    private fun onBargeIn(preRoll: List<ShortArray>) {
        val mode = _currentMode.value
        val text = bargeInArmedText
        if (text == null || mode !in BARGE_IN_MODES) {
            stopBargeInListener()
            return
        }
        Log.i(TAG, "barge-in: user interrupted in mode=$mode")
        bargeInSpokenMs = if (speakingStartedAt > 0) latencyMetrics.nowMs() - speakingStartedAt else 0L
        bargeInText = text
        bargeInArmedText = null
        bargeInPending = mode == OrchestratorMode.TTS_SPEAKING
        bargeInEcho = EchoGuard().also { it.onSpoken(text, System.currentTimeMillis()) }
        textToSpeechManager.stop()
        if (mode == OrchestratorMode.TTS_SPEAKING) _currentMode.value = OrchestratorMode.LISTENING_USER_QUERY
        _assistantState.value = VoiceAssistantState.Listening

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val feeder = PcmPipeFeeder().also { it.start() }
            preRoll.forEach(feeder::push)
            bargeInFeeder = feeder
            speechRecognizerManager.startListening(audioSource = { feeder.newSession() })
        } else {
            stopBargeInListener()
            speechRecognizerManager.startListening()
        }
        if (bargeInPending) {
            bargeInTimeoutJob?.cancel()
            bargeInTimeoutJob = scope.launch {
                delay(BARGE_IN_LISTEN_MS)
                if (bargeInPending && _currentMode.value == OrchestratorMode.LISTENING_USER_QUERY) {
                    speechRecognizerManager.stopListening()
                    resumeAfterFalseBargeIn()
                }
            }
        }
    }

    /**
     * Что сказал перебивший: «стоп» — замолчать и ждать; совпадает с собственной фразой OMNIX
     * (эхо) или пусто — продолжить с прерванного предложения; иначе — обычный новый запрос.
     * @return true — обработано здесь.
     */
    private fun handleBargeInUtterance(text: String): Boolean {
        bargeInTimeoutJob?.cancel()
        val t = text.trim()
        when {
            t.isEmpty() -> resumeAfterFalseBargeIn()
            BargeInPhrases.isStop(t) -> {
                endBargeIn()
                openContinuousConversationWindow()
            }
            bargeInEcho?.isEcho(t, System.currentTimeMillis()) == true -> resumeAfterFalseBargeIn()
            else -> {
                endBargeIn()
                return false
            }
        }
        return true
    }

    /** Ложное перебивание: продолжаем с начала прерванного предложения. */
    private fun resumeAfterFalseBargeIn() {
        val text = bargeInText
        val spoken = bargeInSpokenMs
        endBargeIn()
        falseBargeIns++
        val rest = ResumePoint.remainder(text, spoken, speechRate)
        if (rest.isBlank()) {
            openContinuousConversationWindow()
            return
        }
        Log.i(TAG, "barge-in was not speech — resuming answer")
        _currentMode.value = OrchestratorMode.TTS_SPEAKING
        _assistantState.value = VoiceAssistantState.Speaking(rest)
        armBargeIn(rest)
        textToSpeechManager.speak(rest, speechRate, speechPitch)
    }

    private fun endBargeIn() {
        bargeInPending = false
        bargeInTimeoutJob?.cancel()
        bargeInEcho = null
        finishBargeInCapture()
    }

    /** Звук после перебивания больше не нужен распознавателю. */
    private fun finishBargeInCapture() {
        stopBargeInListener()
        bargeInFeeder?.stop()
        bargeInFeeder = null
    }

    private fun stopBargeInListener() {
        bargeInListener?.stop()
        bargeInListener = null
    }

    private fun disarmBargeIn() {
        bargeInStartJob?.cancel()
        bargeInArmedText = null
        endBargeIn()
    }

    /** (Пере)запускает отсчёт окна продолжения; по его истечении — ожидание «Омни». */
    private fun armFollowUpWindow() {
        followUpWindowJob?.cancel()
        followUpWindowJob = scope.launch {
            delay(FOLLOW_UP_WINDOW_MS)
            if (_currentMode.value == OrchestratorMode.CONTINUOUS_CONVERSATION) {
                startStandbyMode()
            }
        }
    }

    /**
     * Отмена in-flight голосового взаимодействия (без chime и без возврата в
     * STANDBY — продолжение определяет вызывающий): эпоха CR-07 инвалидирует
     * поздние результаты отменённого aiJob, TTS-очередь сбрасывается (§13),
     * pending-состояния чистятся.
     */
    private fun cancelInFlightInteraction() {
        disarmBargeIn()
        silenceJob?.cancel()
        followUpWindowJob?.cancel()
        confirmationTimeoutJob?.cancel()
        confirmationTimeoutJob = null
        // CR-07: инкремент эпохи — поздний результат aiJob (даже «вернувшийся»
        // после отмены) отбрасывается обеими проверками эпохи и не мутирует
        // контур.
        sessionEpoch.incrementAndGet()
        pendingToolCall = null
        pendingConfirmationToken = null
        pendingConfirmationPrompt = ""
        pendingCloudConsentQuery = null
        pendingCloudConsentLevel = PrivacyLevel.UNKNOWN
        pendingCloudConsentCaptureEpoch = 0
        toolExecutor.clearPendingConfirmation()
        isProcessingQuery.set(false)
        aiJob?.cancel()
        aiJob = null
        // §13: очередь TTS сбрасываем (стриминг / недосказанный ответ).
        textToSpeechManager.stop()
        _currentToolCall.value = null
        _confirmationPrompt.value = null
        _lastToolResult.value = null
    }

    private fun handleCancel() {
        cancelInFlightInteraction()
        playCancelChime()
        startStandbyMode(stopSignal = false)
    }

    /**
     * Страж «Думаю»: ответа ИИ нет [THINKING_TIMEOUT_MS] и ничего не прозвучало — говорим, что
     * не успели, и возвращаемся в ожидание. Запускается внутри задачи запроса: её отмена
     * (стоп, новое «Омни», ответ пришёл) отменяет и стража.
     */
    private fun CoroutineScope.launchThinkingWatchdog(captureEpoch: Int, streamedSentences: AtomicInteger): Job =
        launch {
            delay(THINKING_TIMEOUT_MS)
            if (sessionEpoch.get() == captureEpoch &&
                _currentMode.value == OrchestratorMode.AI_THINKING &&
                streamedSentences.get() == 0
            ) {
                Log.w(TAG, "thinking watchdog: no answer in $THINKING_TIMEOUT_MS ms")
                announceFailure(context.getString(R.string.voice_answer_timeout))
            }
        }

    /** Ответ не озвучен: ждём «Омни», а текст ответа оставляем на экране, чтобы его прочитать. */
    private fun keepAnswerOnScreen(answer: String) {
        startStandbyMode()
        if (answer.isBlank() || _currentMode.value != OrchestratorMode.STANDBY_WAKE_WORD) return
        val shown = VoiceAssistantState.Speaking(answer)
        _assistantState.value = shown
        failureClearJob?.cancel()
        failureClearJob = scope.launch {
            delay(UNSPOKEN_ANSWER_SHOWN_MS)
            if (_currentMode.value == OrchestratorMode.STANDBY_WAKE_WORD && _assistantState.value == shown) {
                _assistantState.value = VoiceAssistantState.Idle
            }
        }
    }

    /**
     * Сбой, о котором человек должен узнать (нет интернета, микрофона, ответа ИИ): возврат
     * в ожидание «Омни», сообщение на экране и голосом. Движок фразы гасится на время речи
     * self-voice guard'ом и включается снова по её окончании ([resumeWakeWordAfterSpeech]).
     */
    private fun announceFailure(message: String, kind: VoiceErrorKind? = null) {
        startStandbyMode(stopSignal = false)
        if (_currentMode.value != OrchestratorMode.STANDBY_WAKE_WORD) return
        val shown = VoiceAssistantState.Error(message, kind = kind)
        _lastAnswer.value = message
        _assistantState.value = shown
        textToSpeechManager.speak(message, speechRate, speechPitch)
        failureClearJob?.cancel()
        failureClearJob = scope.launch {
            delay(FAILURE_SHOWN_MS)
            if (_currentMode.value == OrchestratorMode.STANDBY_WAKE_WORD && _assistantState.value == shown) {
                _assistantState.value = VoiceAssistantState.Idle
            }
        }
    }

    /**
     * «Omni» в фазе AI_THINKING — голосовой barge-in: отменяем in-flight
     * запрос и СРАЗУ слушаем новую команду (пользователь сказал wake word,
     * чтобы сказать что-то новое — повторять его не заставляем). Сигнал —
     * wake, а не cancel: для пользователя это сработавший wake word.
     * Движок гасится в switchToSpeechRecognition (STT забирает микрофон).
     */
    private fun onWakeWordDetectedDuringThinking(detection: WakeWordDetection) {
        Log.i(
            TAG,
            "wakeword '${detection.wakeWord}' in AI_THINKING: cancelling in-flight " +
                "query, listening for new command (score=${detection.score} " +
                "infer=${detection.inferenceLatencyMs}ms)",
        )
        cancelInFlightInteraction()
        switchToSpeechRecognition(chime = true)
    }

    private val wakeChime by lazy { SoftChime.wake() }
    private val cancelChime by lazy { SoftChime.cancel() }
    private val stoppedChime by lazy { SoftChime.stopped() }
    private var stoppedChimeJob: Job? = null

    private fun isListeningToCommand(): Boolean =
        _currentMode.value == OrchestratorMode.LISTENING_USER_QUERY || _currentMode.value == OrchestratorMode.CONTINUOUS_CONVERSATION

    /** «Больше не слушаю»: команда принята или человек промолчал. Если уже слушаем снова или отвечаем — лишний. */
    private fun playStoppedChime() {
        stoppedChimeJob?.cancel()
        stoppedChimeJob = scope.launch {
            delay(speechRecognizerManager.soundBackInMs())
            if (isListeningToCommand() || textToSpeechManager.ttsState.value is TtsState.Speaking) return@launch
            runCatching { SoftChime.play(stoppedChime) }.onFailure { Log.e(TAG, "stopped chime failed", it) }
        }
    }

    private fun playWakeChime() {
        try {
            SoftChime.play(wakeChime)
        } catch (e: Exception) {
            Log.e(TAG, "playWakeChime: не удалось проиграть звук", e)
        }
    }

    private fun playCancelChime() {
        try {
            SoftChime.play(cancelChime)
        } catch (e: Exception) {
            Log.e(TAG, "playCancelChime: не удалось проиграть звук", e)
        }
    }

    /**
     * EAR-MODE (phone call): был ли активен синхронный переводчик на момент
     * звонка — чтобы resumeAfterPhoneCall вернул именно его, а не молча
     * сбросил пользователя в wake-word STANDBY.
     */
    @Volatile
    private var interpreterActiveBeforeCall = false

    fun pauseForPhoneCall() {
        interpreterActiveBeforeCall = _currentMode.value == OrchestratorMode.LIVE_EAR_INTERPRETER
        stopAll()
        _currentMode.value = OrchestratorMode.PAUSED_CALL_OR_SLEEP
    }

    fun resumeAfterPhoneCall() {
        if (isServiceActive) {
            if (interpreterActiveBeforeCall) {
                interpreterActiveBeforeCall = false
                Log.d(TAG, "resumeAfterPhoneCall: restoring LIVE_EAR_INTERPRETER")
                startLiveEarInterpreter()
            } else {
                enterActivePipeline()
            }
        }
    }

    fun stopAll() {
        interactionFocus.release()
        disarmBargeIn()
        silenceJob?.cancel()
        earlyCheckJob?.cancel()
        followUpWindowJob?.cancel()
        confirmationTimeoutJob?.cancel()
        confirmationTimeoutJob = null
        // CR-22: отменяем in-flight перевод при любом останове.
        translationJob?.cancel()
        translationJob = null
        stopLiveSession()

        sessionEpoch.incrementAndGet()
        aiJob?.cancel()
        aiJob = null
        pendingToolCall = null
        pendingConfirmationPrompt = ""
        pendingConfirmationToken = null
        toolExecutor.clearPendingConfirmation()
        isProcessingQuery.set(false)
        wakeWordEngine.stop()
        speechRecognizerManager.stopListening()
        textToSpeechManager.stop()
    }

    /**
     * Служба остановлена (ассистент выключен). Останавливаем всё, но общие
     * компоненты НЕ уничтожаем: распознавание, озвучка и роутер наушников —
     * синглтоны на весь процесс, и после destroy() восстановиться они не умели.
     * Раньше ВЫКЛ→ВКЛ без перезапуска приложения оставлял OMNIX глухим: фраза
     * срабатывала, а STT молча не стартовал (отзыв владельца на v344).
     */
    fun destroy() {
        stopAll()
        isServiceActive = false
        orchestratorJob.cancel()
        if (mediaRouteCallbackRegistered) {
            runCatching {
                (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                    .unregisterAudioPlaybackCallback(mediaRouteCallback)
            }
            mediaRouteCallbackRegistered = false
        }
        runCatching { wakeWordEngine.destroy() }
            .onFailure { Log.e(TAG, "destroy: wakeWordEngine.destroy() failed", it) }
        // Звонковый режим и SCO не должны пережить выключенного ассистента.
        runCatching { bluetoothAudioRouter.routeAudioToSpeaker() }
            .onFailure { Log.e(TAG, "destroy: routeAudioToSpeaker() failed", it) }
        try {
            toneGenerator?.release()
        } catch (e: Exception) {
            Log.e(TAG, "releaseToneGenerator: не удалось освободить ToneGenerator", e)
        }
        toneGenerator = null
    }
}
