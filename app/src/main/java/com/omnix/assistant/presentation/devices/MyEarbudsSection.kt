package com.omnix.assistant.presentation.devices

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.core.license.ClipModelInfo
import com.omnix.assistant.core.license.ClipPairInfo
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixEditLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixPill
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTuneLineIcon
import com.omnix.assistant.presentation.components.omnixListSize
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.settings.OmnixGroupDivider
import com.omnix.assistant.presentation.settings.OmnixSettingRow
import com.omnix.assistant.presentation.settings.OmnixSettingsGroup
import com.omnix.assistant.presentation.settings.OmnixSettingsSectionHeader
import com.omnix.assistant.presentation.state.ConfirmationRequest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch

/**
 * «Мои наушники»: пары OMNIX аккаунта (модель и цвет — из серверного
 * каталога, без моделей в коде), предложение добавить новую подключённую
 * пару, отвязка своей пары и режим оператора для аккаунтов-админов.
 */
@Composable
fun MyEarbudsSection(
    modifier: Modifier = Modifier,
    viewModel: ClipPairsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // Системный диалог «OMNIX управляет этими наушниками» (нужен, чтобы назвать их OMNIX).
    val nameLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        viewModel.onNameConfirmShown()
    }
    LaunchedEffect(state.nameConfirm) {
        state.nameConfirm?.let { sender ->
            runCatching { nameLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
                .onFailure { viewModel.onNameConfirmShown() }
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_pair_my_title))
        if (state.pairs.isEmpty()) {
            OmnixHint(stringResource(R.string.omnix_pair_none_bound))
        } else {
            OmnixSettingsGroup(Modifier.omnixListSize()) {
                state.pairs.forEachIndexed { index, pair ->
                    if (index > 0) OmnixGroupDivider(afterIcon = true)
                    PairRow(
                        pair = pair,
                        connected = viewModel.isConnected(pair),
                        enabled = !state.busy,
                        onRelease = { viewModel.askRelease(pair) }
                    )
                }
            }
        }
        state.trialUntil?.let { until ->
            OmnixHint(stringResource(R.string.omnix_pair_trial_until, formatTrialDate(until)), color = OmnixTheme.colors.textPrimary)
        }
        OmnixPresence(state.message) { outcome -> OmnixHint(stringResource(outcome.messageRes)) }

        if (state.nameOffer != null) {
            Spacer(Modifier.height(OmnixTheme.spacing.md))
            OmnixSettingsGroup {
                OmnixSettingRow(
                    title = stringResource(R.string.omnix_pair_name_omnix),
                    subtitle = stringResource(R.string.omnix_pair_name_hint),
                    icon = OmnixEditLineIcon,
                    chevron = true,
                    enabled = !state.busy && state.nameConfirm == null,
                    onClick = viewModel::nameAsOmnix
                )
            }
        }
        OmnixPresence(state.nameResult) { ok ->
            OmnixHint(stringResource(if (ok) R.string.omnix_pair_name_done else R.string.omnix_pair_name_failed))
        }

        if (state.isOperator) {
            OperatorPanel(
                registeredSerial = state.registeredSerial,
                busy = state.busy,
                connected = state.connectedAddress != null,
                onRegister = viewModel::registerConnected
            )
        }
    }

    state.offer?.let { offer ->
        OmnixSheet(
            onDismiss = viewModel::dismissOffer,
            title = stringResource(R.string.omnix_pair_my_title),
            message = stringResource(R.string.omnix_pair_found_new, offer.model?.label ?: offer.clipSerial)
        ) {
            OmnixPrimaryButton(
                text = stringResource(R.string.omnix_pair_add),
                onClick = viewModel::addOffered,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(OmnixTheme.spacing.xs))
            OmnixSecondaryButton(
                text = stringResource(R.string.omnix_pair_cancel),
                onClick = viewModel::dismissOffer,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    state.confirmRelease?.let { pair ->
        ConfirmationSheet(
            request = ConfirmationRequest(
                title = stringResource(R.string.omnix_pair_release),
                detail = stringResource(R.string.omnix_pair_release_confirm, pairTitle(pair)),
                confirmLabel = stringResource(R.string.omnix_pair_release),
                cancelLabel = stringResource(R.string.omnix_pair_cancel),
                voiceEnabled = false
            ),
            onConfirm = viewModel::confirmRelease,
            onCancel = viewModel::cancelRelease
        )
    }
}

private fun pairTitle(pair: ClipPairInfo): String = pair.model?.label ?: pair.clipSerial

@Composable
private fun PairRow(pair: ClipPairInfo, connected: Boolean, enabled: Boolean, onRelease: () -> Unit) {
    OmnixSettingRow(
        title = pairTitle(pair),
        subtitle = if (connected) stringResource(R.string.omnix_pair_connected_badge) else lastSeenText(pair.lastSeenAt),
        leading = { ModelSwatch(pair.model) },
        trailing = {
            OmnixPill(text = stringResource(R.string.omnix_pair_release), onClick = onRelease, enabled = enabled)
        }
    )
}

/** Дата конца пробного Pro в локали телефона. */
internal fun formatTrialDate(instant: Instant): String =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        .withZone(ZoneId.systemDefault())
        .format(instant)

@Composable
private fun lastSeenText(raw: String?): String {
    val formatted = raw?.let { value ->
        runCatching {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
                .withZone(ZoneId.systemDefault())
                .format(Instant.parse(value))
        }.getOrNull()
    }
    return if (formatted == null) {
        stringResource(R.string.omnix_pair_never_seen)
    } else {
        stringResource(R.string.omnix_pair_last_seen, formatted)
    }
}

/** Цвет пары из каталога (HEX с сервера) на плитке, как иконка строки; без модели — нейтральный кружок. */
@Composable
private fun ModelSwatch(model: ClipModelInfo?) {
    val colors = OmnixTheme.colors
    val fill = model?.colorHex?.let { hex ->
        runCatching { Color(hex.toColorInt()) }.getOrNull()
    } ?: colors.surfaceFilled
    Box(
        modifier = Modifier
            .size(34.dp)
            .background(colors.surfaceElevated, RoundedCornerShape(11.dp)),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .background(fill, CircleShape)
                .border(BorderStroke(1.dp, colors.border), CircleShape)
        )
    }
}

@Composable
private fun OperatorPanel(
    registeredSerial: String?,
    busy: Boolean,
    connected: Boolean,
    onRegister: () -> Unit
) {
    Spacer(Modifier.height(OmnixTheme.spacing.md))
    OmnixStatusCard(
        icon = OmnixTuneLineIcon,
        title = stringResource(R.string.omnix_pair_operator_title),
        body = registeredSerial?.let { stringResource(R.string.omnix_pair_operator_serial_issued, it) }
    ) {
        OmnixSecondaryButton(
            text = stringResource(R.string.omnix_pair_operator_register),
            onClick = onRegister,
            enabled = !busy && connected,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
