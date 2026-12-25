package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.R
import com.omnix.assistant.agent.localai.LocalModelManager
import com.omnix.assistant.agent.localai.LocalModelState
import com.omnix.assistant.core.admin.AdminModelState
import com.omnix.assistant.core.admin.AdminModelStore
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixCheckLineIcon
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixDownloadLineIcon
import com.omnix.assistant.presentation.components.OmnixIconButton
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixPill
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixProgressBar
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.OmnixTrashLineIcon
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
import com.omnix.assistant.presentation.components.OmnixWifiLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.state.ConfirmationRequest
import com.omnix.assistant.voice.offline.OfflineModelState
import com.omnix.assistant.voice.offline.OfflinePack
import com.omnix.assistant.voice.offline.OfflineSpeechModel
import com.omnix.assistant.voice.offline.OfflineSpeechModelStore
import com.omnix.assistant.voice.offline.OfflineSpeechModels
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Раздел «Я → Офлайн-режим»: локальный ИИ, голос и распознавание одним пакетом. Всё скачано — строки в «Я» нет. */
const val SECTION_OFFLINE_SPEECH = "offline_speech"

@HiltViewModel
class OfflineSpeechViewModel @Inject constructor(
    private val store: OfflineSpeechModelStore,
    private val pack: OfflinePack,
    private val localModel: LocalModelManager,
    adminModels: AdminModelStore
) : ViewModel() {

    val states: StateFlow<Map<String, OfflineModelState>> = store.states
    val localState: StateFlow<LocalModelState> = localModel.stateFlow

    private val _localInstalled = MutableStateFlow(false)

    /** Файл локального ИИ на телефоне (состояние NotInitialized этого не говорит). */
    val localInstalled: StateFlow<Boolean> = _localInstalled.asStateFlow()

    /** Список частей с удалением нужен только тому, кто их проверяет. */
    val admin: StateFlow<AdminModelState> = adminModels.state

    /** Весь пакет на телефоне и цел; null — ещё не проверили. */
    val ready: StateFlow<Boolean?> = combine(store.states, localModel.stateFlow) { _, local ->
        local !is LocalModelState.Failed && pack.isInstalled()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    val totalSizeMb: Int get() = pack.totalSizeMb

    fun refresh() {
        store.refresh()
        viewModelScope.launch { _localInstalled.value = localModel.isModelInstalled() }
    }

    fun downloadAll(overMetered: Boolean) {
        viewModelScope.launch {
            // Битый файл лечится только удалением: повторная загрузка упёрлась бы в него же.
            if (localModel.stateFlow.value is LocalModelState.Failed) localModel.deleteModel()
            pack.downloadAll(overMetered)
        }
    }

    fun downloadLocal(overMetered: Boolean) {
        viewModelScope.launch { pack.downloadLocal(overMetered) }
    }

    /** [overMetered] = false — только по Wi-Fi, как у кнопки «Скачать всё». */
    fun download(model: OfflineSpeechModel, overMetered: Boolean) = store.download(model, overMetered)

    fun remove(model: OfflineSpeechModel) = store.remove(model)

    fun redownloadLocal(overMetered: Boolean) {
        viewModelScope.launch {
            localModel.deleteModel()
            pack.downloadLocal(overMetered)
        }
    }

    fun cancelLocal() = localModel.cancelDownload()

    fun removeLocal() {
        viewModelScope.launch {
            localModel.deleteModel()
            _localInstalled.value = false
        }
    }
}

/** Одна карточка: сколько осталось и одна кнопка. Части пакета по отдельности видит администратор. */
@Composable
internal fun OfflineSpeechScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    viewModel: OfflineSpeechViewModel = hiltViewModel()
) {
    val states by viewModel.states.collectAsStateWithLifecycle()
    val localState by viewModel.localState.collectAsStateWithLifecycle()
    val localInstalled by viewModel.localInstalled.collectAsStateWithLifecycle()
    val admin by viewModel.admin.collectAsStateWithLifecycle()
    // Пересчитываем при каждой смене состояния локального ИИ: загрузка могла завершиться.
    LaunchedEffect(localState) { viewModel.refresh() }
    var wifiOnly by rememberSaveable { mutableStateOf(true) }

    val localReady = localInstalled && localState !is LocalModelState.Failed
    val missing = PACK_SPEECH.filter { it.isPublished && states[it.id] != OfflineModelState.Installed }
    val ready = localReady && missing.isEmpty()
    // На кнопке — сколько осталось скачать, а не размер всего пакета.
    val missingMb = (if (localReady) 0 else viewModel.totalSizeMb - speechMb()) + missing.sumOf { it.approxSizeMb }
    val local = localState as? LocalModelState.Downloading
    val speech = PACK_SPEECH.map { states[it.id] }
    val busy = local?.waiting == false || speech.any { it == OfflineModelState.Installing || (it as? OfflineModelState.Downloading)?.waiting == false }
    // Загрузка стоит в очереди, пока нет Wi-Fi: тогда её можно начать и по мобильной сети.
    val waiting = !busy && (local != null || speech.any { it is OfflineModelState.Downloading })
    val progress = packProgress(viewModel.totalSizeMb, localState, localReady, states)
    val percent = (progress * PERCENT).toInt()

    SectionScaffold(stringResource(R.string.omnix_offline_title), modifier, onBack) {
        OmnixStatusCard(
            icon = if (ready) OmnixCheckLineIcon else OmnixDownloadLineIcon,
            title = when {
                ready -> stringResource(R.string.omnix_offline_ready)
                busy -> stringResource(R.string.omnix_offline_state_downloading, percent)
                waiting -> stringResource(R.string.omnix_offline_wait_wifi)
                else -> stringResource(R.string.omnix_offline_left, missingMb)
            },
            body = if (ready) null else stringResource(R.string.omnix_offline_hint),
            tone = if (ready) OmnixTone.READY else OmnixTone.WAITING,
            progress = progress.takeUnless { ready },
            actions = if (ready || busy) {
                null
            } else {
                {
                    OmnixPrimaryButton(
                        text = stringResource(if (waiting) R.string.omnix_offline_download_any else R.string.omnix_offline_download_all, missingMb),
                        onClick = { viewModel.downloadAll(overMetered = waiting || !wifiOnly) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        )
        if (admin.isAdmin) OfflineParts(states, localState, localInstalled, viewModel, wifiOnly) { wifiOnly = it }
    }
}

/** Части пакета по отдельности: скачать, отменить, удалить. */
@Composable
private fun OfflineParts(
    states: Map<String, OfflineModelState>,
    localState: LocalModelState,
    localInstalled: Boolean,
    viewModel: OfflineSpeechViewModel,
    wifiOnly: Boolean,
    onWifiOnlyChange: (Boolean) -> Unit
) {
    // Удаление стирает сотни мегабайт (локальный ИИ — больше гигабайта): сначала спрашиваем.
    var pendingRemove by remember { mutableStateOf<PendingRemove?>(null) }
    val onRemoveRequest: (PendingRemove) -> Unit = { pendingRemove = it }

    Spacer(Modifier.height(OmnixTheme.spacing.md))
    OmnixSettingsGroup {
        OmnixToggleRow(
            title = stringResource(R.string.omnix_offline_download_wifi),
            icon = OmnixWifiLineIcon,
            checked = wifiOnly,
            onCheckedChange = onWifiOnlyChange
        )
    }
    OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_offline_includes))
    OmnixSettingsGroup {
        LocalAiRow(localState, localInstalled, viewModel, !wifiOnly, onRemoveRequest)
        listOf(
            Triple(R.string.omnix_offline_tk_voice, OfflineSpeechModels.TK_VOICE, OmnixVoiceLineIcon),
            Triple(R.string.omnix_offline_ru_voice, OfflineSpeechModels.RU_VOICE, OmnixVoiceLineIcon),
            Triple(R.string.omnix_offline_tk_asr, OfflineSpeechModels.TK_ASR, OmnixMicLineIcon),
            Triple(R.string.omnix_offline_ru_asr_hq, OfflineSpeechModels.RU_ASR, OmnixMicLineIcon)
        ).forEach { (title, model, icon) ->
            OmnixGroupDivider(afterIcon = true)
            ModelRow(stringResource(title), icon, model, states[model.id], viewModel, !wifiOnly, onRemoveRequest)
        }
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
    overMetered: Boolean,
    onRemoveRequest: (PendingRemove) -> Unit
) {
    val title = stringResource(R.string.omnix_offline_local_ai)
    val broken = state is LocalModelState.Failed
    val subtitle = when {
        state is LocalModelState.Downloading ->
            downloadingText(state.progressPercent, state.waiting)
        state is LocalModelState.InsufficientMemory -> stringResource(R.string.omnix_ai_model_low_memory)
        broken -> stringResource(R.string.omnix_ai_model_broken)
        state is LocalModelState.DownloadFailed -> stringResource(R.string.omnix_offline_state_failed, state.reason)
        installed -> stringResource(R.string.omnix_offline_state_installed)
        else -> stringResource(R.string.omnix_offline_state_not_installed, viewModel.totalSizeMb - speechMb())
    }
    val downloading = state as? LocalModelState.Downloading
    val canDownload = !installed && state !is LocalModelState.InsufficientMemory && downloading?.waiting != false
    PartRow(
        title = title,
        subtitle = subtitle,
        icon = OmnixOnDeviceLineIcon,
        percent = downloading?.progressPercent,
        onDownload = when {
            broken -> {
                { viewModel.redownloadLocal(overMetered) }
            }
            canDownload -> {
                { viewModel.downloadLocal(overMetered) }
            }
            else -> null
        },
        onCancel = viewModel::cancelLocal,
        onRemove = if (installed && downloading == null) {
            { onRemoveRequest(PendingRemove(title) { viewModel.removeLocal() }) }
        } else {
            null
        }
    )
}

/** Часть пакета: что это, в каком состоянии, полоса загрузки и одно действие справа. */
@Composable
private fun PartRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    percent: Int?,
    onCancel: () -> Unit,
    onRemove: (() -> Unit)? = null,
    onDownload: (() -> Unit)? = null
) {
    val removeLabel = stringResource(R.string.omnix_offline_action_remove) + ": " + title
    val cancelLabel = stringResource(R.string.omnix_local_model_cancel) + ": " + title
    OmnixSettingRow(
        title = title,
        subtitle = subtitle,
        icon = icon,
        trailing = {
            if (onDownload != null) {
                OmnixPill(text = stringResource(R.string.omnix_offline_action_download), onClick = onDownload)
            } else if (onRemove != null) {
                OmnixIconButton(onClick = onRemove, contentDescription = removeLabel) {
                    Icon(OmnixTrashLineIcon, contentDescription = null, tint = OmnixTheme.colors.textSecondary, modifier = Modifier.size(20.dp))
                }
            } else if (percent != null) {
                OmnixIconButton(onClick = onCancel, contentDescription = cancelLabel) {
                    Icon(OmnixCloseLineIcon, contentDescription = null, tint = OmnixTheme.colors.textSecondary, modifier = Modifier.size(18.dp))
                }
            }
        }
    )
    OmnixPresence(percent) { OmnixProgressBar(it / PERCENT, Modifier.padding(start = 62.dp, end = 14.dp, bottom = 14.dp)) }
}

private const val PERCENT = 100f

/** Сколько пакета уже на телефоне, с учётом идущих загрузок: доля по мегабайтам. */
private fun packProgress(
    totalMb: Int,
    local: LocalModelState,
    localInstalled: Boolean,
    states: Map<String, OfflineModelState>
): Float {
    val localShare = when {
        localInstalled -> 1f
        local is LocalModelState.Downloading -> local.progressPercent / PERCENT
        else -> 0f
    }
    val speech = PACK_SPEECH.filter { it.isPublished }.sumOf { model ->
        val share = when (val state = states[model.id]) {
            OfflineModelState.Installed, OfflineModelState.Installing -> 1f
            is OfflineModelState.Downloading -> state.progressPercent / PERCENT
            else -> 0f
        }
        (model.approxSizeMb * share).toDouble()
    }
    return if (totalMb <= 0) 0f else ((totalMb - speechMb()) * localShare + speech.toFloat()) / totalMb
}

@Composable
private fun downloadingText(percent: Int, waiting: Boolean): String = stringResource(
    if (waiting) R.string.omnix_offline_state_waiting else R.string.omnix_offline_state_downloading,
    percent
)

/** Голоса и распознавание, которые качаются вместе с локальным ИИ. */
private val PACK_SPEECH = listOf(OfflineSpeechModels.TK_VOICE, OfflineSpeechModels.RU_VOICE, OfflineSpeechModels.TK_ASR)

private fun speechMb(): Int = PACK_SPEECH.filter { it.isPublished }.sumOf { it.approxSizeMb }

@Composable
private fun ModelRow(
    title: String,
    icon: ImageVector,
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
    val downloading = current as? OfflineModelState.Downloading
    val canDownload = current == OfflineModelState.NotInstalled || current is OfflineModelState.Failed || downloading?.waiting == true
    PartRow(
        title = title,
        subtitle = subtitle,
        icon = icon,
        percent = downloading?.progressPercent,
        onCancel = { viewModel.remove(model) },
        onDownload = if (canDownload) {
            { viewModel.download(model, overMetered) }
        } else {
            null
        },
        onRemove = if (current == OfflineModelState.Installed) {
            { onRemoveRequest(PendingRemove(title) { viewModel.remove(model) }) }
        } else {
            null
        }
    )
}
