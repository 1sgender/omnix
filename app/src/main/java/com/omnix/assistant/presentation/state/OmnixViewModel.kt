package com.omnix.assistant.presentation.state

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.R
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.core.network.CloudProcessingMonitor
import com.omnix.assistant.core.network.NetworkMonitor
import com.omnix.assistant.update.OtaDownloadMonitor
import com.omnix.assistant.update.OtaDownloadSnapshot
import com.omnix.assistant.update.otaArcFraction
import com.omnix.assistant.data.preferences.OmnixExperienceStore
import com.omnix.assistant.domain.models.VoiceAssistantState
import com.omnix.assistant.voice.orchestrator.OrchestratorMode
import com.omnix.assistant.voice.orchestrator.VoiceInteractionOrchestrator
import com.omnix.assistant.core.battery.BatteryOptimizationHelper
import com.omnix.assistant.voice.service.AssistantAutoStart
import com.omnix.assistant.voice.service.OmnixVoiceService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * The single producer of [OmnixUiState] (§14, §60, §63).
 *
 * Every screen observes this one state object: Home, the Core, the status
 * line, the confirmation sheet and the voice feedback all read the same
 * fields, so they physically cannot disagree with each other or with the
 * voice pipeline.
 *
 * The view model owns no business logic. It combines flows that already exist
 * — the orchestrator, the audio router, connectivity and stored experience —
 * and translates them through [OmnixStateMapper] and [ActionMapper].
 */
@HiltViewModel
class OmnixViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val orchestrator: VoiceInteractionOrchestrator,
    private val clipRepository: ClipRepository,
    private val experienceStore: OmnixExperienceStore,
    networkMonitor: NetworkMonitor,
    cloudProcessingMonitor: CloudProcessingMonitor,
    otaDownloadMonitor: OtaDownloadMonitor
) : ViewModel() {

    /** Set by the pairing screen while it actively searches for a Clip. */
    private val searching = MutableStateFlow(false)

    /** Re-read after every permission result so the UI reflects reality. */
    private val microphoneGranted = MutableStateFlow(hasMicrophonePermission())

    /**
     * Success ~1 s hold (Executing -> Success -> Idle). The latch decides by
     * clock; [successTick] only forces a recompute after the window lapses,
     * because the underlying voice signals stay parked (and silent) while
     * Success is on screen.
     */
    private val successLatch = OmnixSuccessLatch()
    private val successTick = MutableStateFlow(0L)
    private var successTickJob: Job? = null

    private val thresholds = MutableStateFlow(GuidanceThresholds())

    private val clip: StateFlow<ClipState> =
        clipRepository.clipStateIn(viewModelScope, searching)

    private val isOnline: StateFlow<Boolean> = networkMonitor.isOnline
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /**
     * Бейдж CLOUD на ядре: истинно, пока OmnixApiClient выполняет хотя бы
     * один облачный запрос (голос или чат). Сигнал — реальный трафик.
     */
    private val cloudActive: StateFlow<Boolean> = cloudProcessingMonitor.active
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /**
     * Voice-layer inputs, grouped so the final `combine` stays readable.
     * Kotlin's `combine` tops out at five flows before it needs an array.
     */
    private data class VoiceSignals(
        val phase: OmnixPhase,
        val audioLevel: Float,
        val action: ActionSnapshot?,
        val confirmationPrompt: String?,
        val lastInteraction: LastInteraction?
    )

    private val voiceSignalsBase: StateFlow<VoiceSignals> = combine(
        orchestrator.assistantState,
        orchestrator.currentMode,
        orchestrator.currentToolCall,
        orchestrator.lastToolResult,
        orchestrator.audioLevel
    ) { assistantState, mode, toolCall, toolResult, level ->
        val online = isOnline.value
        val phase = OmnixStateMapper.phaseOf(
            assistantState,
            mode,
            toolCall,
            online,
            toolResult,
            knownErrors = if (assistantState is VoiceAssistantState.Error) knownVoiceErrors() else emptyMap()
        )
        VoiceSignals(
            phase = phase,
            audioLevel = level,
            action = snapshotOf(mode, toolCall, toolResult),
            confirmationPrompt = orchestrator.confirmationPrompt.value,
            lastInteraction = lastInteractionOf()
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        VoiceSignals(OmnixPhase.Idle, 0f, null, null, null)
    )

    private val voiceSignals: StateFlow<VoiceSignals> = combine(
        voiceSignalsBase,
        successTick,
        orchestrator.spokenSentence
    ) { voice, _, sentence ->
        val phase = successLatch.resolve(voice.phase)
        // Во время речи — предложение, которое звучит сейчас, а не начало всего ответа.
        voice.copy(phase = if (phase is OmnixPhase.Speaking && !sentence.isNullOrBlank()) OmnixPhase.Speaking(sentence) else phase)
    }.onEach { voice ->
        if (voice.phase is OmnixPhase.Success) scheduleSuccessExpiry() else cancelSuccessExpiry()
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        VoiceSignals(OmnixPhase.Idle, 0f, null, null, null)
    )

    /**
     * One-shot recompute just after the Success window lapses so the latch
     * can settle to Idle. Guarded: while Success is on screen the job is
     * scheduled once, never restarted (otherwise the hold would stretch).
     */
    private fun scheduleSuccessExpiry() {
        if (successTickJob?.isActive == true) return
        successTickJob = viewModelScope.launch {
            delay(OmnixSuccessLatch.DISPLAY_MS + SUCCESS_TICK_SLACK_MS)
            successTick.value += 1
        }
    }

    private fun cancelSuccessExpiry() {
        successTickJob?.cancel()
        successTickJob = null
    }

    companion object {
        private const val LISTEN_AFTER_START_TIMEOUT_MS = 4_000L
        /** Slack so the recompute strictly lands after the latch window. */
        private const val SUCCESS_TICK_SLACK_MS = 100L

        /** Сколько ждём, пока служба подтвердит включение или выключение. */
        private const val POWER_CONFIRM_TIMEOUT_MS = 6_000L
    }

    /** Stored experience signals that drive progressive disclosure (§10, §82). */
    private val guidance: StateFlow<GuidanceLevel> = combine(
        experienceStore.successfulCommands,
        experienceStore.firstCommandCompleted,
        thresholds
    ) { commands, firstDone, limits ->
        limits.levelFor(commands, firstDone)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GuidanceLevel.New)

    /**
     * Non-voice inputs, grouped so the final `combine` stays within Kotlin's
     * five-flow typed overload — adding cloud activity made the flat version
     * six flows (same reason [VoiceSignals] exists).
     */
    private data class EnvironmentSignals(
        val clip: ClipState,
        val isOnline: Boolean,
        val guidance: GuidanceLevel,
        val microphoneGranted: Boolean,
        val otaDownload: OtaDownloadSnapshot?
    )

    private val environmentSignals: StateFlow<EnvironmentSignals> = combine(
        clip,
        isOnline,
        guidance,
        microphoneGranted,
        otaDownloadMonitor.snapshot
    ) { clipState, online, guidanceLevel, micGranted, otaSnapshot ->
        EnvironmentSignals(
            clip = clipState,
            isOnline = online,
            guidance = guidanceLevel,
            microphoneGranted = micGranted,
            otaDownload = otaSnapshot
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        // Реальные стартовые значения (а не заглушки), чтобы первая эмиссия
        // uiState не мигнула ложным systemState (например, «нет микрофона»).
        EnvironmentSignals(
            clip = ClipState.Unknown,
            isOnline = true,
            guidance = GuidanceLevel.New,
            microphoneGranted = microphoneGranted.value,
            otaDownload = null
        )
    )

    /**
     * Переход питания, который сейчас выполняет служба (STARTING / STOPPING);
     * null — переходов нет и на экране фактическое состояние службы.
     */
    private val powerTransition = MutableStateFlow<AssistantPower?>(null)
    private val powerError = MutableStateFlow<AssistantPowerError?>(null)
    private var powerJob: Job? = null

    private data class PowerSignals(val power: AssistantPower, val error: AssistantPowerError?)

    private val powerSignals: StateFlow<PowerSignals> = combine(
        orchestrator.serviceActive,
        powerTransition,
        powerError
    ) { active, transition, error ->
        PowerSignals(resolveAssistantPower(active, transition), error)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        PowerSignals(resolveAssistantPower(orchestrator.serviceActive.value, null), null)
    )

    /** The one state the whole frontend renders. */
    val uiState: StateFlow<OmnixUiState> = combine(
        voiceSignals,
        environmentSignals,
        cloudActive,
        powerSignals
    ) { voice, env, cloudProcessing, powerState ->
        val systemState = OmnixStateMapper.systemStateOf(
            clip = env.clip,
            isOnline = env.isOnline,
            microphoneGranted = env.microphoneGranted,
            accessExpired = false,
            // The Clip is only *required* when the user chose headset-only
            // mode; otherwise the phone microphone is a valid path (§20).
            requireClip = false
        )
        OmnixUiState(
            phase = voice.phase,
            clip = env.clip,
            isOnline = env.isOnline,
            isCloudProcessing = cloudProcessing,
            assistantPower = powerState.power,
            assistantPowerError = powerState.error,
            audioLevel = voice.audioLevel,
            action = voice.action,
            confirmation = confirmationOf(voice),
            lastInteraction = voice.lastInteraction,
            systemState = systemState,
            guidance = env.guidance,
            otaDownloadProgress = otaArcFraction(env.otaDownload)
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OmnixUiState())

    init {
        // Ассистент был включён и не выключался пользователем, но служба не
        // идёт (перезагрузка, обновление, система убила процесс) — приложение
        // на экране, поднимать микрофонную службу сейчас можно.
        // Тихо: только вернуть ожидание «Омни», без сигнала и записи — человек
        // открыл приложение, а не позвал ассистента.
        if (AssistantAutoStart.isEnabled(context) && !orchestrator.serviceActive.value) {
            startAssistant(listenAfterStart = false)
        }

        // A real, persisted signal for progressive disclosure: one increment
        // per successfully completed action, never a fabricated counter (§10).
        orchestrator.lastToolResult
            .onEach { result ->
                if (result != null && result.isSuccess) {
                    experienceStore.recordSuccessfulCommand()
                }
            }
            .launchIn(viewModelScope)

        // "Last seen" for the Clip must come from an observed connection.
        clip.onEach { state ->
            if (state is ClipState.Connected && state.deviceName.isNotBlank()) {
                clipRepository.onClipConnected(state.deviceName)
            }
        }.launchIn(viewModelScope)
    }

    private fun snapshotOf(
        mode: OrchestratorMode,
        call: ToolCall?,
        result: ToolExecutionResult?
    ): ActionSnapshot? {
        if (call == null) return null
        return when {
            result != null -> ActionMapper.completed(call, result)
            mode == OrchestratorMode.AWAITING_CONFIRMATION -> ActionMapper.pendingConfirmation(call)
            else -> ActionMapper.executing(call)
        }
    }

    private fun confirmationOf(voice: VoiceSignals): ConfirmationRequest? {
        val prompt = voice.confirmationPrompt ?: return null
        return ConfirmationRequest(
            title = prompt,
            detail = voice.action?.target,
            confirmLabel = context.getString(com.omnix.assistant.R.string.omnix_confirm_confirm),
            cancelLabel = context.getString(com.omnix.assistant.R.string.omnix_cancel),
            voiceEnabled = true,
            action = voice.action
        )
    }

    /**
     * Ошибки голосового слоя, которые он пишет готовыми строками: сверяем
     * точный текст на текущем языке, а не ищем русские слова — иначе на
     * туркменском, турецком, узбекском и казахском всё становилось
     * «Не получилось», а без сети — «Нет интернета».
     */
    private fun knownVoiceErrors(): Map<String, SystemStateType> = mapOf(
        // Движок «Омни» остановился: чаще всего микрофон занят другим приложением.
        context.getString(R.string.wakeword_engine_unavailable) to SystemStateType.MICROPHONE_UNAVAILABLE,
        context.getString(R.string.podklyuchite_naushniki_dlya_raboty) to SystemStateType.CLIP_DISCONNECTED,
        context.getString(R.string.podklyuchite_naushniki) to SystemStateType.CLIP_DISCONNECTED,
        context.getString(R.string.naushniki_otklyucheny_ozhidanie) to SystemStateType.CLIP_DISCONNECTED
    )

    private fun lastInteractionOf(): LastInteraction? {
        val query = orchestrator.lastQuery.value
        val answer = orchestrator.lastAnswer.value
        if (query.isBlank() || answer.isBlank()) return null
        return LastInteraction(query, answer, System.currentTimeMillis())
    }

    private fun hasMicrophonePermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /** Called after any permission dialog so the UI reflects the real grant. */
    fun refreshPermissions() {
        val granted = hasMicrophonePermission()
        microphoneGranted.value = granted
        // Доступ уже дали: «нужен доступ к микрофону» больше не показываем.
        if (granted) powerError.compareAndSet(AssistantPowerError.MICROPHONE_PERMISSION, null)
    }

    /**
     * True once the system microphone prompt has actually been shown. The
     * first-run mic step uses it to tell "never asked" from "denied": a
     * settings link is offered only after the user had a chance to answer
     * the prompt (mock 2026-09-24).
     */
    val microphonePrompted: StateFlow<Boolean> = experienceStore.microphonePrompted
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Persisted when the prompt is launched, not when the user answers. */
    fun markMicrophonePrompted() {
        viewModelScope.launch { experienceStore.setMicrophonePrompted(true) }
    }

    /**
     * «Подключить наушники»: перепроверить соединение, пока пользователь
     * подключает их в системных настройках. Статус «Поиск…» здесь больше не
     * включается: в v344 его никто не выключал, и он висел до подключения.
     */
    fun refreshHeadphones() {
        searching.value = false
        clipRepository.refresh()
    }

    /**
     * Нажатие на логотип: включить или выключить ассистента. Запуск и остановка
     * идут через [OmnixVoiceService] — тот же путь, что у системы и уведомления.
     * Пока служба не подтвердила переход, повторные нажатия игнорируются: два
     * экземпляра ассистента не поднимутся.
     */
    fun onLogoTap() {
        if (powerTransition.value != null) return
        // Работающий ассистент: тап по логотипу сразу слушает (повторный тап
        // возвращает в ожидание). Выключить можно из уведомления и настроек.
        if (orchestrator.serviceActive.value) {
            orchestrator.toggleListeningFromUi()
        } else {
            startAssistant(listenAfterStart = true)
        }
    }

    /**
     * @param listenAfterStart true — запуск по нажатию: сразу начать слушать
     *   команду; false — фоновый перезапуск: только ожидание «Омни».
     */
    private fun startAssistant(listenAfterStart: Boolean) {
        powerError.value = null
        refreshPermissions()
        if (!hasMicrophonePermission()) {
            powerError.value = AssistantPowerError.MICROPHONE_PERMISSION
            return
        }
        powerTransition.value = AssistantPower.STARTING
        if (!OmnixVoiceService.start(context)) {
            powerTransition.value = null
            powerError.value = AssistantPowerError.START_REJECTED
            return
        }
        powerJob?.cancel()
        powerJob = viewModelScope.launch {
            val started = withTimeoutOrNull(POWER_CONFIRM_TIMEOUT_MS) {
                orchestrator.serviceActive.first { it }
            } != null
            if (!started) powerError.value = AssistantPowerError.START_TIMEOUT
            powerTransition.value = null
            // Нажатие на логотип сразу начинает слушать: ждём, пока
            // ассистент встанет в ожидание, и включаем запись без второго тапа.
            // Фоновый перезапуск при открытии приложения сюда не попадает.
            if (started && listenAfterStart) {
                withTimeoutOrNull(LISTEN_AFTER_START_TIMEOUT_MS) {
                    orchestrator.currentMode.first { it == OrchestratorMode.STANDBY_WAKE_WORD }
                }?.let { orchestrator.toggleListeningFromUi() }
            }
            // Один раз при первом включении: без исключения из оптимизации
            // батареи One UI усыпляет OMNIX в фоне, и «Омни» перестаёт работать.
            if (started && AssistantAutoStart.shouldAskBatteryExemption(context)) {
                AssistantAutoStart.markBatteryExemptionAsked(context)
                BatteryOptimizationHelper.requestIgnoreBatteryOptimizations(context)
            }
        }
    }

    /** Выключить ассистента (логотип теперь только слушает; выключение из уведомления и настроек). */
    fun stopAssistant() {
        powerError.value = null
        powerTransition.value = AssistantPower.STOPPING
        OmnixVoiceService.stop(context)
        powerJob?.cancel()
        powerJob = viewModelScope.launch {
            withTimeoutOrNull(POWER_CONFIRM_TIMEOUT_MS) {
                orchestrator.serviceActive.first { !it }
            }
            powerTransition.value = null
        }
    }

    /**
     * Выключатель «Прослушивание» на странице «Голос». Включение — тихое
     * (только ожидание «Омни», без записи команды); выключение — как из
     * уведомления, ассистент не поднимется сам при следующем открытии.
     */
    fun setAssistantEnabled(enabled: Boolean) {
        if (powerTransition.value != null) return
        val active = orchestrator.serviceActive.value
        if (enabled && !active) {
            startAssistant(listenAfterStart = false)
        } else if (!enabled && active) {
            stopAssistant()
        }
    }

    /** Пользователь закрыл сообщение об ошибке включения. */
    fun dismissPowerError() {
        powerError.value = null
    }

    /** Кнопка «Говорить» при включённом ассистенте: начать или прервать запрос без слова «Omni». */
    fun onTalkTap() {
        orchestrator.toggleListeningFromUi()
    }

    fun confirmPendingAction() {
        viewModelScope.launch { orchestrator.confirmPendingToolCallFromUi() }
    }

    fun cancelPendingAction() {
        viewModelScope.launch { orchestrator.cancelPendingToolCallFromUi() }
    }
}
