package com.omnix.assistant.presentation.navigation

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.omnix.assistant.R
import com.omnix.assistant.presentation.automations.AutomationsScreen
import com.omnix.assistant.presentation.chat.collectModelPickerState
import com.omnix.assistant.presentation.chat.ChatViewModel
import com.omnix.assistant.presentation.chat.ChatHandoffViewModel
import com.omnix.assistant.presentation.chat.OmnixChatScreen
import com.omnix.assistant.presentation.chat.PinnedChatsViewModel
import com.omnix.assistant.presentation.reminders.RemindersScreen
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.devices.DevicesScreen
import com.omnix.assistant.presentation.devices.DevicesCapabilitiesViewModel
import com.omnix.assistant.presentation.home.HomeRoute
import com.omnix.assistant.presentation.settings.AiModelViewModel
import com.omnix.assistant.presentation.settings.SettingsViewModel
import com.omnix.assistant.presentation.settings.MeRoute
import com.omnix.assistant.presentation.settings.MemoryScreen
import com.omnix.assistant.presentation.settings.ConfirmationsScreen
import com.omnix.assistant.presentation.settings.PrivacyPolicyViewModel
import com.omnix.assistant.presentation.settings.PrivacyScreen
import com.omnix.assistant.presentation.settings.SECTION_ABOUT
import com.omnix.assistant.presentation.settings.SECTION_ADVANCED
import com.omnix.assistant.presentation.settings.SECTION_AI
import com.omnix.assistant.presentation.settings.SECTION_APPEARANCE
import com.omnix.assistant.presentation.settings.SECTION_LANGUAGE
import com.omnix.assistant.presentation.settings.SECTION_VOICE
import com.omnix.assistant.agent.tools.accessibility.AccessibilityWizardRequest
import com.omnix.assistant.presentation.settings.SECTION_ACCESSIBILITY_WIZARD
import com.omnix.assistant.presentation.settings.SettingsSectionRoute
import com.omnix.assistant.presentation.state.OmnixViewModel
import com.omnix.assistant.presentation.state.listeningToggleOn
import com.omnix.assistant.voice.audio.Haptics
import com.omnix.assistant.presentation.state.SystemStateType
import com.omnix.assistant.presentation.translator.TranslatorRoute

/**
 * The OMNIX navigation graph (§20, §44).
 *
 * One `NavHost`, one persistent navigation bar, one shared [OmnixViewModel].
 * State remains hoisted above the host so returning Home restores the current
 * Core state without a separate, competing status indicator in navigation.
 *
 * Screen transitions are plain cross-fades: sliding panes would fight the
 * stillness the product depends on (§29).
 */
@Composable
fun OmnixNavGraph(
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
    omnixViewModel: OmnixViewModel = hiltViewModel()
) {
    val uiState by omnixViewModel.uiState.collectAsState()
    val enterMs = OmnixTheme.motion.screenEnterMs
    val exitMs = OmnixTheme.motion.screenExitMs
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route


    // Уведомление о заблокированном запуске приложения просит открыть мастер службы.
    // «Омни, переводчик» открывает экран переводчика; запускает его сам экран.
    val translatorRequested by com.omnix.assistant.voice.conversation.TranslatorScreenRequest.pending.collectAsState()
    LaunchedEffect(translatorRequested) {
        if (translatorRequested != null) navController.navigateSingleTop(OmnixDestination.Translator)
    }

    // «Поделиться → OMNIX» из другого приложения открывает чат; содержимое забирает он сам.
    val shared by com.omnix.assistant.presentation.chat.ChatShareRequest.pending.collectAsState()
    LaunchedEffect(shared) {
        if (shared != null) navController.navigateSingleTop(OmnixDestination.Chat)
    }

    val a11yWizardRequested by AccessibilityWizardRequest.pending.collectAsState()
    LaunchedEffect(a11yWizardRequested) {
        if (a11yWizardRequested) {
            AccessibilityWizardRequest.consume()
            navController.navigateSingleTop(OmnixDestination.SettingsSection(SECTION_ACCESSIBILITY_WIZARD))
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(OmnixTheme.colors.background)
    ) {
        NavHost(
            navController = navController,
            startDestination = OmnixDestination.Home.route,
            modifier = Modifier
                .weight(1f)
                .statusBarsPadding(),
            // Durations come from the motion tokens, which collapse when
            // reduced motion is on — a transitionSpec lambda cannot read
            // OmnixTheme, so they are hoisted here (§29).
            enterTransition = { fadeIn(tween(enterMs)) },
            exitTransition = { fadeOut(tween(exitMs)) },
            popEnterTransition = { fadeIn(tween(enterMs)) },
            popExitTransition = { fadeOut(tween(exitMs)) }
        ) {
            composable(OmnixDestination.Home.route) {
                HomeRoute(
                    state = uiState,
                    viewModel = omnixViewModel,
                    onClipTap = { navController.navigateSingleTop(OmnixDestination.Devices) },
                    onOpen = { navController.navigateSingleTop(it) },
                    onOpenTariffs = {
                        navController.navigateSingleTop(
                            OmnixDestination.SettingsSection(com.omnix.assistant.presentation.settings.SECTION_TARIFFS)
                        )
                    }
                )
            }

            composable(OmnixDestination.Me.route) {
                MeRoute(onOpen = { navController.navigateSingleTop(it) })
            }

            composable(OmnixDestination.Chat.route) {
                val chatViewModel: ChatViewModel = hiltViewModel()
                val chatState by chatViewModel.uiState.collectAsState()
                val chatContext = LocalContext.current
                val pinnedViewModel: PinnedChatsViewModel = hiltViewModel()
                val pinnedChats by pinnedViewModel.pinned.collectAsState()
                val chatTitles by pinnedViewModel.titles.collectAsState()
                val chatHandoff: ChatHandoffViewModel = hiltViewModel()
                val modelViewModel: com.omnix.assistant.presentation.settings.AiModelViewModel = hiltViewModel()
                LaunchedEffect(Unit) {
                    chatHandoff.take()?.let { chatViewModel.sendTextMessage(it) }
                }
                LaunchedEffect(shared) {
                    if (shared != null) {
                        com.omnix.assistant.presentation.chat.ChatShareRequest.consume()?.let(chatViewModel::acceptShared)
                    }
                }
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                OmnixChatScreen(
                    state = chatState,
                    isOnline = uiState.isOnline,
                    onInputChange = chatViewModel::onInputTextChanged,
                    onSend = {
                        Haptics.tick(chatContext)
                        chatViewModel.sendTextMessage()
                    },
                    onResend = chatViewModel::resend,
                    onEditMessage = chatViewModel::startEditing,
                    onCancelEditing = chatViewModel::cancelEditing,
                    onDeleteMessage = chatViewModel::deleteMessage,
                    onShowEarlier = chatViewModel::showEarlier,
                    onStop = chatViewModel::stopSending,
                    onConfirm = chatViewModel::confirmPendingAction,
                    onCancel = chatViewModel::cancelPendingAction,
                    onAttachmentPicked = chatViewModel::onAttachmentPicked,
                    onClearAttachment = chatViewModel::clearAttachment,
                    onImagePicked = chatViewModel::onImagePicked,
                    onClearImage = chatViewModel::clearImage,
                    onNewChat = chatViewModel::startNewConversation,
                    onOpenHistory = chatViewModel::openHistory,
                    onCloseHistory = chatViewModel::closeHistory,
                    onOpenConversation = chatViewModel::openConversation,
                    onDeleteConversation = {
                        chatViewModel.deleteConversation(it)
                        pinnedViewModel.forget(it)
                    },
                    pinnedIds = pinnedChats,
                    onTogglePin = pinnedViewModel::toggle,
                    customTitles = chatTitles,
                    onRename = pinnedViewModel::rename,
                    onAllowCloud = chatViewModel::confirmCloudConsent,
                    onKeepLocal = chatViewModel::denyCloudConsent,
                    onToggleDictation = chatViewModel::toggleVoiceDictation,
                    onSwitchToFlash = chatViewModel::switchToFlash,
                    modelPicker = collectModelPickerState(modelViewModel),
                    onSelectModel = modelViewModel::select,
                    onOpenTariffs = {
                        navController.navigateSingleTop(
                            OmnixDestination.SettingsSection(com.omnix.assistant.presentation.settings.SECTION_TARIFFS)
                        )
                    },
                    onCancelReminder = chatViewModel::cancelReminder,
                    onEditReminder = chatViewModel::editReminder
                )
                // Голосовая фаза в чате: на главной есть логотип, в чате его нет — без метки
                // «слушаю / думаю / отвечаю» выглядело, будто анимации зависли.
                val voiceMark = when (uiState.phase) {
                    is com.omnix.assistant.presentation.state.OmnixPhase.Listening,
                    is com.omnix.assistant.presentation.state.OmnixPhase.Recognizing ->
                        com.omnix.assistant.presentation.home.MarkMode.LISTEN
                    is com.omnix.assistant.presentation.state.OmnixPhase.Thinking,
                    is com.omnix.assistant.presentation.state.OmnixPhase.Executing ->
                        com.omnix.assistant.presentation.home.MarkMode.THINK
                    is com.omnix.assistant.presentation.state.OmnixPhase.Speaking ->
                        com.omnix.assistant.presentation.home.MarkMode.SPEAK
                    else -> null
                }
                if (voiceMark != null) {
                    com.omnix.assistant.presentation.home.OmnixMarkCore(
                        mode = voiceMark,
                        level = uiState.audioLevel,
                        markColor = OmnixTheme.colors.textPrimary,
                        discColor = OmnixTheme.colors.surface,
                        modifier = Modifier
                            .align(androidx.compose.ui.Alignment.BottomEnd)
                            .padding(end = 12.dp, bottom = 96.dp)
                            .size(84.dp),
                        reducedMotion = OmnixTheme.reducedMotion
                    )
                }
                }
            }

            composable(OmnixDestination.Translator.route) {
                TranslatorRoute(
                    isOnline = uiState.isOnline,
                    onBack = navController::popBackStack
                )
            }

            composable(OmnixDestination.Devices.route) {
                // «На этом телефоне» (план пересборки фронта 2026-09-26):
                // тот же DeviceCapabilityRegistry, которым планирует агент.
                // Снимок пересчитывается на ON_RESUME — вернувшись из
                // системного диалога разрешений, пользователь видит новые
                // статусы без перезапуска экрана.
                val capabilitiesViewModel: DevicesCapabilitiesViewModel = hiltViewModel()
                val capabilities by capabilitiesViewModel.snapshot
                    .collectAsStateWithLifecycle()
                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            capabilitiesViewModel.refresh()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) { _ -> capabilitiesViewModel.refresh() }
                val headphoneSettings: SettingsViewModel = hiltViewModel()
                val headphoneState by headphoneSettings.uiState.collectAsStateWithLifecycle()
                val devicesContext = LocalContext.current
                var liveMic by remember {
                    mutableStateOf(com.omnix.assistant.voice.live.LiveMicSettings.get(devicesContext))
                }
                DevicesScreen(
                    clip = uiState.clip,
                    translatorToHeadphones = headphoneState.translatorToHeadphones,
                    liveMicMode = liveMic,
                    onLiveMicModeChange = {
                        liveMic = it
                        com.omnix.assistant.voice.live.LiveMicSettings.set(devicesContext, it)
                    },
                    capabilities = capabilities,
                    onTranslatorToHeadphonesChange = headphoneSettings::onTranslatorToHeadphonesChanged,
                    onFind = omnixViewModel::refreshHeadphones,
                    onOpenSystemBluetooth = {
                        devicesContext.startActivity(
                            Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    },
                    onRequestPermissions = { permissions ->
                        permissionLauncher.launch(permissions.toTypedArray())
                    },
                    onOpenAccessibility = {
                        navController.navigate(OmnixDestination.SettingsSection(SECTION_ACCESSIBILITY_WIZARD).route)
                    },
                    onBack = navController::popBackStack,
                    pairsSection = { com.omnix.assistant.presentation.devices.MyEarbudsSection() }
                )
            }

            composable(OmnixDestination.Privacy.route) {
                // Privacy states facts, but its two actions must be real:
                // "manage permissions" opens this app's system page, and
                // deletion goes through the administrator (owner, 2026-12-23).
                // Working controls (rebuild plan 2026-09-26): policies,
                // trusted contacts and the screen-reading boundary write
                // through immediately — no batch save.
                val context = LocalContext.current
                val deletionViewModel: com.omnix.assistant.presentation.settings.PrivacyDeletionViewModel = hiltViewModel()
                val deletion by deletionViewModel.ui.collectAsStateWithLifecycle()
                PrivacyScreen(
                    microphoneAllowed =
                        uiState.systemState != SystemStateType.MICROPHONE_DENIED,
                    historyStored = true,
                    onBack = navController::popBackStack,
                    onOpenConfirmations = {
                        navController.navigateSingleTop(OmnixDestination.Confirmations)
                    },
                    memory = { com.omnix.assistant.presentation.settings.PrivacyMemorySection() },
                    onManagePermissions = {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                .setData(
                                    Uri.fromParts("package", context.packageName, null)
                                )
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    },
                    deletion = deletion,
                    onDelete = deletionViewModel::delete,
                    onCancelDelete = deletionViewModel::cancel
                )
            }

            composable(OmnixDestination.Confirmations.route) {
                val policyViewModel: PrivacyPolicyViewModel = hiltViewModel()
                val policyState by policyViewModel.uiState.collectAsStateWithLifecycle()
                ConfirmationsScreen(
                    policyState = policyState,
                    onBack = navController::popBackStack,
                    onCallPolicyChange = policyViewModel::setCallPolicy,
                    onMessagingPolicyChange = policyViewModel::setMessagingPolicy,
                    onAddTrustedContact = policyViewModel::addTrustedContact,
                    onRemoveTrustedContact = policyViewModel::removeTrustedContact
                )
            }

            composable(OmnixDestination.Memory.route) {
                // Память — только для админа: обычного пользователя возвращаем назад.
                val memoryAdminViewModel: AiModelViewModel = hiltViewModel()
                val memoryIsAdmin by memoryAdminViewModel.admin.collectAsStateWithLifecycle()
                if (!memoryIsAdmin.isAdmin) {
                    LaunchedEffect(Unit) { navController.popBackStack() }
                    return@composable
                }
                // OMNIX Memory 2.0: обзор, просмотр, история и связи, управление, копия памяти.
                val memoryViewModel: com.omnix.assistant.presentation.settings.MemoryViewModel = hiltViewModel()
                val memoryState by memoryViewModel.ui.collectAsStateWithLifecycle()
                MemoryScreen(
                    state = memoryState,
                    onBack = navController::popBackStack,
                    onAdd = memoryViewModel::add,
                    onQuery = memoryViewModel::setQuery,
                    onFilter = memoryViewModel::setFilter,
                    onShowHistory = memoryViewModel::setShowHistory,
                    onOpen = memoryViewModel::openDetail,
                    onCloseDetail = memoryViewModel::closeDetail,
                    onDelete = memoryViewModel::delete,
                    onEnabled = memoryViewModel::setEnabled,
                    onCloudPersonal = memoryViewModel::setCloudPersonal,
                    onDownloadModel = { memoryViewModel.downloadModel(anyNetwork = false) },
                    onDeleteModel = memoryViewModel::deleteModel,
                    onExport = memoryViewModel::export,
                    onImport = memoryViewModel::import,
                    onWipe = memoryViewModel::wipeAll,
                    onRemoveProcedure = memoryViewModel::removeProcedure,
                    onRestoreHidden = memoryViewModel::restoreHidden,
                    onMessageShown = memoryViewModel::clearMessage
                )
            }

            composable(OmnixDestination.Reminders.route) {
                RemindersScreen(onBack = navController::popBackStack)
            }

            composable(OmnixDestination.Automations.route) {
                val protocolPrompt = stringResource(R.string.omnix_protocols_prompt_prefix)
                val handoff: ChatHandoffViewModel = hiltViewModel()
                AutomationsScreen(
                    onBack = navController::popBackStack,
                    onDescribe = { description ->
                        handoff.put(protocolPrompt + description)
                        navController.navigateSingleTop(OmnixDestination.Chat)
                    }
                )
            }

            composable(
                route = OmnixDestination.SettingsSection.ROUTE_PATTERN,
                arguments = listOf(
                    navArgument(OmnixDestination.SettingsSection.ARG_SECTION) {
                        type = NavType.StringType
                    }
                )
            ) { entry ->
                val section = entry.arguments
                    ?.getString(OmnixDestination.SettingsSection.ARG_SECTION)
                    .orEmpty()
                SettingsSectionRoute(
                    section = section,
                    onBack = navController::popBackStack,
                    onOpenAutomations = {
                        navController.navigateSingleTop(OmnixDestination.Automations)
                    },
                    // Раздел из раздела («Профиль» → «Тарифы») — обычный переход в стек: у всех
                    // разделов один маршрут, и launchSingleTop заменял бы «Профиль», а «Назад»
                    // уводил сразу на «Я» (аудит 13.12).
                    onOpenSection = { next ->
                        navController.navigate(OmnixDestination.SettingsSection(next).route)
                    },
                    listeningActive = listeningToggleOn(uiState.assistantPower),
                    onListeningChange = omnixViewModel::setAssistantEnabled
                )
            }
        }

        // Navigation stays outside the NavHost so it remains a stable way to
        // reach Home, Chat, Headphones and Me while the live Core itself keeps a
        // single, unambiguous home on the Home screen. Secondary routes keep
        // their parent tab lit (mock 2026-09-25).
        // Full-screen modes draw their own controls and have no tab bar
        // (design v2 canvas: the Translator artboard).
        if (currentRoute != OmnixDestination.Translator.route) {
            OmnixNavigationBar(
                currentTab = tabForRoute(currentRoute, navController.previousBackStackEntry?.destination?.route),
                onNavigate = { navController.navigateSingleTop(it) }
            )
        }
    }

    // The confirmation sheet lives above every screen: a spoken command can
    // require confirmation while the user is looking at Settings (§17).
    uiState.confirmation?.let { request ->
        ConfirmationSheet(
            request = request,
            onConfirm = omnixViewModel::confirmPendingAction,
            onCancel = omnixViewModel::cancelPendingAction
        )
    }
}

/**
 * Navigates without stacking duplicates of the primary destinations, so the
 * back button always leads out of the app rather than through a history of
 * tab switches.
 */
private fun NavHostController.navigateSingleTop(destination: OmnixDestination) {
    // Открытая вкладка создалась бы заново, а «Поделиться → OMNIX» и черновик остались бы у прежней.
    if (currentDestination?.route == destination.route) return
    navigate(destination.route) {
        // Нажатие на вкладку всегда открывает её корень: подэкраны («Язык»,
        // «Профиль») не запоминаются, иначе «Я» открывалось бы там, где вышли.
        if (destination in OmnixDestination.primary) {
            popUpTo(OmnixDestination.Home.route)
        }
        launchSingleTop = true
    }
}

/** Section keys, re-exported so callers do not import the settings package. */
internal val settingsSections = listOf(
    SECTION_VOICE,
    SECTION_AI,
    SECTION_LANGUAGE,
    SECTION_APPEARANCE,
    SECTION_ABOUT,
    SECTION_ADVANCED
)
