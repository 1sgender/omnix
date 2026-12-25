package com.omnix.assistant.presentation.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.R
import com.omnix.assistant.data.preferences.SettingsDataStore
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixClockLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixShareLineIcon
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.OmnixTrashLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.state.ConfirmationRequest
import com.omnix.assistant.voice.wakeword.WakeWordEngine
import com.omnix.assistant.voice.wakeword.personal.PersonalWakeStore
import com.omnix.assistant.voice.wakeword.personal.WakeTrainer
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val SECTION_WAKE_TRAINING = "wake_training"

/** Что сейчас показывает экран тренировки. */
data class WakeTrainingState(
    val positives: Int = 0,
    val negatives: Int = 0,
    val filterReady: Boolean = false,
    /** Личный фильтр участвует в распознавании (только прежняя модель «Омни»). */
    val filterActive: Boolean = false,
    val recording: Boolean = false,
    /** null — попыток ещё не было; true/false — последняя засчитана или нет. */
    val lastAccepted: Boolean? = null,
    val backgroundRunning: Boolean = false,
    val backgroundElapsedMs: Long = 0,
    val backgroundHits: Int = 0,
    val error: Boolean = false
)

@HiltViewModel
class WakeTrainingViewModel @Inject constructor(
    private val trainer: WakeTrainer,
    private val store: PersonalWakeStore,
    private val wakeWordEngine: WakeWordEngine,
    settings: SettingsDataStore
) : ViewModel() {

    private val _state = MutableStateFlow(WakeTrainingState())
    val state: StateFlow<WakeTrainingState> = _state.asStateFlow()

    private var job: Job? = null
    private var engineWasRunning = false

    /** Микрофон забран у фонового «Омни» (повторные вызовы ничего не ломают). */
    private var holdingMic = false

    /** Экран на виду (между ON_START и ON_STOP). */
    private var visible = false

    init {
        refreshCounts()
        viewModelScope.launch {
            settings.wakeWordConfig
                .map { it.engine.usesPersonalFilter }
                .distinctUntilChanged()
                .collect { active -> _state.update { it.copy(filterActive = active) } }
        }
    }

    /** Экран на виду: фоновый «Омни» уступает микрофон тренировке. */
    fun onShown() {
        visible = true
        if (holdingMic) return
        holdingMic = true
        engineWasRunning = wakeWordEngine.isRunning()
        wakeWordEngine.stop()
    }

    /**
     * Свернули приложение или погас экран: вернуть фоновый «Омни». Только получасовая
     * фоновая проверка слушает дальше — она и рассчитана на обычную жизнь с погасшим экраном;
     * «Омни» вернётся, когда она закончится.
     */
    fun onHidden() {
        visible = false
        if (_state.value.backgroundRunning) return
        job?.cancel()
        releaseMic()
    }

    /** Экран закрыт: остановить всё и вернуть фоновый «Омни», если он работал. */
    fun onClosed() {
        visible = false
        job?.cancel()
        releaseMic()
    }

    private fun releaseMic() {
        if (!holdingMic) return
        holdingMic = false
        if (engineWasRunning) wakeWordEngine.start()
    }

    fun recordAttempt() {
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            _state.update { it.copy(recording = true, error = false) }
            try {
                val attempt = trainer.recordAttempt()
                _state.update { it.copy(recording = false, lastAccepted = attempt.accepted) }
            } catch (e: CancellationException) {
                _state.update { it.copy(recording = false) }
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(recording = false, error = true) }
            }
            refreshCounts()
        }
    }

    fun toggleBackgroundTest() {
        if (_state.value.backgroundRunning) {
            job?.cancel()
            _state.update { it.copy(backgroundRunning = false) }
            refreshCounts()
            return
        }
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            _state.update { it.copy(backgroundRunning = true, backgroundElapsedMs = 0, backgroundHits = 0, error = false) }
            try {
                trainer.backgroundTest(BACKGROUND_TEST_MS) { elapsed, hits ->
                    _state.update { it.copy(backgroundElapsedMs = elapsed, backgroundHits = hits) }
                }
                _state.update { it.copy(backgroundRunning = false) }
            } catch (e: CancellationException) {
                _state.update { it.copy(backgroundRunning = false) }
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(backgroundRunning = false, error = true) }
            }
            refreshCounts()
            // Проверка закончилась, пока экран свёрнут: микрофон снова фоновому «Омни».
            if (!visible) releaseMic()
        }
    }

    fun reset() {
        job?.cancel()
        viewModelScope.launch {
            // До 300 записей на диске: стирать не на главном потоке.
            withContext(Dispatchers.IO) { store.clear() }
            _state.update { WakeTrainingState(filterActive = it.filterActive) }
            refreshCounts()
        }
    }

    fun share(context: Context) {
        val zip = trainer.exportZip() ?: return
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files-provider", zip)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun refreshCounts() {
        _state.update {
            it.copy(
                positives = store.positiveCount(),
                negatives = store.negativeCount(),
                filterReady = store.verifier() != null
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        job?.cancel()
    }

    companion object {
        /** Фоновая проверка — полчаса обычной жизни. */
        const val BACKGROUND_TEST_MS = 30 * 60 * 1000L

        /** Сколько попыток тренировки советуем. */
        const val TARGET_ATTEMPTS = 15
    }
}

@Composable
internal fun WakeTrainingScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    viewModel: WakeTrainingViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Микрофон — по жизненному циклу, а не по составу экрана: свёрнутое приложение экран
    // не закрывает, и раньше фоновый «Омни» оставался выключенным.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.onShown()
                Lifecycle.Event.ON_STOP -> viewModel.onHidden()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onClosed()
        }
    }
    var confirmReset by remember { mutableStateOf(false) }

    SectionScaffold(
        stringResource(R.string.omnix_wake_training_title),
        modifier,
        onBack,
        intro = stringResource(R.string.omnix_wake_training_hint)
    ) {
        RecordCard(state, onRecord = viewModel::recordAttempt)
        Spacer(Modifier.height(OmnixTheme.spacing.md))
        BackgroundCard(state, onToggle = viewModel::toggleBackgroundTest)
        if (state.error) {
            OmnixHint(stringResource(R.string.omnix_wake_training_error), color = OmnixTheme.colors.stateError)
        }

        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_wake_training_data_header))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_wake_training_share),
                icon = OmnixShareLineIcon,
                onClick = { viewModel.share(context) }
            )
            OmnixGroupDivider(afterIcon = true)
            OmnixSettingRow(
                title = stringResource(R.string.omnix_wake_training_reset),
                icon = OmnixTrashLineIcon,
                titleColor = OmnixTheme.colors.stateError,
                onClick = { confirmReset = true }
            )
        }
    }

    if (confirmReset) {
        ConfirmationSheet(
            request = ConfirmationRequest(
                title = stringResource(R.string.omnix_wake_training_reset_confirm),
                confirmLabel = stringResource(R.string.omnix_wake_training_reset),
                cancelLabel = stringResource(R.string.omnix_cancel),
                voiceEnabled = false
            ),
            onConfirm = {
                confirmReset = false
                viewModel.reset()
            },
            onCancel = { confirmReset = false }
        )
    }
}

/** Главное действие экрана: сколько раз «Омни» уже записано и кнопка записать ещё. */
@Composable
private fun RecordCard(state: WakeTrainingState, onRecord: () -> Unit) {
    val target = WakeTrainingViewModel.TARGET_ATTEMPTS
    OmnixStatusCard(
        icon = OmnixMicLineIcon,
        title = stringResource(R.string.omnix_wake_training_progress, state.positives, target),
        body = when {
            // Личная модель фильтр не использует: не обещать «фильтр включён».
            !state.filterActive ->
                stringResource(R.string.omnix_wake_training_saved_for_retrain, state.positives, state.negatives)
            state.filterReady ->
                stringResource(R.string.omnix_wake_training_filter_on, state.positives, state.negatives)
            else -> stringResource(
                R.string.omnix_wake_training_filter_off,
                state.positives,
                (PersonalWakeStore.MIN_POSITIVES - state.positives).coerceAtLeast(0)
            )
        },
        tone = if (state.positives >= target) OmnixTone.READY else OmnixTone.WAITING,
        progress = state.positives.toFloat() / target
    ) {
        OmnixPrimaryButton(
            text = stringResource(
                if (state.recording) R.string.omnix_wake_training_recording else R.string.omnix_wake_training_record
            ),
            onClick = onRecord,
            enabled = !state.recording && !state.backgroundRunning,
            modifier = Modifier.fillMaxWidth()
        )
        OmnixPresence(state.lastAccepted) { ok ->
            OmnixHint(
                text = stringResource(if (ok) R.string.omnix_wake_training_accepted else R.string.omnix_wake_training_rejected),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

/** Полчаса обычной жизни рядом с телефоном: ложные срабатывания становятся примерами «не я». */
@Composable
private fun BackgroundCard(state: WakeTrainingState, onToggle: () -> Unit) {
    OmnixStatusCard(
        icon = OmnixClockLineIcon,
        title = stringResource(R.string.omnix_wake_training_background_header),
        body = stringResource(R.string.omnix_wake_training_background_hint),
        progress = if (state.backgroundRunning) {
            state.backgroundElapsedMs.toFloat() / WakeTrainingViewModel.BACKGROUND_TEST_MS
        } else {
            null
        }
    ) {
        OmnixSecondaryButton(
            text = if (state.backgroundRunning) {
                stringResource(
                    R.string.omnix_wake_training_background_stop,
                    (state.backgroundElapsedMs / MS_PER_MINUTE).toInt(),
                    state.backgroundHits
                )
            } else {
                stringResource(R.string.omnix_wake_training_background_start)
            },
            onClick = onToggle,
            enabled = !state.recording,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private const val MS_PER_MINUTE = 60_000
