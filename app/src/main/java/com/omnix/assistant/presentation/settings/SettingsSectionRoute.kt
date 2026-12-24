package com.omnix.assistant.presentation.settings

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.omnix.assistant.BuildConfig
import com.omnix.assistant.R
import com.omnix.assistant.agent.messages.OmnixNotificationListener
import com.omnix.assistant.core.battery.BatteryOptimizationHelper
import com.omnix.assistant.presentation.components.OmnixAccessibilityLineIcon
import com.omnix.assistant.presentation.components.OmnixEyeLineIcon
import com.omnix.assistant.presentation.components.OmnixHairline
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixIconButton
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixScreenHeader
import com.omnix.assistant.presentation.components.OmnixTextButton
import com.omnix.assistant.presentation.components.OmnixTrashLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * Resolves a settings section key to its screen and wires it to the real
 * view models (§42).
 *
 * Keeping the mapping in one place means a section cannot exist in navigation
 * without a screen, or vice versa.
 */
@Composable
fun SettingsSectionRoute(
    section: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onOpenAutomations: () -> Unit = {},
    onOpenSection: (String) -> Unit = {},
    listeningActive: Boolean = false,
    onListeningChange: (Boolean) -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
    appearanceViewModel: AppearanceViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val appearanceState by appearanceViewModel.uiState.collectAsState()

    when (section) {
        SECTION_VOICE -> {
            // Исключение из оптимизации батареи перечитываем на ON_RESUME:
            // пользователь возвращается из системного диалога.
            var backgroundAllowed by remember {
                mutableStateOf(BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context))
            }
            var messagesAccess by remember { mutableStateOf(OmnixNotificationListener.isEnabled(context)) }
            // Открывали доступ, вернулись — а он выключен: показываем, как снять ограничение Android.
            var askedMessagesAccess by rememberSaveable { mutableStateOf(false) }
            var restrictedHint by rememberSaveable { mutableStateOf(false) }
            val installedMessengers = remember { installedMessengerNames(context) }
            val messengerViewModel: MessengerSettingsViewModel = hiltViewModel()
            val announceMessages by messengerViewModel.announce.collectAsState()
            val mailState by messengerViewModel.mail.collectAsState()
            var mailDialog by remember { mutableStateOf(false) }
            var smsAccess by remember { mutableStateOf(hasReadSms(context)) }
            // Отказ «больше не спрашивать»: системный диалог не появится — ведём в настройки приложения.
            val smsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                smsAccess = granted
                val activity = context as? Activity
                if (!granted && activity != null &&
                    !activity.shouldShowRequestPermissionRationale(Manifest.permission.READ_SMS)
                ) {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            }
            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        backgroundAllowed = BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context)
                        messagesAccess = OmnixNotificationListener.isEnabled(context)
                        if (askedMessagesAccess && !messagesAccess) restrictedHint = true
                        smsAccess = hasReadSms(context)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }
            VoiceSettingsScreen(
                modifier = modifier,
                onBack = onBack,
                speechRate = state.speechRate,
                wakeSensitivity = state.wakeWordSensitivity,
                wakeWordEnabled = state.wakeWordEnabled,
                // Прослушивание — это фактическое состояние службы (OmnixViewModel).
                listeningActive = listeningActive,
                backgroundAllowed = backgroundAllowed,
                haptics = appearanceState.haptics,
                automationCount = state.automations.size,
                onSpeechRateChange = viewModel::onSpeechRateChanged,
                onWakeSensitivityChange = viewModel::onWakeWordSensitivityChanged,
                onWakeWordEnabledChange = viewModel::onWakeWordEnabledChanged,
                onListeningChange = onListeningChange,
                onHapticsChange = appearanceViewModel::setHaptics,
                // Нет исключения — системный запрос; уже есть — экран
                // автозапуска/питания производителя (One UI усыпляет фон и так).
                onOpenBackgroundSettings = {
                    if (backgroundAllowed) {
                        BatteryOptimizationHelper.openOemAutostartSettings(context)
                    } else {
                        BatteryOptimizationHelper.requestIgnoreBatteryOptimizations(context)
                    }
                },
                onOpenAutomations = onOpenAutomations,
                messagesAccess = messagesAccess,
                announceMessages = announceMessages,
                onOpenNotificationAccess = {
                    askedMessagesAccess = true
                    OmnixNotificationListener.openSettings(context)
                },
                installedMessengers = installedMessengers,
                showRestrictedHint = restrictedHint,
                onOpenAppInfo = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                },
                onAnnounceMessagesChange = messengerViewModel::setAnnounce,
                smsAccess = smsAccess,
                onRequestSmsAccess = { smsPermission.launch(Manifest.permission.READ_SMS) },
                mailEmail = mailState.connectedEmail,
                onOpenMail = {
                    messengerViewModel.clearMailError()
                    mailDialog = true
                }
            )
            if (mailDialog) {
                MailConnectDialog(
                    state = mailState,
                    onConnect = messengerViewModel::connectMail,
                    onDisconnect = messengerViewModel::disconnectMail,
                    onDismiss = { mailDialog = false }
                )
            }
        }

        SECTION_AI -> {
            val modelState by viewModel.localModelState.collectAsState(
                initial = com.omnix.assistant.agent.localai.LocalModelState.NotInitialized
            )
            val aiModelViewModel: AiModelViewModel = hiltViewModel()
            val adminModels by aiModelViewModel.admin.collectAsState()
            val wakeListening by aiModelViewModel.wakeListening.collectAsState()
            AiSettingsScreen(
                modifier = modifier,
                onBack = onBack,
                modelChoice = {
                    // Модель выбирается в чате (чип у поля ввода) и голосом;
                    // здесь — что при этом уходит в облако.
                    PrivacyCloudCard()
                    if (adminModels.isAdmin) {
                        AdminModelSection(
                            state = adminModels,
                            onPin = aiModelViewModel::pinAdminModel,
                            modifier = Modifier.padding(top = 20.dp)
                        )
                        AdminWakeSection(
                            current = wakeListening,
                            onSelect = aiModelViewModel::setWakeListening,
                            modifier = Modifier.padding(top = 20.dp)
                        )
                    }
                },
                systemPrompt = state.systemPrompt,
                onSystemPromptChange = viewModel::onSystemPromptChanged,
                onSave = viewModel::saveAllSettings,
                saved = state.isSavedSuccess,
                modelState = modelState,
                onDownloadAny = { viewModel.downloadLocalModel(overMetered = true) },
                onDownloadWifi = { viewModel.downloadLocalModel(overMetered = false) },
                onCancelDownload = viewModel::cancelLocalModelDownload,
                onDeleteAndRedownload = viewModel::deleteAndRedownloadLocalModel
            )
        }

        SECTION_APPEARANCE -> AppearanceScreen(
            modifier = modifier,
            onBack = onBack,
            appearance = appearanceState.appearance,
            nightDimming = appearanceState.nightDimming,
            onAppearanceChange = appearanceViewModel::setAppearance,
            onNightDimmingChange = appearanceViewModel::setNightDimming
        )

        SECTION_ABOUT -> {
            // Long-press по версии открывает dev-секцию метрик в Diagnostics
            // (план пересборки фронта 2026-09-26, блок 8).
            val aboutViewModel: AboutViewModel = hiltViewModel()
            AboutScreen(
                modifier = modifier,
                onBack = onBack,
                accessState = when {
                    state.licenseInfo?.isExpired == true -> AccessDisplayState.Expired
                    state.licenseInfo?.isActivated == true -> AccessDisplayState.Active
                    else -> AccessDisplayState.NotConfigured
                },
                versionName = BuildConfig.VERSION_NAME,
                deviceCode = null,
                onManageAccount = { onOpenSection(SECTION_PROFILE) },
                onRenew = { onOpenSection(SECTION_TARIFFS) },
                onVersionLongPress = aboutViewModel::revealDevMetrics
            )
        }

        SECTION_LANGUAGE -> LanguageSettingsScreen(modifier = modifier, onBack = onBack)

        SECTION_MEMORY_COPY -> MemoryCopyRoute(modifier = modifier, onBack = onBack)

        SECTION_PROFILE -> {
            val info = state.licenseInfo
            val planViewModel: MePlanViewModel = hiltViewModel()
            val planState by planViewModel.state.collectAsState()
            val quotaViewModel: AiModelViewModel = hiltViewModel()
            val aiRemaining by quotaViewModel.remaining.collectAsState()
            // Остатки лимитов лежат в prefs без событий: перечитываем при каждом показе.
            LaunchedEffect(Unit) { planViewModel.refresh() }
            ProfileScreen(
                planState = planState,
                aiRemaining = aiRemaining,
                onOpenTariffs = { onOpenSection(SECTION_TARIFFS) },
                modifier = modifier,
                onBack = onBack,
                userName = state.userName,
                license = when {
                    info?.isExpired == true -> ProfileLicense.EXPIRED
                    info?.isActivated == true -> ProfileLicense.ACTIVE
                    else -> ProfileLicense.INACTIVE
                },
                expiryText = info?.expiryDate?.takeIf { it > 0L }?.let { millis ->
                    DateFormat.getDateInstance(DateFormat.LONG, Locale.getDefault()).format(Date(millis))
                },
                deviceName = listOf(Build.MANUFACTURER, Build.MODEL)
                    .distinct()
                    .joinToString(" ") { part -> part.replaceFirstChar { it.titlecase(Locale.getDefault()) } },
                onSaveName = viewModel::saveUserName
            )
        }

        SECTION_ADVANCED -> AdvancedSettingsScreen(
            modifier = modifier,
            onBack = onBack,
            accessToken = state.accessToken,
            tokenHidden = state.isAccessTokenHidden,
            tokenInvalid = state.isAccessTokenInvalid,
            saved = state.isSavedSuccess,
            onTokenChange = viewModel::onAccessTokenChanged,
            onToggleVisibility = viewModel::toggleAccessTokenVisibility,
            onSave = viewModel::saveAllSettings,
            onOpenAccessibilitySettings = {
                context.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            },
            // Near-miss захват (данные v0.2) — только dev/staging: в prod
            // запись аудио не существует (BuildConfig-гейт, PR-протокол).
            nearMissCaptureEnabled = BuildConfig.NEAR_MISS_CAPTURE_ENABLED,
            nearMissCapture = state.nearMissCapture,
            onNearMissCaptureChange = viewModel::onNearMissCaptureChanged,
            onClearNearMissCaptures = viewModel::clearNearMissCaptures
        )

        SECTION_DIAGNOSTICS -> DiagnosticsScreen(
            modifier = modifier,
            onBack = onBack
        )

        SECTION_COMPUTER -> ComputerScreen(modifier = modifier, onBack = onBack)
        SECTION_OFFLINE_SPEECH -> OfflineSpeechScreen(modifier = modifier, onBack = onBack)
        SECTION_WAKE_TRAINING -> WakeTrainingScreen(modifier = modifier, onBack = onBack)


        SECTION_ACCESSIBILITY_WIZARD -> AccessibilityWizardScreen(modifier = modifier, onBack = onBack)

        SECTION_TARIFFS -> {
            val tariffsViewModel: TariffsViewModel = hiltViewModel()
            val tariffsState by tariffsViewModel.state.collectAsState()
            TariffsScreen(
                state = tariffsState,
                onRequest = tariffsViewModel::request,
                onRefresh = tariffsViewModel::refresh,
                modifier = modifier,
                onBack = onBack
            )
        }

        else -> SectionScaffold(stringResource(R.string.omnix_settings_title), modifier, onBack) {}
    }
}

/**
 * Общая рамка подвкладки: заголовок с «назад» всегда на месте, под ним — одна фраза
 * о разделе ([intro]) и прокручиваемое содержимое.
 */
@Composable
internal fun SectionScaffold(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    intro: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val scroll = rememberScrollState()
    SectionFrame(title, modifier, onBack, scrolled = scroll.canScrollBackward) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(horizontal = SectionGutter)
        ) {
            intro?.let { OmnixHint(it, Modifier.padding(bottom = OmnixTheme.spacing.xs)) }
            content()
            Spacer(Modifier.height(OmnixTheme.spacing.xxl))
        }
    }
}

/** Рамка без прокрутки: для экранов, где список прокручивается сам. */
@Composable
internal fun SectionFrame(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    scrolled: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = modifier.fillMaxSize()) {
        OmnixScreenHeader(
            title = title,
            onBack = onBack,
            modifier = Modifier.padding(horizontal = SectionGutter, vertical = OmnixTheme.spacing.sm)
        )
        // Линия появляется, когда содержимое ушло под заголовок.
        Box(
            Modifier
                .fillMaxWidth()
                .height(OmnixHairline)
                .background(if (scrolled) OmnixTheme.colors.border else Color.Transparent)
        )
        content()
    }
}

/** Поля подвкладок — те же, что у списка «Я». */
internal val SectionGutter = 20.dp

@Composable
private fun AiSettingsScreen(
    modelChoice: @Composable () -> Unit,
    systemPrompt: String,
    onSystemPromptChange: (String) -> Unit,
    onSave: () -> Unit,
    saved: Boolean,
    modelState: com.omnix.assistant.agent.localai.LocalModelState,
    onDownloadAny: () -> Unit,
    onDownloadWifi: () -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteAndRedownload: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null
) {
    SectionScaffold(stringResource(R.string.omnix_ai_title), modifier, onBack) {
        OmnixSettingsSectionHeader(stringResource(R.string.omnix_local_model_title))
        LocalModelSettingsBlock(
            state = modelState,
            onDownloadAny = onDownloadAny,
            onDownloadWifi = onDownloadWifi,
            onCancelDownload = onCancelDownload,
            onDeleteAndRedownload = onDeleteAndRedownload
        )
        Spacer(Modifier.height(OmnixTheme.spacing.md))
        // The cloud provider stays server-managed: no provider names, no
        // temperature, no keys on the device.
        OmnixSettingsGroup {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                OmnixTextFieldRow(
                    title = stringResource(R.string.omnix_ai_personality),
                    subtitle = stringResource(R.string.omnix_ai_personality_body),
                    value = systemPrompt,
                    onValueChange = onSystemPromptChange,
                    placeholder = stringResource(R.string.omnix_ai_personality_example),
                    singleLine = false
                )
                SaveRow(saved = saved, onSave = onSave)
                Spacer(Modifier.height(OmnixTheme.spacing.sm))
            }
        }

        Spacer(Modifier.height(OmnixTheme.spacing.md))
        modelChoice()
    }
}

/** Save control shared by the editable sections. */
@Composable
private fun SaveRow(saved: Boolean, onSave: () -> Unit) {
    Spacer(Modifier.height(OmnixTheme.spacing.sm))
    OmnixPrimaryButton(
        text = stringResource(
            if (saved) R.string.omnix_advanced_saved else R.string.omnix_advanced_save
        ),
        onClick = onSave,
        enabled = !saved,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun AdvancedSettingsScreen(
    accessToken: String,
    tokenHidden: Boolean,
    tokenInvalid: Boolean,
    saved: Boolean,
    onTokenChange: (String) -> Unit,
    onToggleVisibility: () -> Unit,
    onSave: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    // Near-miss захват (данные v0.2) — dev/staging только: в prod запись
    // аудио не существует (BuildConfig-гейт, протокол COLLECTING.md).
    nearMissCaptureEnabled: Boolean = false,
    nearMissCapture: Boolean = false,
    onNearMissCaptureChange: (Boolean) -> Unit = {},
    onClearNearMissCaptures: () -> Unit = {}
) {
    SectionScaffold(
        stringResource(R.string.omnix_advanced_title),
        modifier,
        onBack,
        intro = stringResource(R.string.omnix_advanced_body)
    ) {
        val spacing = OmnixTheme.spacing

        // The token is editable here because a user re-entering it is the
        // documented recovery path when access stops working.
        OmnixSettingsGroup {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                OmnixTextFieldRow(
                    title = stringResource(R.string.omnix_advanced_access_token),
                    subtitle = stringResource(R.string.omnix_advanced_access_token_body),
                    value = accessToken,
                    onValueChange = onTokenChange,
                    placeholder = stringResource(R.string.omnix_not_configured),
                    isError = tokenInvalid,
                    errorText = stringResource(R.string.omnix_advanced_token_invalid),
                    visualTransformation = if (tokenHidden) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                    trailing = {
                        OmnixIconButton(
                            onClick = onToggleVisibility,
                            contentDescription = stringResource(R.string.omnix_advanced_show_hide)
                        ) {
                            Icon(
                                OmnixEyeLineIcon,
                                contentDescription = null,
                                tint = if (tokenHidden) OmnixTheme.colors.textSecondary else OmnixTheme.colors.textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                )
                SaveRow(saved = saved, onSave = onSave)
                Spacer(Modifier.height(spacing.sm))
            }
        }

        Spacer(Modifier.height(spacing.md))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_advanced_accessibility),
                subtitle = stringResource(R.string.omnix_advanced_accessibility_body),
                icon = OmnixAccessibilityLineIcon,
                action = stringResource(R.string.omnix_advanced_accessibility_action),
                onClick = onOpenAccessibilitySettings
            )
        }

        // Near-miss захват (данные v0.2, protocol training/COLLECTING.md §5):
        // явное опциональное включение, запись только локальная.
        if (nearMissCaptureEnabled) {
            Spacer(Modifier.height(spacing.md))
            OmnixSettingsGroup {
                OmnixToggleRow(
                    title = stringResource(R.string.omnix_advanced_nearmiss_title),
                    subtitle = stringResource(R.string.omnix_advanced_nearmiss_body),
                    checked = nearMissCapture,
                    onCheckedChange = onNearMissCaptureChange,
                    icon = OmnixMicLineIcon
                )
                if (nearMissCapture) {
                    OmnixGroupDivider(afterIcon = true)
                    OmnixSettingRow(
                        title = stringResource(R.string.omnix_advanced_nearmiss_clear),
                        icon = OmnixTrashLineIcon,
                        titleColor = OmnixTheme.colors.stateError,
                        onClick = onClearNearMissCaptures
                    )
                }
            }
        }
    }
}

/** Установленные мессенджеры, которые OMNIX читает по уведомлениям: «Telegram, WhatsApp». */
private fun installedMessengerNames(context: android.content.Context): String? {
    val pm = context.packageManager
    val names = com.omnix.assistant.agent.messages.MessengerApp.values()
        .filter { it != com.omnix.assistant.agent.messages.MessengerApp.SMS }
        .filter { app ->
            app.packages.any { pkg -> runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess }
        }
        .map { it.label }
    return names.takeIf { it.isNotEmpty() }?.joinToString(", ")
}

/** Выдан ли доступ к SMS (весь ящик голосом). */
private fun hasReadSms(context: Context): Boolean =
    androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) ==
        PackageManager.PERMISSION_GRANTED
