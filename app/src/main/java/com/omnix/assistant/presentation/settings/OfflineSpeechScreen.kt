package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.R
import com.omnix.assistant.agent.localai.LocalModelManager
import com.omnix.assistant.agent.localai.LocalModelState
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixTextButton
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.state.ConfirmationRequest
import com.omnix.assistant.voice.offline.OfflineModelState
import com.omnix.assistant.voice.offline.OfflinePack
import com.omnix.assistant.voice.offline.OfflineSpeechModel
import com.omnix.assistant.voice.offline.OfflineSpeechModelStore
import com.omnix.assistant.voice.offline.OfflineSpeechModels
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Раздел «Я → Офлайн-режим»: локальный ИИ, голос и распознавание одним пакетом. */
const val SECTION_OFFLINE_SPEECH = "offline_speech"

@HiltViewModel
class OfflineSpeechViewModel @Inject constructor(
    private val store: OfflineSpeechModelStore,
    private val pack: OfflinePack,
    private val localModel: LocalModelManager
) : ViewModel() {

    val states: StateFlow<Map<String, OfflineModelState>> = store.states
    val localState: StateFlow<LocalModelState> = localModel.stateFlow

    private val _localInstalled = MutableStateFlow(false)

    /** Файл локального ИИ на телефоне (состояние NotInitialized этого не говорит). */
    val localInstalled: StateFlow<Boolean> = _localInstalled.asStateFlow()

    val totalSizeMb: Int get() = pack.totalSizeMb

    fun refresh() {
        store.refresh()
        viewModelScope.launch { _localInstalled.value = localModel.isModelInstalled() }
    }

    fun downloadAll(overMetered: Boolean) {
        viewModelScope.launch { pack.downloadAll(overMetered) }
    }

    /** [overMetered] = false — только по Wi-Fi, как у кнопки «Скачать всё». */
    fun download(model: OfflineSpeechModel, overMetered: Boolean) = store.download(model, overMetered)

    fun remove(model: OfflineSpeechModel) = store.remove(model)

    fun removeLocal() {
        viewModelScope.launch {
            localModel.deleteModel()
            _localInstalled.value = false
        }
    }
}

@Composable
internal fun OfflineSpeechScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    viewModel: OfflineSpeechViewModel = hiltViewModel()
) {
    val states by viewModel.states.collectAsStateWithLifecycle()
    val localState by viewModel.localState.collectAsStateWithLifecycle()
    val localInstalled by viewModel.localInstalled.collectAsStateWithLifecycle()
    // Пересчитываем при каждой смене состояния локального ИИ: загрузка могла завершиться.
    LaunchedEffect(localState) { viewModel.refresh() }

    var wifiOnly by rememberSaveable { mutableStateOf(true) }

    val speechParts = listOf(OfflineSpeechModels.TK_VOICE, OfflineSpeechModels.RU_VOICE, OfflineSpeechModels.TK_ASR)
    val allInstalled = localInstalled &&
        speechParts.filter { it.isPublished }.all { states[it.id] == OfflineModelState.Installed }
    // На кнопке — сколько осталось скачать, а не размер всего пакета.
    val missingMb = (if (localInstalled) 0 else viewModel.totalSizeMb - speechMb()) +
        speechParts.filter { it.isPublished && states[it.id] != OfflineModelState.Installed }.sumOf { it.approxSizeMb }
    // Загрузка без связи не занята делом: «Скачать» начнёт её сразу или разрешит мобильную сеть.
    val busy = (localState as? LocalModelState.Downloading)?.waiting == false || speechParts.any {
        val modelState = states[it.id]
        modelState == OfflineModelState.Installing || (modelState as? OfflineModelState.Downloading)?.waiting == false
    }

    val showDownloadAll = !allInstalled && !busy
    // «Скачать» в строке слушается того же «Только по Wi-Fi», поэтому выбор
    // виден, пока хоть одну модель можно скачать.
    val rowCanDownload = (speechParts + OfflineSpeechModels.RU_ASR).any {
        val modelState = states[it.id]
        modelState == OfflineModelState.NotInstalled || modelState is OfflineModelState.Failed ||
            (modelState as? OfflineModelState.Downloading)?.waiting == true
    }
    // Удаление стирает сотни мегабайт (локальный ИИ — больше гигабайта): сначала спрашиваем.
    var pendingRemove by remember { mutableStateOf<PendingRemove?>(null) }
    val onRemoveRequest: (PendingRemove) -> Unit = { pendingRemove = it }

    SectionScaffold(stringResource(R.string.omnix_offline_title), modifier, onBack) {
        Text(
            text = stringResource(R.string.omnix_offline_hint),
            style = OmnixTheme.typography.caption,
            color = OmnixTheme.colors.textSecondary
        )
        Spacer(Modifier.height(OmnixTheme.spacing.sm))
        if (showDownloadAll) {
            OmnixPrimaryButton(
                text = stringResource(R.string.omnix_offline_download_all, missingMb),
                onClick = { viewModel.downloadAll(overMetered = !wifiOnly) },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(OmnixTheme.spacing.sm))
        }
        if (showDownloadAll || rowCanDownload) {
            OmnixSettingsGroup {
                OmnixToggleRow(
                    title = stringResource(R.string.omnix_offline_download_wifi),
                    checked = wifiOnly,
                    onCheckedChange = { wifiOnly = it },
                    inset = true
                )
            }
        }
        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_offline_includes))
        OmnixSettingsGroup {
            LocalAiRow(localState, localInstalled, viewModel, onRemoveRequest)
            OmnixGroupDivider()
            ModelRow(
                title = stringResource(R.string.omnix_offline_tk_voice),
                model = OfflineSpeechModels.TK_VOICE,
                state = states[OfflineSpeechModels.TK_VOICE.id],
                viewModel = viewModel,
                overMetered = !wifiOnly,
                onRemoveRequest = onRemoveRequest
            )
            OmnixGroupDivider()
            ModelRow(
                title = stringResource(R.string.omnix_offline_ru_voice),
                model = OfflineSpeechModels.RU_VOICE,
                state = states[OfflineSpeechModels.RU_VOICE.id],
                viewModel = viewModel,
                overMetered = !wifiOnly,
                onRemoveRequest = onRemoveRequest
            )
            OmnixGroupDivider()
            ModelRow(
                title = stringResource(R.string.omnix_offline_tk_asr),
                model = OfflineSpeechModels.TK_ASR,
                state = states[OfflineSpeechModels.TK_ASR.id],
                viewModel = viewModel,
                overMetered = !wifiOnly,
                onRemoveRequest = onRemoveRequest
            )
            OmnixGroupDivider()
            OmnixSettingRow(
                title = stringResource(R.string.omnix_offline_ru_asr),
                subtitle = stringResource(R.string.omnix_offline_state_builtin),
                inset = true
            )
            OmnixGroupDivider()
            ModelRow(
                title = stringResource(R.string.omnix_offline_ru_asr_hq),
                model = OfflineSpeechModels.RU_ASR,
                state = states[OfflineSpeechModels.RU_ASR.id],
                viewModel = viewModel,
                overMetered = !wifiOnly,
                onRemoveRequest = onRemoveRequest
            )
        }
        Spacer(Modifier.height(OmnixTheme.spacing.sm))
        Text(
            text = stringResource(R.string.omnix_offline_ru_voice_credit),
            style = OmnixTheme.typography.caption,
            color = OmnixTheme.colors.textSecondary
        )
        Spacer(Modifier.height(OmnixTheme.spacing.xs))
        Text(
            text = stringResource(R.string.omnix_offline_tk_asr_credit),
            style = OmnixTheme.typography.caption,
            color = OmnixTheme.colors.textSecondary
        )
    }

    pendingRemove?.let { request ->
        ConfirmationSheet(
            request = ConfirmationRequest(
                title = stringResource(R.string.omnix_offline_remove_title, request.title),
                detail = stringResource(R.string.omnix_offline_remove_body),
                confirmLabel = stringResource(R.string.omnix_offline_action_remove),
                cancelLabel = stringResource(R.string.omnix_cancel),
                voiceEnabled = false
            ),
            onConfirm = {
                request.remove()
                pendingRemove = null
            },
            onCancel = { pendingRemove = null }
        )
    }
}

/** Что удалить после подтверждения: название строки и само удаление. */
private class PendingRemove(val title: String, val remove: () -> Unit)

@Composable
private fun LocalAiRow(
    state: LocalModelState,
    installed: Boolean,
    viewModel: OfflineSpeechViewModel,
    onRemoveRequest: (PendingRemove) -> Unit
) {
    val title = stringResource(R.string.omnix_offline_local_ai)
    val subtitle = when {
        state is LocalModelState.Downloading ->
            downloadingText(state.progressPercent, state.waiting)
        state is LocalModelState.InsufficientMemory -> stringResource(R.string.omnix_ai_model_low_memory)
        state is LocalModelState.DownloadFailed -> stringResource(R.string.omnix_offline_state_failed, state.reason)
        installed -> stringResource(R.string.omnix_offline_state_installed)
        else -> stringResource(R.string.omnix_offline_state_not_installed, viewModel.totalSizeMb - speechMb())
    }
    OmnixSettingRow(
        title = title,
        subtitle = subtitle,
        inset = true,
        trailing = {
            if (installed && state !is LocalModelState.Downloading) {
                OmnixTextButton(
                    text = stringResource(R.string.omnix_offline_action_remove),
                    onClick = { onRemoveRequest(PendingRemove(title) { viewModel.removeLocal() }) }
                )
            }
        }
    )
}

@Composable
private fun downloadingText(percent: Int, waiting: Boolean): String = stringResource(
    if (waiting) R.string.omnix_offline_state_waiting else R.string.omnix_offline_state_downloading,
    percent
)

private fun speechMb(): Int =
    listOf(OfflineSpeechModels.TK_VOICE, OfflineSpeechModels.RU_VOICE, OfflineSpeechModels.TK_ASR)
        .filter { it.isPublished }.sumOf { it.approxSizeMb }

@Composable
private fun ModelRow(
    title: String,
    model: OfflineSpeechModel,
    state: OfflineModelState?,
    viewModel: OfflineSpeechViewModel,
    overMetered: Boolean,
    onRemoveRequest: (PendingRemove) -> Unit
) {
    val current = state ?: OfflineModelState.ComingSoon
    val subtitle = when (current) {
        OfflineModelState.ComingSoon -> stringResource(R.string.omnix_offline_state_soon)
        OfflineModelState.NotInstalled -> stringResource(R.string.omnix_offline_state_not_installed, model.approxSizeMb)
        is OfflineModelState.Downloading -> downloadingText(current.progressPercent, current.waiting)
        OfflineModelState.Installing -> stringResource(R.string.omnix_offline_state_installing)
        OfflineModelState.Installed -> stringResource(R.string.omnix_offline_state_installed)
        is OfflineModelState.Failed -> stringResource(R.string.omnix_offline_state_failed, current.reason)
    }
    OmnixSettingRow(
        title = title,
        subtitle = subtitle,
        inset = true,
        trailing = {
            when {
                current == OfflineModelState.NotInstalled || current is OfflineModelState.Failed ||
                    (current is OfflineModelState.Downloading && current.waiting) ->
                    OmnixTextButton(
                        text = stringResource(R.string.omnix_offline_action_download),
                        onClick = { viewModel.download(model, overMetered) }
                    )
                current == OfflineModelState.Installed ->
                    OmnixTextButton(
                        text = stringResource(R.string.omnix_offline_action_remove),
                        onClick = { onRemoveRequest(PendingRemove(title) { viewModel.remove(model) }) }
                    )
            }
        }
    )
}
