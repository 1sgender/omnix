package com.omnix.assistant.presentation

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.agent.localai.LocalModelManager
import com.omnix.assistant.agent.localai.LocalModelState
import com.omnix.assistant.agent.memory.copy.MemoryCopies
import com.omnix.assistant.core.license.LicenseManager
import com.omnix.assistant.core.permission.PermissionOutcome
import com.omnix.assistant.core.permission.PermissionPrompts
import com.omnix.assistant.core.permission.PermissionTexts
import com.omnix.assistant.presentation.account.SignInRoute
import com.omnix.assistant.presentation.components.OmnixSheetHost
import com.omnix.assistant.presentation.components.omnixArrive
import com.omnix.assistant.presentation.permission.PermissionSettingsDialog
import com.omnix.assistant.presentation.activation.ActivationScreen
import com.omnix.assistant.presentation.localmodel.OfflinePackDialog
import com.omnix.assistant.presentation.localmodel.OfflinePackPrompt
import com.omnix.assistant.voice.offline.OfflinePack
import com.omnix.assistant.voice.offline.OfflineSpeechModelStore
import com.omnix.assistant.presentation.launch.LaunchStatus
import com.omnix.assistant.presentation.launch.OmnixLaunchScreen
import com.omnix.assistant.presentation.launch.licenceGateBlocks
import com.omnix.assistant.presentation.navigation.OmnixNavGraph
import com.omnix.assistant.update.AppUpdatePrompt
import com.omnix.assistant.update.OtaDownloadMonitor
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.omnix.assistant.data.preferences.OmnixExperienceStore
import com.omnix.assistant.presentation.firstrun.FirstRunRoute
import androidx.hilt.navigation.compose.hiltViewModel
import com.omnix.assistant.core.locale.OwnAppLocale
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.settings.AppearanceViewModel
import com.omnix.assistant.presentation.settings.TariffsScreen
import com.omnix.assistant.presentation.settings.TariffsViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val TOAST_MAX_CHARS = 80

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(OwnAppLocale.wrap(newBase))
    }

    @Inject
    lateinit var licenseManager: LicenseManager

    @Inject
    lateinit var memoryCopies: MemoryCopies

    @Inject
    lateinit var experienceStore: OmnixExperienceStore

    /** Просьбы стереть память или историю: ответ админа узнаём, когда приложение открыто. */
    @Inject
    lateinit var deletionApprovals: com.omnix.assistant.core.privacy.DeletionApprovals

    @Inject
    lateinit var localModelManager: LocalModelManager

    /** Офлайн-режим: локальный ИИ + голос + распознавание одним пакетом. */
    @Inject
    lateinit var offlinePack: OfflinePack

    @Inject
    lateinit var speechModelStore: OfflineSpeechModelStore

    /** Ход OTA-загрузки для дуги ядра (см. AppUpdatePrompt). */
    @Inject
    lateinit var otaDownloadMonitor: OtaDownloadMonitor

    private val permissionPromptLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { grants -> onPermissionPromptResult(grants) }

    /** Разрешения, отказанные насовсем: непустой список показывает диалог «Открыть настройки». */
    private var settingsPromptPermissions: List<String> by mutableStateOf(emptyList())

    /**
     * Ответ на системный запрос от инструмента. Выдали: команда повторяется
     * сама и её итог объявляется (чат показывает, голос озвучивает). Отказали
     * насовсем: системный диалог больше не покажется, ведём в настройки.
     */
    private fun onPermissionPromptResult(grants: Map<String, Boolean>) {
        if (grants.isEmpty()) {
            // Диалог закрыт без ответа: отложенный повтор больше не актуален.
            PermissionPrompts.cancelRetries()
            return
        }
        val denied = grants.filterValues { granted -> !granted }.keys.toList()
        val retry = PermissionPrompts.takeRetry()
        if (denied.isEmpty()) {
            if (retry == null) return
            lifecycleScope.launch {
                val outcome = runCatching { retry() }.getOrNull()
                announcePermissionOutcome(outcome ?: getString(R.string.omnix_perm_granted_repeat))
            }
            return
        }
        val permanent = PermissionOutcome.permanentlyDenied(denied) { shouldShowRequestPermissionRationale(it) }
        if (permanent.isNotEmpty()) settingsPromptPermissions = permanent
        announcePermissionOutcome(getString(R.string.omnix_perm_denied))
    }

    private fun announcePermissionOutcome(message: String) {
        // Тост только для коротких статусов: длинный итог инструмента (текст, список)
        // в тосте обрезается и пропадает, он доезжает через announce в чат и голос.
        if (message.length <= TOAST_MAX_CHARS) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        PermissionPrompts.announce(message)
    }

    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
        runCatching { startActivity(intent) }
    }

    /** Guards the first frame while stored preferences are read. */
    private var splashHeld: Boolean by mutableStateOf(true)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWizardExtra(intent)
        handleMusicExtra(intent)
        com.omnix.assistant.presentation.chat.ChatShareRequest.accept(this, intent)
    }

    /** Нажатие на уведомление / карточку плеера в шторке: открыть полноэкранный плеер. */
    private fun handleMusicExtra(intent: Intent?) {
        if (intent?.getBooleanExtra(com.omnix.assistant.agent.media.hinlen.MusicScreenRequest.EXTRA_OPEN_PLAYER, false) == true) {
            intent.removeExtra(com.omnix.assistant.agent.media.hinlen.MusicScreenRequest.EXTRA_OPEN_PLAYER)
            com.omnix.assistant.agent.media.hinlen.MusicScreenRequest.request()
        }
    }

    /** Уведомление о заблокированном запуске просит открыть мастер службы доступности. */
    private fun handleWizardExtra(intent: Intent?) {
        if (intent?.getBooleanExtra(
                com.omnix.assistant.agent.tools.accessibility.AccessibilityWizardRequest.EXTRA_OPEN_WIZARD,
                false
            ) == true
        ) {
            intent?.removeExtra(
                com.omnix.assistant.agent.tools.accessibility.AccessibilityWizardRequest.EXTRA_OPEN_WIZARD
            )
            com.omnix.assistant.agent.tools.accessibility.AccessibilityWizardRequest.request()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            handleWizardExtra(intent)
            handleMusicExtra(intent)
            com.omnix.assistant.presentation.chat.ChatShareRequest.accept(this, intent)
        }
        // Инструменту не хватило разрешения: спрашиваем системным диалогом сразу.
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                com.omnix.assistant.core.permission.PermissionPrompts.pending.collect { wanted ->
                    if (wanted.isNotEmpty()) {
                        com.omnix.assistant.core.permission.PermissionPrompts.clear()
                        val missing = wanted.filter {
                            androidx.core.content.ContextCompat.checkSelfPermission(this@MainActivity, it) !=
                                android.content.pm.PackageManager.PERMISSION_GRANTED
                        }
                        if (missing.isNotEmpty()) permissionPromptLauncher.launch(missing.toTypedArray())
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) { deletionApprovals.sync() }
        }
        // Чат не начинается заново при каждом открытии: разговор один, большой,
        // и продолжается с того же места (ChatConversationStore).

        // Cheaper and more reliable than drawing a placeholder: the window
        // simply does not draw until the theme is known.
        window.decorView.findViewById<android.view.View>(android.R.id.content)?.let { content ->
            content.viewTreeObserver.addOnPreDrawListener { !splashHeld }
        }

        setContent {
            // Appearance is resolved above the theme so that the choice
            // applies to every screen at once (§47).
            val appearanceViewModel: AppearanceViewModel = hiltViewModel()
            val appearanceState by appearanceViewModel.uiState.collectAsState()

            // Hold the very first frame until the stored preferences have
            // been read. Without this a dark-mode user sees a light flash on
            // every cold start, because the default is resolved first.
            SideEffect { splashHeld = !appearanceState.loaded }

            OmnixTheme(appearanceState.appearance) {
                OmnixSheetHost(Modifier.fillMaxSize()) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = OmnixTheme.colors.background
                    ) {
                        // First run is driven by a persisted flag, not by the
                        // permission state: a user who skipped the microphone
                        // should not be sent back through onboarding forever.
                        val onboardingCompleted by experienceStore.onboardingCompleted
                            .collectAsState(initial = true)
                        var firstRunDone by remember { mutableStateOf(false) }
                        val showFirstRun = !onboardingCompleted && !firstRunDone
                        val licenseInfo by licenseManager.licenseFlow.collectAsState(
                            initial = licenseManager.getLicenseInfo()
                        )
                        // Вердикт сервера живёт в процессе (LicenseManager): новый экран
                        // (смена языка, повторное открытие при живой голосовой службе)
                        // не ждёт сеть заново. Не rememberSaveable: после смерти
                        // процесса проверка снова обязательна.
                        var serverCheckComplete by remember { mutableStateOf(licenseManager.isActivatedAndValid()) }
                        // Сервер не ответил, а свежей успешной проверки на телефоне нет:
                        // показываем это прямо (повторить), а не молча
                        // отправляем человека с действующей лицензией на активацию.
                        var serverUnreachable by remember { mutableStateOf(false) }
                        var licenceRetry by remember { mutableIntStateOf(0) }

                        LaunchedEffect(showFirstRun, licenceRetry) {
                            if (!showFirstRun) {
                                serverUnreachable = false
                                // Кэш не открывает продукт сам: при любой связи решает
                                // сервер; без связи LicenseManager применяет офлайн-льготу
                                // по непросроченному кэшу последней успешной проверки.
                                val result = licenseManager.refreshFromServer()
                                serverUnreachable = licenceGateBlocks(verifiedInProcess = serverCheckComplete, result = result)
                                if (!serverUnreachable) serverCheckComplete = true
                            }
                        }

                        // Вход в Google — самое первое: дальше OMNIX уже знает человека.
                        var signingIn by remember { mutableStateOf(memoryCopies.state.value.account == null) }

                        when {
                            signingIn -> SignInRoute(onFinished = { signingIn = false })
                            showFirstRun -> {
                                FirstRunRoute(
                                    onFinished = {
                                        firstRunDone = true
                                        lifecycleScope.launch {
                                            experienceStore.setOnboardingCompleted(true)
                                        }
                                    }
                                )
                            }
                            serverUnreachable -> {
                                OmnixLaunchScreen(
                                    status = LaunchStatus.ServerUnreachable,
                                    onRetry = { licenceRetry += 1 }
                                )
                            }
                            !serverCheckComplete -> {
                                OmnixLaunchScreen(status = LaunchStatus.CheckingLicence)
                            }
                            !licenseInfo.isActivated || licenseInfo.isExpired -> {
                                // Подписка закончилась: кроме кода с карточки — путь к
                                // продлению. Тарифы открываются прямо здесь: навграф
                                // за этим гейтом недоступен.
                                var showRenewal by rememberSaveable { mutableStateOf(false) }
                                if (licenseInfo.isExpired && showRenewal) {
                                    val tariffsViewModel: TariffsViewModel = hiltViewModel()
                                    val tariffsState by tariffsViewModel.state.collectAsState()
                                    val closeRenewal = {
                                        showRenewal = false
                                        // После оплаты перепроверка у сервера открывает приложение.
                                        licenceRetry += 1
                                    }
                                    BackHandler(onBack = closeRenewal)
                                    TariffsScreen(
                                        state = tariffsState,
                                        onRequest = tariffsViewModel::request,
                                        onRefresh = tariffsViewModel::refresh,
                                        modifier = Modifier.systemBarsPadding(),
                                        onBack = closeRenewal
                                    )
                                } else {
                                    ActivationScreen(
                                        onActivationSuccess = { serverCheckComplete = true },
                                        onRenew = if (licenseInfo.isExpired) {
                                            { showRenewal = true }
                                        } else {
                                            null
                                        }
                                    )
                                }
                            }
                            else -> {
                                // Вопрос про офлайн-режим (локальный ИИ + голос +
                                // распознавание): только после активации, при каждом
                                // запуске, пока пакет не на телефоне и не качается
                                // (решение владельца 2026-11-12). «Позже» — до
                                // следующего запуска.
                                val modelState by localModelManager.stateFlow.collectAsState(
                                    initial = LocalModelState.NotInitialized
                                )
                                val speechStates by speechModelStore.states.collectAsState()
                                val packInstalled by produceState<Boolean?>(null, modelState, speechStates) {
                                    value = offlinePack.isInstalled()
                                }
                                val packMissingMb by produceState(offlinePack.totalSizeMb, modelState, speechStates) {
                                    value = offlinePack.missingSizeMb()
                                }
                                val packPromptDismissed by OfflinePackPrompt.dismissed.collectAsState()
                                // Свой голос OMNIX — основной: качается сам по Wi-Fi при подходящем языке.
                                LaunchedEffect(Unit) { offlinePack.ensurePrimaryVoice() }
                                // Навграф не убирается, пока локальная модель грузится в
                                // память (перезагрузка после простоя, переключение на
                                // «На телефоне»): иначе теряются открытый экран, стек
                                // навигации и ответ в чате. Ожидание показывает сам чат.
                                // После экрана запуска приложение проступает, а не выскакивает.
                                OmnixNavGraph(Modifier.omnixArrive(fromScale = 0.97f, rise = 0.dp))
                                // Мини-плеер «остров» и полноэкранный плеер — поверх любого экрана (главная, чат, настройки).
                                com.omnix.assistant.presentation.home.FloatingMusicIsland()
                                com.omnix.assistant.presentation.home.MusicFullPlayerHost()
                                if (packInstalled == false && !packPromptDismissed &&
                                    !offlinePack.isDownloading(modelState)
                                ) {
                                    OfflinePackDialog(
                                        totalSizeMb = packMissingMb,
                                        onDownloadAny = {
                                            OfflinePackPrompt.dismiss()
                                            lifecycleScope.launch { offlinePack.downloadAll(overMetered = true) }
                                        },
                                        onDownloadWifi = {
                                            OfflinePackPrompt.dismiss()
                                            lifecycleScope.launch { offlinePack.downloadAll(overMetered = false) }
                                        },
                                        onLater = OfflinePackPrompt::dismiss
                                    )
                                }
                                // Только с наушниками OMNIX (решение владельца 14.12): без
                                // подключённой своей пары — заглушка поверх приложения.
                                com.omnix.assistant.presentation.gate.EarbudsGate()
                            }
                        }
                        // Самообновление staging-сборок: проверка раз за холодный
                        // старт на ВСЕХ экранах (включая активацию и онбординг) —
                        // иначе баг в активации лечится только ручной переустановкой.
                        // На остальных флейворах молчит.
                        AppUpdatePrompt(otaDownloadMonitor)
                        if (settingsPromptPermissions.isNotEmpty()) {
                            PermissionSettingsDialog(
                                accessLabel = PermissionTexts.describe(this@MainActivity, settingsPromptPermissions),
                                onOpenSettings = {
                                    settingsPromptPermissions = emptyList()
                                    openAppSettings()
                                },
                                onDismiss = { settingsPromptPermissions = emptyList() }
                            )
                        }
                    }
                }
            }
        }
    }

}
