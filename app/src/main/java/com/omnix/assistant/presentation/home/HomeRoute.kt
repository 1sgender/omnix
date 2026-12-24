package com.omnix.assistant.presentation.home

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.core.battery.BatteryOptimizationHelper
import com.omnix.assistant.presentation.chat.ChatModelSheet
import com.omnix.assistant.presentation.chat.collectModelPickerState
import com.omnix.assistant.presentation.navigation.OmnixDestination
import com.omnix.assistant.presentation.settings.AiModelViewModel
import com.omnix.assistant.presentation.settings.MemoryCopyViewModel
import com.omnix.assistant.presentation.settings.SECTION_MEMORY_COPY
import com.omnix.assistant.presentation.state.AssistantPowerError
import com.omnix.assistant.presentation.state.OmnixUiState
import com.omnix.assistant.presentation.state.OmnixViewModel
import com.omnix.assistant.presentation.state.showBackgroundRestrictedCard

/**
 * Wires [HomeScreen] to the assistant: the logo turns the voice service on
 * and off through [OmnixViewModel.onLogoTap], and a missing microphone grant
 * is asked for right here — after the answer the switch is tried again, so
 * one tap on "Allow" is enough to turn OMNIX on.
 */
@Composable
fun HomeRoute(
    state: OmnixUiState,
    viewModel: OmnixViewModel,
    onClipTap: () -> Unit,
    onOpen: (OmnixDestination) -> Unit,
    onOpenTariffs: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    // Тот же выбор модели, что в шапке чата: одно состояние и один лист.
    val modelViewModel: AiModelViewModel = hiltViewModel()
    val modelPicker = collectModelPickerState(modelViewModel)
    var modelSheetOpen by remember { mutableStateOf(false) }
    val microphonePrompted by viewModel.microphonePrompted.collectAsStateWithLifecycle()

    // Исключение из оптимизации батареи: системный вопрос задаётся один раз,
    // после отказа One UI усыпляет OMNIX в фоне молча. Перечитываем на
    // ON_RESUME — пользователь возвращается из системного диалога.
    var batteryExempt by remember {
        mutableStateOf(BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context))
    }
    var backgroundCardDismissed by rememberSaveable { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryExempt = BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        viewModel.refreshPermissions()
        if (results[Manifest.permission.RECORD_AUDIO] == true) viewModel.onLogoTap()
    }

    // After a denial Android stops showing the prompt; only the app's
    // system page can grant the microphone then.
    val settingsNeeded = microphonePrompted &&
        (context as? Activity)?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == false

    HomeScreen(
        state = state,
        modifier = modifier,
        onLogoTap = viewModel::onLogoTap,
        onClipTap = onClipTap,
        onTranslatorTap = { onOpen(OmnixDestination.Translator) },
        onRemindersTap = { onOpen(OmnixDestination.Reminders) },
        onAutomationsTap = { onOpen(OmnixDestination.Automations) },
        modelPicker = modelPicker,
        onOpenModelPicker = { modelSheetOpen = true },
        microphoneSettingsNeeded = settingsNeeded,
        onPowerErrorAction = { error ->
            when {
                error != AssistantPowerError.MICROPHONE_PERMISSION -> viewModel.onLogoTap()
                settingsNeeded -> context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                else -> {
                    viewModel.markMicrophonePrompted()
                    // The notification is how the running assistant is seen
                    // and stopped from outside the app (Android 13+ asks).
                    val permissions = buildList {
                        add(Manifest.permission.RECORD_AUDIO)
                        // Звонки и сообщения по имени («позвони маме») без отдельного похода в настройки.
                        add(Manifest.permission.READ_CONTACTS)
                        add(Manifest.permission.CALL_PHONE)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                    permissionLauncher.launch(permissions.toTypedArray())
                }
            }
        },
        onPowerErrorDismiss = viewModel::dismissPowerError,
        onSystemStateAction = viewModel::refreshPermissions,
        backgroundRestricted = showBackgroundRestrictedCard(
            power = state.assistantPower,
            batteryExempt = batteryExempt,
            dismissed = backgroundCardDismissed
        ),
        onAllowBackground = { BatteryOptimizationHelper.requestIgnoreBatteryOptimizations(context) },
        onDismissBackground = { backgroundCardDismissed = true },
        notice = memoryCopyNotice(onOpen)
    )

    if (modelSheetOpen) {
        ChatModelSheet(
            state = modelPicker,
            onSelect = modelViewModel::select,
            onOpenTariffs = onOpenTariffs,
            onDismiss = { modelSheetOpen = false }
        )
    }
}

/** Новому приложению — предложение вернуть память; когда копия уже есть — просьба записать её код. */
@Composable
private fun memoryCopyNotice(onOpen: (OmnixDestination) -> Unit): HomeNotice? {
    val viewModel: MemoryCopyViewModel = hiltViewModel()
    val copy by viewModel.state.collectAsStateWithLifecycle()
    val open = { onOpen(OmnixDestination.SettingsSection(SECTION_MEMORY_COPY)) }
    return when {
        copy.offerRestore -> HomeNotice(
            stringResource(R.string.omnix_copy_home_restore), stringResource(R.string.omnix_copy_home_restore_action), open, viewModel::closeOffer
        )
        copy.askToSaveCode -> HomeNotice(
            stringResource(R.string.omnix_copy_home_code), stringResource(R.string.omnix_copy_code_show), open, viewModel::remindLater
        )
        else -> null
    }
}
