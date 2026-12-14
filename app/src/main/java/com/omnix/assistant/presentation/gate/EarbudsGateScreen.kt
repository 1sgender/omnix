package com.omnix.assistant.presentation.gate

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixTextButton
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.firstrun.OmnixRingMark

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
private fun EarbudsGateScreen(
    state: EarbudsGateUiState,
    onBind: () -> Unit,
    onOperatorContinue: () -> Unit
) {
    val colors = OmnixTheme.colors
    val context = LocalContext.current
    val (titleRes, bodyRes) = when (state.step) {
        EarbudsGateStep.BIND -> R.string.omnix_gate_bind_title to R.string.omnix_gate_bind_body
        EarbudsGateStep.NOT_OMNIX -> R.string.omnix_gate_not_omnix_title to R.string.omnix_gate_not_omnix_body
        EarbudsGateStep.CHECKING -> R.string.omnix_gate_connect_title to R.string.omnix_gate_checking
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
            .padding(horizontal = OmnixTheme.spacing.screenHorizontal),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.weight(1f))
        OmnixRingMark(width = 34.dp, height = 26.dp)
        Spacer(Modifier.height(26.dp))
        Text(
            text = stringResource(titleRes),
            style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.44).sp),
            color = colors.textPrimary,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(bodyRes),
            style = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
            color = colors.textSecondary,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = state.messageRes?.let { stringResource(it) }.orEmpty(),
            style = TextStyle(fontSize = 13.sp),
            color = colors.stateError,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
        Spacer(Modifier.weight(1f))

        if (state.step == EarbudsGateStep.BIND) {
            OmnixPrimaryButton(
                text = stringResource(R.string.omnix_gate_bind_cta),
                onClick = onBind,
                enabled = !state.isBinding,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            OmnixPrimaryButton(
                text = stringResource(R.string.omnix_setup_connect_headphones),
                onClick = openBluetooth,
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (state.isOperator) {
            OmnixTextButton(
                text = stringResource(R.string.omnix_gate_operator_continue),
                onClick = onOperatorContinue,
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(Modifier.height(28.dp))
    }
}
