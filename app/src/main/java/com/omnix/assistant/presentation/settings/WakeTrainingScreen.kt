package com.omnix.assistant.presentation.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixTextButton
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
    val spacing = OmnixTheme.spacing

    SectionScaffold(stringResource(R.string.omnix_wake_training_title), modifier, onBack) {
        Text(
            text = stringResource(R.string.omnix_wake_training_hint),
            style = OmnixTheme.typography.caption,
            color = OmnixTheme.colors.textSecondary
        )
        Spacer(Modifier.height(spacing.sm))
        Text(
            text = when {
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
            style = OmnixTheme.typography.body,
            color = OmnixTheme.colors.textPrimary
        )

        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_wake_training_record_header))
        OmnixPrimaryButton(
            text = stringResource(
                if (state.recording) R.string.omnix_wake_training_recording else R.string.omnix_wake_training_record,
                state.positives,
                WakeTrainingViewModel.TARGET_ATTEMPTS
            ),
            onClick = viewModel::recordAttempt,
            enabled = !state.recording && !state.backgroundRunning,
            modifier = Modifier.fillMaxWidth()
        )
        state.lastAccepted?.let { ok ->
            Spacer(Modifier.height(spacing.xs))
            Text(
                text = stringResource(if (ok) R.string.omnix_wake_training_accepted else R.string.omnix_wake_training_rejected),
                style = OmnixTheme.typography.caption,
                color = OmnixTheme.colors.textSecondary
            )
        }

        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_wake_training_background_header))
        Text(
            text = stringResource(R.string.omnix_wake_training_background_hint),
            style = OmnixTheme.typography.caption,
            color = OmnixTheme.colors.textSecondary
        )
        Spacer(Modifier.height(spacing.xs))
        OmnixPrimaryButton(
            text = if (state.backgroundRunning) {
                stringResource(
                    R.string.omnix_wake_training_background_stop,
                    (state.backgroundElapsedMs / 60_000).toInt(),
                    state.backgroundHits
                )
            } else {
                stringResource(R.string.omnix_wake_training_background_start)
            },
            onClick = viewModel::toggleBackgroundTest,
            enabled = !state.recording,
            modifier = Modifier.fillMaxWidth()
        )

        if (state.error) {
            Spacer(Modifier.height(spacing.xs))
            Text(
                text = stringResource(R.string.omnix_wake_training_error),
                style = OmnixTheme.typography.caption,
                color = OmnixTheme.colors.textSecondary
            )
        }

        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_wake_training_data_header))
        OmnixTextButton(
            text = stringResource(R.string.omnix_wake_training_share),
            onClick = { viewModel.share(context) }
        )
        OmnixTextButton(
            text = stringResource(R.string.omnix_wake_training_reset),
            onClick = { confirmReset = true }
        )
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
