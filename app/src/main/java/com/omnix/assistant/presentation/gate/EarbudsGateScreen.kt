package com.omnix.assistant.presentation.gate

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixBluetoothLineIcon
import com.omnix.assistant.presentation.components.OmnixCenteredScroll
import com.omnix.assistant.presentation.components.OmnixHeadphonesLineIcon
import com.omnix.assistant.presentation.components.OmnixHintRow
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixTextButton
import com.omnix.assistant.presentation.design.OmnixTheme

/**
 * Заглушка «только с наушниками OMNIX» (решение владельца 14.12): лежит поверх
 * приложения, пока не подключена своя пара. Навигация под ней не сбрасывается —
 * сняли наушники и надели снова, вернулись туда же.
 */
@Composable
fun EarbudsGate(viewModel: EarbudsGateViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // Назвать свою пару «OMNIX»: системное разрешение всплывает само, без кнопок.
    val nameLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        viewModel.onNameConfirmShown()
    }
    LaunchedEffect(state.nameConfirm) {
        state.nameConfirm?.let { sender ->
            runCatching { nameLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
                .onFailure { viewModel.onNameConfirmShown() }
        }
    }
    if (state.step == EarbudsGateStep.OPEN) return
    EarbudsGateScreen(
        state = state,
        onBind = viewModel::bind,
        onOperatorContinue = viewModel::operatorContinue
    )
}

@Composable
internal fun EarbudsGateScreen(
    state: EarbudsGateUiState,
    onBind: () -> Unit,
    onOperatorContinue: () -> Unit
) {
    val colors = OmnixTheme.colors
    val spacing = OmnixTheme.spacing
    val context = LocalContext.current
    val (titleRes, bodyRes) = when (state.step) {
        EarbudsGateStep.BIND -> R.string.omnix_gate_bind_title to R.string.omnix_gate_bind_body
        EarbudsGateStep.NOT_OMNIX -> R.string.omnix_gate_not_omnix_title to R.string.omnix_gate_not_omnix_body
        else -> R.string.omnix_gate_connect_title to R.string.omnix_gate_connect_body
    }
    val openBluetooth = {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            // Касания не проходят к приложению под заглушкой.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .systemBarsPadding()
            .padding(horizontal = spacing.screenHorizontal)
    ) {
        OmnixCenteredScroll(Modifier.weight(1f).fillMaxWidth()) {
            EarbudsGateMark(state.step)
            Spacer(Modifier.height(spacing.xl))
            Text(
                text = stringResource(titleRes),
                style = OmnixTheme.typography.title2,
                color = colors.textPrimary,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(spacing.xs))
            Text(
                text = stringResource(bodyRes),
                style = OmnixTheme.typography.subheadline,
                color = colors.textSecondary,
                textAlign = TextAlign.Center
            )
            if (state.step == EarbudsGateStep.CONNECT || state.step == EarbudsGateStep.CHECKING) {
                Spacer(Modifier.height(spacing.xl))
                ConnectSteps()
            }
        }
        Status(state)
        Spacer(Modifier.height(spacing.md))
        OmnixPrimaryButton(
            text = stringResource(
                if (state.step == EarbudsGateStep.BIND) R.string.omnix_gate_bind_cta else R.string.omnix_setup_connect_headphones
            ),
            onClick = if (state.step == EarbudsGateStep.BIND) onBind else openBluetooth,
            enabled = !state.isBinding,
            modifier = Modifier.fillMaxWidth()
        )
        if (state.isOperator) {
            OmnixTextButton(
                text = stringResource(R.string.omnix_gate_operator_continue),
                onClick = onOperatorContinue,
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(Modifier.height(spacing.xl))
    }
}

/** Что сделать, чтобы наушники подключились. */
@Composable
private fun ConnectSteps() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(OmnixTheme.colors.surface, RoundedCornerShape(OmnixTheme.radius.medium))
            .padding(OmnixTheme.spacing.md),
        verticalArrangement = Arrangement.spacedBy(OmnixTheme.spacing.md)
    ) {
        OmnixHintRow(OmnixHeadphonesLineIcon, stringResource(R.string.omnix_gate_step_wear))
        OmnixHintRow(OmnixBluetoothLineIcon, stringResource(R.string.omnix_gate_step_bluetooth))
    }
}

/** Что происходит сейчас: ждём, проверяем или почему не вышло. */
@Composable
private fun Status(state: EarbudsGateUiState) {
    val colors = OmnixTheme.colors
    val textRes = state.messageRes ?: when (state.step) {
        EarbudsGateStep.CONNECT -> R.string.omnix_gate_waiting
        EarbudsGateStep.CHECKING -> R.string.omnix_gate_checking
        else -> null
    }
    Text(
        text = textRes?.let { stringResource(it) }.orEmpty(),
        style = OmnixTheme.typography.caption,
        color = if (state.messageRes != null) colors.stateError else colors.textTertiary,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    )
}
