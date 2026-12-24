package com.omnix.assistant.presentation.activation

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.BuildConfig
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixCenteredScroll
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixTextButton
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.gate.EarbudsGateMark
import com.omnix.assistant.presentation.gate.EarbudsGateStep

/**
 * Активация только наушниками OMNIX (решение владельца 14.12: вход по коду убран).
 * Пара из реестра, подключённая по Bluetooth, сама даёт доступ — сервер создаёт
 * аккаунт и лицензию. Ниже — переход в настройки Bluetooth, если наушники ещё
 * не подключены; при ошибке снизу короткое сообщение.
 *
 * Экран живёт и как гейт лицензии, и на первом запуске («У меня уже есть
 * наушники OMNIX»).
 *
 * [onRenew] не null — подписка закончилась: экран говорит об этом прямо
 * и ведёт к тарифам.
 */
@Composable
fun ActivationScreen(
    onActivationSuccess: () -> Unit,
    modifier: Modifier = Modifier,
    onRenew: (() -> Unit)? = null,
    viewModel: ActivationViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val colors = OmnixTheme.colors
    val spacing = OmnixTheme.spacing

    LaunchedEffect(uiState.isActivated) {
        if (uiState.isActivated) onActivationSuccess()
    }

    var codeEntry by rememberSaveable { mutableStateOf(false) }
    if (codeEntry) {
        AdminCodeSheet(
            onSubmit = {
                codeEntry = false
                viewModel.activateWithCode(it)
            },
            onDismiss = { codeEntry = false }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            .padding(horizontal = spacing.screenHorizontal),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Знак и текст по центру, кнопки прижаты к низу — как у заглушки «Подключите наушники OMNIX».
        OmnixCenteredScroll(Modifier.weight(1f).fillMaxWidth()) {
            EarbudsGateMark(
                step = if (uiState.isLoading) EarbudsGateStep.CHECKING else EarbudsGateStep.CONNECT,
                modifier = if (isCodeEntryAllowed(BuildConfig.FLAVOR)) {
                    Modifier.pointerInput(Unit) { detectTapGestures(onLongPress = { codeEntry = true }) }
                } else {
                    Modifier
                }
            )
            Spacer(Modifier.height(spacing.xl))
            Text(
                text = stringResource(
                    if (onRenew != null) R.string.omnix_activation_expired_title else R.string.omnix_activation_title
                ),
                style = OmnixTheme.typography.title2,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(Modifier.height(spacing.xs))
            Text(
                text = stringResource(
                    if (onRenew != null) R.string.omnix_activation_expired_body else R.string.omnix_activation_body
                ),
                style = OmnixTheme.typography.subheadline,
                color = colors.textSecondary,
                textAlign = TextAlign.Center
            )
        }
        ActivationErrorHint(message = uiState.errorMessage)
        Spacer(Modifier.height(spacing.md))

        if (onRenew != null) {
            OmnixSecondaryButton(
                text = stringResource(R.string.omnix_activation_renew),
                onClick = onRenew,
                enabled = !uiState.isLoading,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(spacing.sm))
        }

        // Единственный путь: подключённые наушники OMNIX из реестра активируют приложение
        // (вход по коду убран 14.12 по решению владельца).
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_pair_activate_cta),
            onClick = viewModel::activateWithPair,
            enabled = !uiState.isLoading,
            // Выключенная кнопка — заливка fill-уровня, приглушённый текст.
            disabledContainerColor = colors.surfaceFilled,
            disabledContentColor = colors.textSecondary,
            modifier = Modifier.fillMaxWidth()
        )

        OmnixTextButton(
            text = stringResource(R.string.omnix_setup_connect_headphones),
            onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            },
            enabled = !uiState.isLoading,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(spacing.xl))
    }
}

/** Код от администратора для телефона-исключения (только сборка для своих). */
@Composable
private fun AdminCodeSheet(onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    var code by remember { mutableStateOf("") }
    OmnixSheet(onDismiss = onDismiss, title = stringResource(R.string.omnix_activation_admin_code)) {
        OutlinedTextField(
            value = code,
            onValueChange = { code = it.take(CODE_MAX_LENGTH) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(OmnixTheme.spacing.md))
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_setup_done),
            onClick = { onSubmit(code) },
            enabled = code.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/**
 * Сообщение об ошибке над кнопкой: резервирует строку, чтобы появление ничего не сдвигало.
 * Отдельный composable вне ColumnScope — иначе компилятор
 * разрешает AnimatedVisibility в расширение колонки.
 */
@Composable
private fun ActivationErrorHint(message: String?) {
    Box(modifier = Modifier.heightIn(min = HINT_MIN_HEIGHT)) {
        AnimatedVisibility(
            visible = message != null,
            enter = fadeIn(tween(durationMillis = 200)),
            exit = fadeOut(tween(durationMillis = 200))
        ) {
            Text(
                text = message.orEmpty(),
                style = OmnixTheme.typography.caption,
                color = OmnixTheme.colors.stateError,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    // Ошибка должна дойти до скринридера без взгляда на
                    // экран (§28) — «живая» область, как в клип-флоу.
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

private val HINT_MIN_HEIGHT = 20.dp

/** Длинные старые коды — до 30 знаков с дефисами. */
private const val CODE_MAX_LENGTH = 40
