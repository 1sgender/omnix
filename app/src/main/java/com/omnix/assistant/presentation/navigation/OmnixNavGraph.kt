package com.omnix.assistant.presentation.navigation

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.IntState
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.offset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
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
import com.omnix.assistant.presentation.home.HomeRoute
import com.omnix.assistant.presentation.settings.AiModelViewModel
import com.omnix.assistant.presentation.settings.MeRoute
import com.omnix.assistant.presentation.settings.MemoryScreen
import com.omnix.assistant.presentation.settings.ConfirmationsScreen
import com.omnix.assistant.presentation.settings.PrivacyPolicyViewModel
import com.omnix.assistant.presentation.settings.PrivacyScreen
import com.omnix.assistant.agent.tools.accessibility.AccessibilityWizardRequest
import com.omnix.assistant.presentation.settings.SECTION_ACCESSIBILITY_WIZARD
import com.omnix.assistant.presentation.settings.SettingsSectionRoute
import com.omnix.assistant.presentation.state.OmnixViewModel
import com.omnix.assistant.presentation.state.listeningToggleOn
import com.omnix.assistant.voice.audio.Haptics
import com.omnix.assistant.presentation.translator.TranslatorRoute

/**
 * The OMNIX navigation graph (§20, §44).
 *
 * One `NavHost`, one persistent navigation bar, one shared [OmnixViewModel].
 * State remains hoisted above the host so returning Home restores the current
 * Core state without a separate, competing status indicator in navigation.
 *
 * Screens move the way the person moves through the app ([screenMove]): deeper
 * comes in from the right, «Back» leaves to the right. With reduced motion they
 * only cross-fade (§29).
 */
@Composable
fun OmnixNavGraph(
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
    omnixViewModel: OmnixViewModel = hiltViewModel()
) {
    val uiState by omnixViewModel.uiState.collectAsState()
    val motion = OmnixTheme.motion
    // Высота вкладок: экраны заканчиваются над ними, переводчик занимает и это место.
    val barHeight = remember { mutableIntStateOf(0) }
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

    TabFrame(
        barHeight = barHeight,
        modifier = modifier
            .fillMaxSize()
            .background(OmnixTheme.colors.background),
        // Full-screen modes draw their own controls and have no tab bar
        // (design v2 canvas: the Translator artboard).
        bar = {
            AnimatedVisibility(
                visible = currentRoute != OmnixDestination.Translator.route,
                enter = slideInVertically(motion.smooth.spec(IntOffset.VisibilityThreshold)) { it },
                exit = slideOutVertically(motion.smooth.spec(IntOffset.VisibilityThreshold)) { it }
            ) {
                // Secondary routes keep their parent tab lit (mock 2026-09-25).
                OmnixNavigationBar(
                    currentTab = tabForRoute(currentRoute, navController.previousBackStackEntry?.destination?.route),
                    onNavigate = { navController.navigateSingleTop(it) }
                )
            }
        }
    ) {
        NavHost(
            navController = navController,
            startDestination = OmnixDestination.Home.route,
            modifier = Modifier.statusBarsPadding(),
            enterTransition = { move(pop = false).enter(motion) },
            exitTransition = { move(pop = false).exit(motion) },
            popEnterTransition = { move(pop = true).enter(motion) },
            popExitTransition = { move(pop = true).exit(motion) }
        ) {
            screen(OmnixDestination.Home.route, barHeight) {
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

            screen(OmnixDestination.Me.route, barHeight) {
                MeRoute(onOpen = { navController.navigateSingleTop(it) })
            }

            screen(OmnixDestination.Chat.route, barHeight) {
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

            screen(OmnixDestination.Translator.route) {
                TranslatorRoute(
                    isOnline = uiState.isOnline,
                    onBack = navController::popBackStack
                )
            }

            screen(OmnixDestination.Devices.route, barHeight) {
                val devicesContext = LocalContext.current
                DevicesScreen(
                    clip = uiState.clip,
                    onFind = omnixViewModel::refreshHeadphones,
                    onOpenSystemBluetooth = {
                        devicesContext.startActivity(
                            Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    },
                    onBack = navController::popBackStack,
                    pairsSection = { com.omnix.assistant.presentation.devices.MyEarbudsSection() }
                )
            }

            screen(OmnixDestination.Privacy.route, barHeight) {
                // Удаление идёт через администратора (решение владельца 23.12).
                val deletionViewModel: com.omnix.assistant.presentation.settings.PrivacyDeletionViewModel = hiltViewModel()
                val deletion by deletionViewModel.ui.collectAsStateWithLifecycle()
                PrivacyScreen(
                    onBack = navController::popBackStack,
                    memory = { com.omnix.assistant.presentation.settings.PrivacyMemorySection() },
                    deletion = deletion,
                    onDelete = deletionViewModel::delete,
                    onCancelDelete = deletionViewModel::cancel
                )
            }

            screen(OmnixDestination.Confirmations.route, barHeight) {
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

            screen(OmnixDestination.Memory.route, barHeight) {
                // Память — только для админа: обычного пользователя возвращаем назад.
                val memoryAdminViewModel: AiModelViewModel = hiltViewModel()
                val memoryIsAdmin by memoryAdminViewModel.admin.collectAsStateWithLifecycle()
                if (!memoryIsAdmin.isAdmin) {
                    LaunchedEffect(Unit) { navController.popBackStack() }
                    return@screen
                }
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
                    onDownloadModel = { memoryViewModel.downloadModel(anyNetwork = false) },
                    onDeleteModel = memoryViewModel::deleteModel,
                    onRemoveProcedure = memoryViewModel::removeProcedure,
                    onRestoreHidden = memoryViewModel::restoreHidden
                )
            }

            screen(OmnixDestination.Reminders.route, barHeight) {
                RemindersScreen(onBack = navController::popBackStack)
            }

            screen(OmnixDestination.Automations.route, barHeight) {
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

            screen(
                route = OmnixDestination.SettingsSection.ROUTE_PATTERN,
                barHeight = barHeight,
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

private fun AnimatedContentTransitionScope<NavBackStackEntry>.move(pop: Boolean): ScreenMove =
    screenMove(initialState.destination.route, targetState.destination.route, pop)

/**
 * Экран графа. Свой непрозрачный фон обязателен: при переходе экраны едут друг над другом, и текст
 * одного просвечивал бы сквозь другой. Без [barHeight] экран занимает и место вкладок.
 */
private fun NavGraphBuilder.screen(
    route: String,
    barHeight: IntState? = null,
    arguments: List<NamedNavArgument> = emptyList(),
    content: @Composable (NavBackStackEntry) -> Unit
) {
    composable(route, arguments) { entry ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(OmnixTheme.colors.background)
                .then(if (barHeight != null) Modifier.aboveTabBar(barHeight) else Modifier),
            propagateMinConstraints = true
        ) { content(entry) }
    }
}

/**
 * Экраны и вкладки под ними. Вкладки лежат поверх экранов, а не под ними в столбик: когда они
 * уезжают для переводчика, прежний экран не меняет размер посреди движения.
 */
@Composable
private fun TabFrame(
    barHeight: MutableIntState,
    bar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    screens: @Composable () -> Unit
) {
    Layout(contents = listOf(screens, bar), modifier = modifier) { (screen, tabs), constraints ->
        // Вкладки меряются первыми: экраны читают их высоту, когда меряются сами.
        val placedTabs = tabs.map { it.measure(constraints.copy(minHeight = 0)) }
        val height = placedTabs.maxOfOrNull { it.height } ?: 0
        if (height > 0) barHeight.intValue = height
        val placedScreens = screen.map { it.measure(constraints) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            placedScreens.forEach { it.place(0, 0) }
            placedTabs.forEach { it.place(0, constraints.maxHeight - it.height) }
        }
    }
}

private fun Modifier.aboveTabBar(barHeight: IntState): Modifier = layout { measurable, constraints ->
    val bar = barHeight.intValue
    val content = measurable.measure(constraints.offset(vertical = -bar))
    layout(content.width, content.height + bar) { content.place(0, 0) }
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
