package com.omnix.assistant.presentation.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.agent.station.ConnectedStation
import com.omnix.assistant.agent.station.FoundStation
import com.omnix.assistant.agent.station.StationStep
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixPlusLineIcon
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixSheetAction
import com.omnix.assistant.presentation.components.OmnixSpeakerLineIcon
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixStep
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme

/** Раздел «Я → Колонка». */
const val SECTION_STATION = "station"

/** Шаги на компьютере: модели, ссылки и предупреждения. */
private const val GUIDE_URL = "https://github.com/1sgender/omnix/blob/integration/next/tools/station/README.md"

@Composable
internal fun StationScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    viewModel: StationViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    SectionScaffold(stringResource(R.string.omnix_station_title), modifier, onBack) {
        val step = state.step
        when {
            state.loading -> Unit
            step != null -> SettingUp(step)
            state.stations.isEmpty() || state.adding -> ConnectStation(state, viewModel)
            else -> ConnectedStations(state, viewModel)
        }
    }
    state.question?.let { question -> QuestionSheet(question, viewModel) }
}

/** Настройка идёт сама: человеку остаётся подождать. */
@Composable
private fun SettingUp(step: StationStep) {
    // Экран погас — Wi-Fi засыпает, и настройка обрывается на середине.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    OmnixStatusCard(
        icon = OmnixSpeakerLineIcon,
        title = stringResource(R.string.omnix_station_setting_up),
        body = stringResource(
            when (step) {
                StationStep.SIGN_IN -> R.string.omnix_station_step_sign_in
                StationStep.CONNECT -> R.string.omnix_station_step_connect
                StationStep.WAKE_WORD -> R.string.omnix_station_step_word
                StationStep.ASSISTANT -> R.string.omnix_station_step_assistant
                StationStep.VOICE -> R.string.omnix_station_step_voice
            }
        ),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        progress = (step.ordinal + 1f) / (StationStep.entries.size + 1)
    )
    OmnixHint(stringResource(R.string.omnix_station_wait))
}

@Composable
private fun ConnectStation(state: StationUiState, viewModel: StationViewModel) {
    val context = LocalContext.current
    var models by rememberSaveable { mutableStateOf(false) }
    val message = state.message
    if (state.failed) {
        OmnixStatusCard(
            icon = OmnixSpeakerLineIcon,
            title = stringResource(R.string.omnix_station_not_done),
            body = message?.let { messageText(it) },
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            tone = OmnixTone.PROBLEM,
            actions = { OmnixPrimaryButton(stringResource(R.string.omnix_station_retry), viewModel::retry, Modifier.fillMaxWidth()) }
        )
    } else {
        OmnixStatusCard(
            icon = OmnixSpeakerLineIcon,
            title = stringResource(if (state.unknown) R.string.omnix_station_title else R.string.omnix_station_not_connected),
            body = stringResource(R.string.omnix_station_intro)
        )
    }
    Spacer(Modifier.height(OmnixTheme.spacing.md))
    OmnixSettingsGroup {
        OmnixStep(number = 1, title = stringResource(R.string.omnix_station_check), body = stringResource(R.string.omnix_station_check_body)) {
            StepButton(stringResource(R.string.omnix_station_models)) { models = true }
        }
        OmnixStep(number = 2, title = stringResource(R.string.omnix_station_prepare), body = stringResource(R.string.omnix_station_prepare_body)) {
            StepButton(stringResource(R.string.omnix_station_send_link)) { shareGuide(context) }
        }
        OmnixStep(number = 3, title = stringResource(R.string.omnix_station_wifi))
        OmnixStep(number = 4, title = stringResource(R.string.omnix_station_find)) {
            OmnixPrimaryButton(
                text = stringResource(if (state.searching) R.string.omnix_pc_searching else R.string.omnix_station_search),
                onClick = viewModel::search,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = OmnixTheme.spacing.xs),
                enabled = !state.searching
            )
        }
    }
    if (!state.failed) Message(message)
    FoundStations(state.found, viewModel::connect)
    if (state.askAddress) AddressField(state, viewModel)

    if (models) {
        OmnixSheet(
            onDismiss = { models = false },
            title = stringResource(R.string.omnix_station_models),
            message = stringResource(R.string.omnix_station_models_body)
        ) {
            OmnixPrimaryButton(stringResource(R.string.omnix_station_understood), { models = false }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun StepButton(text: String, onClick: () -> Unit) {
    OmnixSecondaryButton(
        text = text,
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = OmnixTheme.spacing.xs)
    )
}

@Composable
private fun FoundStations(found: List<FoundStation>, onConnect: (FoundStation) -> Unit) {
    if (found.isEmpty()) return
    OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_pc_found))
    OmnixSettingsGroup {
        found.forEachIndexed { index, station ->
            if (index > 0) OmnixGroupDivider(afterIcon = true)
            OmnixSettingRow(
                title = stringResource(R.string.omnix_station_title),
                subtitle = station.host,
                icon = OmnixSpeakerLineIcon,
                action = stringResource(R.string.omnix_pc_connect),
                onClick = { onConnect(station) }
            )
        }
    }
}

@Composable
private fun AddressField(state: StationUiState, viewModel: StationViewModel) {
    Spacer(Modifier.height(OmnixTheme.spacing.md))
    OmnixSettingsGroup {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
            OmnixTextFieldRow(
                title = stringResource(R.string.omnix_station_address),
                subtitle = stringResource(R.string.omnix_station_address_body),
                value = state.address,
                onValueChange = viewModel::setAddress,
                placeholder = "192.168.1.5"
            )
            OmnixSecondaryButton(
                text = stringResource(R.string.omnix_pc_connect),
                onClick = viewModel::connectAddress,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = OmnixTheme.spacing.sm),
                enabled = state.address.isNotEmpty() && !state.searching
            )
        }
    }
}

@Composable
private fun ConnectedStations(state: StationUiState, viewModel: StationViewModel) {
    var chosen by remember { mutableStateOf<ConnectedStation?>(null) }
    OmnixStatusCard(
        icon = OmnixSpeakerLineIcon,
        title = stringResource(R.string.omnix_station_ready),
        body = stringResource(R.string.omnix_station_ready_body),
        tone = OmnixTone.READY
    )
    Message(state.message)

    OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_station_yours))
    OmnixSettingsGroup {
        state.stations.forEach { station ->
            OmnixSettingRow(title = station.name, icon = OmnixSpeakerLineIcon, chevron = true, onClick = { chosen = station })
            OmnixGroupDivider(afterIcon = true)
        }
        OmnixSettingRow(title = stringResource(R.string.omnix_station_add), icon = OmnixPlusLineIcon, onClick = viewModel::add)
    }

    OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_pc_examples_title))
    OmnixSettingsGroup {
        stringResource(R.string.omnix_station_examples).lines().forEachIndexed { index, phrase ->
            if (index > 0) OmnixGroupDivider(afterIcon = true)
            OmnixSettingRow(title = phrase, icon = OmnixVoiceLineIcon)
        }
    }

    chosen?.let { station ->
        OmnixSheet(
            onDismiss = { chosen = null },
            title = station.name,
            message = listOfNotNull(
                state.passwords[station.id]?.let { stringResource(R.string.omnix_station_password_is, it) },
                stringResource(R.string.omnix_station_disconnect_body)
            ).joinToString("\n\n")
        ) {
            OmnixSheetAction(
                text = stringResource(R.string.omnix_pc_disconnect),
                icon = OmnixCloseLineIcon,
                danger = true,
                onClick = {
                    chosen = null
                    viewModel.remove(station)
                }
            )
        }
    }
}

/** Пароль колонки или ссылка VPN: без них настройка не идёт дальше. */
@Composable
private fun QuestionSheet(question: StationQuestion, viewModel: StationViewModel) {
    var text by remember(question) { mutableStateOf("") }
    val password = question == StationQuestion.PASSWORD || question == StationQuestion.WRONG_PASSWORD
    val again = question == StationQuestion.WRONG_PASSWORD || question == StationQuestion.OTHER_VPN
    OmnixSheet(
        onDismiss = viewModel::dismissQuestion,
        title = stringResource(if (password) R.string.omnix_station_password else R.string.omnix_station_vpn),
        message = stringResource(if (password) R.string.omnix_station_password_body else R.string.omnix_station_vpn_body)
    ) {
        OmnixTextFieldRow(
            title = stringResource(if (password) R.string.omnix_station_password else R.string.omnix_station_vpn_link),
            value = text,
            onValueChange = { text = it },
            placeholder = if (password) null else "vless://",
            isError = again && text.isEmpty(),
            errorText = stringResource(if (password) R.string.omnix_station_password_wrong else R.string.omnix_station_vpn_wrong)
        )
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_station_next),
            onClick = { viewModel.answer(text.trim()) },
            modifier = Modifier.fillMaxWidth(),
            enabled = text.isNotBlank()
        )
    }
}

@Composable
private fun messageText(message: StationMessage): String =
    if (message.detail.isEmpty()) stringResource(message.text) else stringResource(message.text, message.detail)

@Composable
private fun Message(message: StationMessage?) {
    if (message == null) return
    OmnixHint(
        text = messageText(message),
        color = OmnixTheme.colors.textPrimary,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    )
}

private fun shareGuide(context: Context) {
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, GUIDE_URL)
    runCatching { context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
