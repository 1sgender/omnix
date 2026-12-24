package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.omnix.assistant.R
import com.omnix.assistant.agent.localai.LocalModelState
import com.omnix.assistant.presentation.components.OmnixDownloadLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.localmodel.localModelSizeLabel
import com.omnix.assistant.presentation.localmodel.rememberLocalModelSpec

/**
 * Модель на телефоне одной карточкой состояния. Состояния честно различаются: «не
 * скачана» (две явные кнопки — сейчас или по Wi-Fi), «качается» (полоса и отмена),
 * «скачана» (включится сама при первом вопросе), «готова». Каждая кнопка делает
 * ровно то, что на ней написано.
 */
@Composable
fun LocalModelSettingsBlock(
    state: LocalModelState,
    onDownloadAny: () -> Unit,
    onDownloadWifi: () -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteAndRedownload: () -> Unit
) {
    val download: @Composable ColumnScope.() -> Unit = {
        OmnixPrimaryButton(stringResource(R.string.omnix_local_model_download_now), onDownloadAny, Modifier.fillMaxWidth())
        OmnixSecondaryButton(stringResource(R.string.omnix_local_model_download_wifi), onDownloadWifi, Modifier.fillMaxWidth())
    }
    when (state) {
        is LocalModelState.NotInstalled -> OmnixStatusCard(
            icon = OmnixDownloadLineIcon,
            title = stringResource(R.string.omnix_local_model_not_installed, localModelSizeLabel(rememberLocalModelSpec())),
            body = stringResource(R.string.omnix_local_model_not_installed_body),
            actions = download
        )

        is LocalModelState.Downloading -> OmnixStatusCard(
            icon = OmnixDownloadLineIcon,
            title = stringResource(R.string.omnix_local_model_downloading, state.progressPercent),
            progress = state.progressPercent / PERCENT,
            actions = { OmnixSecondaryButton(stringResource(R.string.omnix_local_model_cancel), onCancelDownload, Modifier.fillMaxWidth()) }
        )

        is LocalModelState.DownloadFailed -> OmnixStatusCard(
            icon = OmnixDownloadLineIcon,
            title = stringResource(R.string.omnix_local_model_download_failed, state.reason),
            tone = OmnixTone.PROBLEM,
            actions = download
        )

        is LocalModelState.NotInitialized -> OmnixStatusCard(
            icon = OmnixOnDeviceLineIcon,
            title = stringResource(R.string.omnix_local_model_downloaded)
        )

        is LocalModelState.Loading -> OmnixStatusCard(
            icon = OmnixOnDeviceLineIcon,
            title = stringResource(R.string.omnix_local_model_loading)
        )

        is LocalModelState.Ready -> OmnixStatusCard(
            icon = OmnixOnDeviceLineIcon,
            title = stringResource(R.string.omnix_local_model_ready),
            tone = OmnixTone.READY
        )

        is LocalModelState.Failed -> OmnixStatusCard(
            icon = OmnixOnDeviceLineIcon,
            title = stringResource(R.string.omnix_local_model_failed, state.reason),
            tone = OmnixTone.PROBLEM,
            actions = {
                OmnixSecondaryButton(
                    stringResource(R.string.omnix_local_model_delete_redownload),
                    onDeleteAndRedownload,
                    Modifier.fillMaxWidth()
                )
            }
        )

        is LocalModelState.InsufficientMemory -> OmnixStatusCard(
            icon = OmnixOnDeviceLineIcon,
            title = stringResource(R.string.omnix_local_model_low_memory, state.requiredMb),
            tone = OmnixTone.PROBLEM
        )
    }
}

private const val PERCENT = 100f
