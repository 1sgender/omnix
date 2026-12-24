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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.BuildConfig
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixTextButton
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.firstrun.OmnixRingMark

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
        AdminCodeDialog(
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
        // Контент — в скроллируемой области с весом: на высоком экране
        // занимает всё свободное место (кнопка прижата к низу, как в моке),
        // на низком с клавиатурой — скроллится, кнопка остаётся над IME.
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(TOP_GAP))

            OmnixRingMark(
                modifier = if (isCodeEntryAllowed(BuildConfig.FLAVOR)) {
                    Modifier.pointerInput(Unit) { detectTapGestures(onLongPress = { codeEntry = true }) }
                } else {
                    Modifier
                },
                width = MARK_WIDTH,
                height = MARK_HEIGHT
            )

            Spacer(Modifier.height(AFTER_MARK_GAP))

            Text(
                text = stringResource(
                    if (onRenew != null) R.string.omnix_activation_expired_title else R.string.omnix_activation_title
                ),
                style = ActivationTitleStyle,
                color = colors.textPrimary,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(TITLE_BODY_GAP))

            Text(
                text = stringResource(
                    if (onRenew != null) R.string.omnix_activation_expired_body else R.string.omnix_activation_body
                ),
                style = ActivationBodyStyle,
                color = colors.textSecondary,
                textAlign = TextAlign.Center
            )

            // Резерв под сообщение (min-height 20px мока) — появление и уход
            // ошибки не двигают кнопку.
            Spacer(Modifier.height(BODY_HINT_GAP))
            ActivationErrorHint(message = uiState.errorMessage)
        }

        if (onRenew != null) {
            OmnixSecondaryButton(
                text = stringResource(R.string.omnix_activation_renew),
                onClick = onRenew,
                enabled = !uiState.isLoading,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(RENEW_GAP))
        }

        // Единственный путь: подключённые наушники OMNIX из реестра активируют приложение
        // (вход по коду убран 14.12 по решению владельца).
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_pair_activate_cta),
            onClick = viewModel::activateWithPair,
            enabled = !uiState.isLoading,
            // Мок: выключенная кнопка — заливка fill-уровня, приглушённый текст.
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

        Spacer(Modifier.height(BOTTOM_GAP))
    }
}

/** Код от администратора для телефона-исключения (только сборка для своих). */
@Composable
private fun AdminCodeDialog(onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    var code by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.omnix_activation_admin_code)) },
        text = {
            OutlinedTextField(
                value = code,
                onValueChange = { code = it.take(CODE_MAX_LENGTH) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            OmnixTextButton(
                text = stringResource(R.string.omnix_setup_done),
                onClick = { onSubmit(code) },
                enabled = code.isNotBlank()
            )
        },
        dismissButton = { OmnixTextButton(text = stringResource(R.string.omnix_cancel), onClick = onDismiss) }
    )
}

/**
 * Сообщение об ошибке: резервирует высоту (min-height 20px мока), появляется
 * фейдом 0.2s. Отдельный composable вне ColumnScope — иначе компилятор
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
                style = ActivationHintStyle,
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

// ---- Типографика мока (локально: OmnixTypography — зона PR #93) ----

/** Заголовок мока: 22px/600, трекинг −0.02em. */
private val ActivationTitleStyle = TextStyle(
    fontSize = 22.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = (-0.44).sp
)

/** Подзаголовок мока: 15px серым, интерлиньяж 1.4, трекинг −0.008em. */
private val ActivationBodyStyle = TextStyle(
    fontSize = 15.sp,
    letterSpacing = (-0.12).sp,
    lineHeight = 21.sp
)

/** Сообщение ошибки мока: 13px. */
private val ActivationHintStyle = TextStyle(fontSize = 13.sp)

// ---- Ритм мока ----
private val TOP_GAP = 36.dp
private val MARK_WIDTH = 26.dp
private val MARK_HEIGHT = 20.dp
private val AFTER_MARK_GAP = 26.dp
private val TITLE_BODY_GAP = 6.dp
private val BODY_HINT_GAP = 18.dp
private val HINT_MIN_HEIGHT = 20.dp
private val BOTTOM_GAP = 28.dp
private val RENEW_GAP = 10.dp

/** Длинные старые коды — до 30 знаков с дефисами. */
private const val CODE_MAX_LENGTH = 40
