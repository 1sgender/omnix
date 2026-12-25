package com.omnix.assistant.presentation.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.omnix.assistant.R
import com.omnix.assistant.agent.decision.AiModelActivation
import com.omnix.assistant.agent.decision.AiModelActivationError
import com.omnix.assistant.agent.localai.LocalModelState

/** Состояние модели на телефоне одной строкой (лист выбора модели в чате). */
@Composable
internal fun localStatus(state: LocalModelState): String = when (state) {
    is LocalModelState.Ready -> stringResource(R.string.omnix_me_model_ready)
    is LocalModelState.Downloading -> stringResource(R.string.omnix_ai_model_downloading, state.progressPercent)
    is LocalModelState.NotInstalled, is LocalModelState.DownloadFailed -> stringResource(R.string.omnix_ai_model_not_downloaded)
    is LocalModelState.InsufficientMemory -> stringResource(R.string.omnix_ai_model_low_memory)
    is LocalModelState.Failed -> stringResource(R.string.omnix_ai_model_broken)
    LocalModelState.Loading -> stringResource(R.string.omnix_ai_model_checking)
    LocalModelState.NotInitialized -> ""
}

/** Почему выбранная модель не включилась. */
@Composable
internal fun failureText(failure: AiModelActivation.Failed): String = when (failure.error) {
    AiModelActivationError.LOCAL_NOT_INSTALLED -> stringResource(R.string.omnix_ai_model_error_not_installed)
    AiModelActivationError.LOCAL_DOWNLOADING -> stringResource(R.string.omnix_ai_model_error_downloading)
    AiModelActivationError.LOCAL_NOT_ENOUGH_MEMORY -> stringResource(R.string.omnix_ai_model_error_memory)
    AiModelActivationError.LOCAL_LOAD_FAILED -> stringResource(
        R.string.omnix_ai_model_error_load,
        failure.detail.orEmpty().ifEmpty { "—" }
    )
    AiModelActivationError.SERVER_UNREACHABLE -> stringResource(R.string.omnix_ai_model_error_server)
    AiModelActivationError.PRO_NOT_IN_PLAN -> stringResource(R.string.omnix_tier_pro_locked)
}
