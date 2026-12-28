package com.omnix.assistant.presentation

import android.app.LocaleManager
import android.content.Context
import android.graphics.Bitmap
import android.os.LocaleList
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.omnix.assistant.R
import com.omnix.assistant.agent.automation.model.AutomationActionLabel
import com.omnix.assistant.agent.automation.model.AutomationTriggerLabel
import com.omnix.assistant.agent.automation.model.LabeledAction
import com.omnix.assistant.agent.automation.model.RuleLabels
import com.omnix.assistant.agent.decision.AiModelChoice
import com.omnix.assistant.agent.decision.AiTier
import com.omnix.assistant.agent.localai.LocalModelState
import com.omnix.assistant.agent.memory.copy.MemoryCopyState
import com.omnix.assistant.agent.memory.v2.FactCategory
import com.omnix.assistant.agent.memory.v2.FactStatus
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenRunStep
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStep
import com.omnix.assistant.agent.translator.TranslationLanguages
import com.omnix.assistant.core.license.AiQuotaRemaining
import com.omnix.assistant.core.license.AiReserve
import com.omnix.assistant.core.license.PlanEntitlements
import com.omnix.assistant.core.license.QuotaLine
import com.omnix.assistant.core.license.QuotaResetUnit
import com.omnix.assistant.core.license.ReserveNote
import com.omnix.assistant.core.license.ResetWait
import com.omnix.assistant.core.payments.ManualOrder
import com.omnix.assistant.core.payments.ManualOrderStatus
import com.omnix.assistant.core.payments.PaymentContact
import com.omnix.assistant.core.payments.TariffPlan
import com.omnix.assistant.core.payments.TariffsCatalog
import com.omnix.assistant.agent.reminder.ReminderEntity
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import com.omnix.assistant.presentation.activation.ActivationScreen
import com.omnix.assistant.presentation.automations.AutomationUiModel
import com.omnix.assistant.presentation.automations.AutomationsScreen
import com.omnix.assistant.presentation.automations.NewScenarioSheet
import com.omnix.assistant.presentation.automations.ScenarioSheet
import com.omnix.assistant.presentation.chat.ChatAttachSheet
import com.omnix.assistant.presentation.chat.ChatMessageCallbacks
import com.omnix.assistant.presentation.chat.ChatMessageMenu
import com.omnix.assistant.presentation.chat.ChatModelPickerState
import com.omnix.assistant.presentation.chat.ChatModelSheet
import com.omnix.assistant.presentation.chat.ChatUiState
import com.omnix.assistant.presentation.chat.OmnixChatScreen
import com.omnix.assistant.presentation.chat.ReminderCard
import com.omnix.assistant.presentation.components.OmnixSheetHost
import com.omnix.assistant.presentation.design.OmnixAppearance
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.devices.DevicesScreen
import com.omnix.assistant.presentation.devices.MyEarbudsSection
import com.omnix.assistant.presentation.gate.EarbudsGateScreen
import com.omnix.assistant.presentation.gate.EarbudsGateStep
import com.omnix.assistant.presentation.gate.EarbudsGateUiState
import com.omnix.assistant.presentation.home.HomeNotice
import com.omnix.assistant.presentation.home.HomeScreen
import com.omnix.assistant.presentation.home.MarkMode
import com.omnix.assistant.presentation.overlay.Capsule
import com.omnix.assistant.presentation.overlay.CapsuleState
import com.omnix.assistant.presentation.overlay.CapsuleText
import com.omnix.assistant.presentation.localmodel.OfflinePackDialog
import com.omnix.assistant.presentation.permission.PermissionSettingsDialog
import com.omnix.assistant.presentation.reminders.RemindersScreen
import com.omnix.assistant.presentation.reminders.RemindersViewModel
import com.omnix.assistant.presentation.settings.AccessItem
import com.omnix.assistant.presentation.settings.ConfirmationsScreen
import com.omnix.assistant.presentation.settings.CopyScreenState
import com.omnix.assistant.presentation.settings.MailConnectDialog
import com.omnix.assistant.presentation.settings.MailUiState
import com.omnix.assistant.presentation.settings.MeRoute
import com.omnix.assistant.presentation.settings.MemoryCopyScreen
import com.omnix.assistant.presentation.settings.MemoryFactUi
import com.omnix.assistant.presentation.settings.MemoryScreen
import com.omnix.assistant.presentation.settings.MemoryUiState
import com.omnix.assistant.presentation.settings.MessagesScreen
import com.omnix.assistant.presentation.settings.MessagesUiState
import com.omnix.assistant.presentation.settings.PermissionsScreen
import com.omnix.assistant.presentation.settings.PrivacyMemorySection
import com.omnix.assistant.presentation.settings.PrivacyScreen
import com.omnix.assistant.presentation.settings.ProfileLicense
import com.omnix.assistant.presentation.settings.ProfileScreen
import com.omnix.assistant.presentation.settings.RoadLinkSheet
import com.omnix.assistant.presentation.settings.RoadScreen
import com.omnix.assistant.presentation.settings.RoadStatus
import com.omnix.assistant.presentation.settings.RoadUiState
import com.omnix.assistant.presentation.settings.SECTION_ABOUT
import com.omnix.assistant.presentation.settings.SECTION_ACCESSIBILITY_WIZARD
import com.omnix.assistant.presentation.settings.SECTION_ADVANCED
import com.omnix.assistant.presentation.settings.SECTION_ANSWER_STYLE
import com.omnix.assistant.presentation.settings.SECTION_APPEARANCE
import com.omnix.assistant.presentation.settings.SECTION_COMPUTER
import com.omnix.assistant.presentation.settings.SECTION_DIAGNOSTICS
import com.omnix.assistant.presentation.settings.SECTION_LANGUAGE
import com.omnix.assistant.presentation.settings.SECTION_OFFLINE_SPEECH
import com.omnix.assistant.presentation.settings.SECTION_ROAD
import com.omnix.assistant.presentation.settings.SECTION_STATION
import com.omnix.assistant.presentation.settings.SECTION_VOICE
import com.omnix.assistant.presentation.settings.SECTION_WAKE_TRAINING
import com.omnix.assistant.presentation.settings.SettingsSectionRoute
import com.omnix.assistant.presentation.settings.TariffsScreen
import com.omnix.assistant.presentation.settings.TariffsUiState
import com.omnix.assistant.presentation.state.ClipCapability
import com.omnix.assistant.presentation.state.ClipState
import com.omnix.assistant.presentation.state.OmnixUiState
import com.omnix.assistant.presentation.translator.TranslatorScreen
import com.omnix.assistant.voice.conversation.ConversationLine
import com.omnix.assistant.voice.conversation.ConversationState
import com.omnix.assistant.voice.conversation.OfflineGap
import com.omnix.assistant.voice.conversation.Speaker
import com.omnix.assistant.voice.live.LiveMicMode
import com.omnix.assistant.voice.live.MicNotice
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Открывает каждый подэкран и сохраняет снимок: экран обязан открыться и не уронить
 * приложение, а как он выглядит, видно в артефакте CI android-api34-instrumentation.
 *
 * Данные на экранах вымышленные: репозиторий и артефакты публичные.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class ScreenTourTest {

    private class Shot(val name: String, val light: Boolean = false, val content: @Composable () -> Unit)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app: Context = instrumentation.targetContext

    /** Папка, которую Gradle сам забирает с устройства после прогона. */
    private val output: File? = InstrumentationRegistry.getArguments()
        .getString("additionalTestOutputDir")
        ?.let { File(it, "screens").apply { mkdirs() } }

    private var shown by mutableStateOf<Shot?>(null)
    private val now = System.currentTimeMillis()

    @Before
    fun speakRussian() = setLanguage("ru")

    @After
    fun restoreLanguage() = setLanguage("")

    private fun setLanguage(tag: String) {
        app.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
    }

    @Test
    fun everySubScreenOpens() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // Первый кадр активности ждёт сохранённую тему — до неё подменять экран нельзя.
            Thread.sleep(START_MS)
            scenario.onActivity { activity ->
                activity.setContent {
                    shown?.let { shot ->
                        key(shot.name) {
                            OmnixTheme(if (shot.light) OmnixAppearance.Light else OmnixAppearance.Dark) {
                                OmnixSheetHost(Modifier.fillMaxSize()) {
                                    Surface(Modifier.fillMaxSize(), color = OmnixTheme.colors.background) { shot.content() }
                                }
                            }
                        }
                    }
                }
            }
            shots().forEach { shot ->
                scenario.onActivity { shown = shot }
                Thread.sleep(SETTLE_MS)
                val top = capture()
                save(shot.name, top)
                var previous = top
                for (page in 2..MAX_PAGES) {
                    swipeUp()
                    val next = capture()
                    if (next.sameAs(previous)) break
                    save("${shot.name}_$page", next)
                    previous = next
                }
                assertEquals("${shot.name}: приложение закрылось", Lifecycle.State.RESUMED, scenario.state)
            }
        }
    }

    private fun capture(): Bitmap {
        val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "Снимок экрана не получился" }
        // Аппаратный снимок не сравнить попиксельно; часы в строке состояния сравнению мешают.
        val copy = shot.copy(Bitmap.Config.ARGB_8888, false)
        return Bitmap.createBitmap(copy, 0, STATUS_BAR_PX, copy.width, copy.height - STATUS_BAR_PX)
    }

    private fun save(name: String, bitmap: Bitmap) {
        val dir = output ?: return
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun swipeUp() {
        instrumentation.uiAutomation.executeShellCommand("input swipe 1040 1450 1040 350 600").close()
        Thread.sleep(SWIPE_MS)
    }

    private fun section(key: String): @Composable () -> Unit = {
        SettingsSectionRoute(section = key, modifier = Modifier.systemBarsPadding(), onBack = {})
    }

    private fun shots(): List<Shot> = listOf(
        Shot("01_me") { MeRoute(onOpen = {}, modifier = Modifier.systemBarsPadding()) },
        Shot("01_me_light", light = true) { MeRoute(onOpen = {}, modifier = Modifier.systemBarsPadding()) },
        Shot("02_voice", content = section(SECTION_VOICE)),
        Shot("02_voice_light", light = true, content = section(SECTION_VOICE)),
        Shot("03_answer_style", content = section(SECTION_ANSWER_STYLE)),
        Shot("04_appearance", content = section(SECTION_APPEARANCE)),
        Shot("05_language", content = section(SECTION_LANGUAGE)),
        Shot("06_offline", content = section(SECTION_OFFLINE_SPEECH)),
        Shot("07_wake_training", content = section(SECTION_WAKE_TRAINING)),
        Shot("08_accessibility", content = section(SECTION_ACCESSIBILITY_WIZARD)),
        Shot("09_computer", content = section(SECTION_COMPUTER)),
        Shot("09_station", content = section(SECTION_STATION)),
        Shot("09_station_light", light = true, content = section(SECTION_STATION)),
        Shot("09_road", content = section(SECTION_ROAD)),
        Shot("09_road_through") { Road(RoadStatus.THROUGH, ownLink = true) },
        Shot("09_road_closed") { Road(RoadStatus.CLOSED) },
        Shot("09_road_closed_light", light = true) { Road(RoadStatus.CLOSED) },
        Shot("09_road_link") {
            Road(RoadStatus.CLOSED)
            RoadLinkSheet(RoadUiState(ownLink = true), onSave = {}, onForget = {}, onDismiss = {})
        },
        Shot("10_diagnostics", content = section(SECTION_DIAGNOSTICS)),
        Shot("11_advanced", content = section(SECTION_ADVANCED)),
        Shot("12_about", content = section(SECTION_ABOUT)),
        Shot("13_profile") { Profile() },
        Shot("14_tariffs") { Tariffs() },
        Shot("14_tariffs_waiting") { Tariffs(waiting = true) },
        Shot("14_tariffs_light", light = true) { Tariffs() },
        Shot("15_privacy") {
            PrivacyScreen(
                modifier = Modifier.systemBarsPadding(),
                onBack = {},
                onDelete = {},
                memory = { PrivacyMemorySection() }
            )
        },
        Shot("16_confirmations") { ConfirmationsScreen(modifier = Modifier.systemBarsPadding(), onBack = {}) },
        Shot("17_memory") { MemoryScreen(state = memory(), modifier = Modifier.systemBarsPadding(), onBack = {}) },
        Shot("18_memory_empty") { MemoryScreen(state = MemoryUiState(), modifier = Modifier.systemBarsPadding(), onBack = {}) },
        Shot("19_copy") { Copy(MemoryCopyState(phoneAt = now, cloudChosen = true, cloudAt = now, codeSaved = true)) },
        Shot("20_copy_first") { Copy(MemoryCopyState()) },
        Shot("20_copy_key") { Copy(MemoryCopyState(phoneAt = now), CopyScreenState(code = "ABCD-EFGH-JKLM-NPQR")) },
        Shot("20_copy_google", light = true) { Copy(MemoryCopyState(phoneAt = now, codeSaved = true)) },
        Shot("21_devices") { Devices(ClipState.Connected("OMNIX", ClipCapability.Available(82), isSingleEarbud = false)) },
        Shot("22_devices_off") { Devices(ClipState.Disconnected()) },
        Shot("23_reminders") { Reminders() },
        Shot("24_scenarios") { AutomationsScreen(modifier = Modifier.systemBarsPadding(), onBack = {}, onDescribe = {}) },
        Shot("24_scenarios_light", light = true) {
            AutomationsScreen(modifier = Modifier.systemBarsPadding(), onBack = {}, onDescribe = {})
        },
        Shot("24_scenario_open") { ScenarioSheet(scenario(), onTest = {}, onDelete = {}, onDismiss = {}) },
        Shot("24_scenario_new") { NewScenarioSheet(onCreate = { _, _ -> }, onDismiss = {}) },
        Shot("25_translator") { Translator(ConversationState()) },
        Shot("25_translator_light", light = true) { Translator(ConversationState(theirLanguage = "en", mic = LiveMicMode.BOTH)) },
        Shot("25_translator_offline_pick") {
            Translator(ConversationState(offline = true, offlineGap = OfflineGap.PICK_LANGUAGE))
        },
        Shot("25_translator_offline_download") {
            Translator(ConversationState(theirLanguage = "en", offline = true, offlineGap = OfflineGap.DOWNLOAD))
        },
        Shot("25_translator_offline_never") {
            Translator(
                ConversationState(theirLanguage = "uz", offline = true, offlineGap = OfflineGap.ONLINE_ONLY, onlineOnly = listOf("uz"))
            )
        },
        Shot("25_translator_text_only") {
            Translator(ConversationState(myLanguage = "en", theirLanguage = "ru", offline = true, textOnly = true))
        },
        Shot("25_translator_no_earbuds") {
            Translator(ConversationState(theirLanguage = "en", mic = LiveMicMode.EARBUD, micNotice = MicNotice.NO_HEADSET))
        },
        Shot("26_translator_talk") { Translator(talk()) },
        Shot("26_translator_talk_light", light = true) { Translator(talk()) },
        Shot("27_gate_connect") { Gate(EarbudsGateUiState(EarbudsGateStep.CONNECT)) },
        Shot("27_gate_connect_light", light = true) { Gate(EarbudsGateUiState(EarbudsGateStep.CONNECT)) },
        Shot("28_gate_bind") { Gate(EarbudsGateUiState(EarbudsGateStep.BIND)) },
        Shot("29_gate_foreign") { Gate(EarbudsGateUiState(EarbudsGateStep.NOT_OMNIX, isOperator = true)) },
        Shot("30_activation") { ActivationScreen(onActivationSuccess = {}) },
        Shot("31_chat_menu") { ChatMenu(MessageRole.ASSISTANT) },
        Shot("32_chat_menu_mine_light", light = true) { ChatMenu(MessageRole.USER) },
        Shot("33_reminder_card") {
            // В ленте чата высота карточки по содержимому, а не во весь экран.
            Column(Modifier.systemBarsPadding().padding(16.dp)) {
                ReminderCard(
                    reminder = ReminderEntity(id = 1, text = "Позвонить в аптеку", triggerAt = now + HOUR_MS),
                    onEdit = { _, _ -> },
                    onCancel = {}
                )
            }
        },
        Shot("33_reserve") { ModelSheet(AiReserve(64, ResetWait(QuotaResetUnit.HOURS, 3), strong = true)) },
        Shot("33_reserve_light", light = true) { ModelSheet(AiReserve(24, ResetWait(QuotaResetUnit.HOURS, 5), strong = false)) },
        Shot("33_reserve_empty") { ModelSheet(AiReserve(0, ResetWait(QuotaResetUnit.HOURS, 21), strong = false)) },
        Shot("33_reserve_note") { LocalChat(reserveNotes()) },
        Shot("34_mail") { MailConnectDialog(MailUiState(), onConnect = { _, _, _ -> }, onDisconnect = {}, onDismiss = {}) },
        Shot("35_permission") { PermissionSettingsDialog(accessLabel = "Микрофон", onOpenSettings = {}, onDismiss = {}) },
        Shot("36_offline_pack") { OfflinePackDialog(totalSizeMb = 886, onDownloadAny = {}, onDownloadWifi = {}, onLater = {}) },
        Shot("37_messages") {
            MessagesScreen(
                state = MessagesUiState(access = true, messengers = "Telegram, WhatsApp", mailEmail = "mergen@example.com"),
                modifier = Modifier.systemBarsPadding(),
                onBack = {}
            )
        },
        Shot("37_messages_light", light = true) {
            MessagesScreen(MessagesUiState(access = true, messengers = "Telegram"), Modifier.systemBarsPadding(), onBack = {})
        },
        Shot("38_messages_off") {
            MessagesScreen(MessagesUiState(messengers = "Telegram", restrictedHint = true), Modifier.systemBarsPadding(), onBack = {})
        },
        Shot("39_permissions") {
            PermissionsScreen(AccessItem.entries.filter { it.needed }.toSet(), Modifier.systemBarsPadding(), onBack = {})
        },
        Shot("40_permissions_missing_light", light = true) {
            PermissionsScreen(setOf(AccessItem.MICROPHONE), Modifier.systemBarsPadding(), onBack = {})
        },
        Shot("41_home") { Home() },
        Shot("42_home_message") { Home(HomeNotice("Уже пользовались OMNIX? Верните память из копии.", "Вернуть", onAction = {}, onDismiss = {})) },
        Shot("43_capsule") { Capsules() },
        Shot("43_capsule_light", light = true) { Capsules() },
        Shot("44_attach") { Attach() },
        Shot("44_attach_light", light = true) { Attach() },
        Shot("44_attach_large_font") {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) { Attach() }
        },
        Shot("45_chat_local_refusal") { LocalChat(localRefusal()) },
        Shot("45_chat_local_refusal_light", light = true) { LocalChat(localRefusal()) },
        Shot("46_chat_live_answer") { LocalChat(liveAnswer()) },
        Shot("46_chat_live_answer_light", light = true) { LocalChat(liveAnswer()) }
    )

    /** Капсула поверх приложений во всех видах; само окно рисует служба, здесь — его содержимое. */
    @Composable
    private fun Capsules() {
        Column(Modifier.systemBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf(
                CapsuleState(MarkMode.LISTEN, CapsuleText.Listening),
                CapsuleState(MarkMode.LISTEN, CapsuleText.Words("открой ютуб найди смешных котов и включи первое видео")),
                CapsuleState(MarkMode.THINK, CapsuleText.Thinking),
                CapsuleState(MarkMode.THINK, CapsuleText.Step(ScreenRunStep(1, 2, ScreenStep.Open("YouTube", "смешные коты")))),
                CapsuleState(MarkMode.THINK, CapsuleText.Step(ScreenRunStep(2, 2, ScreenStep.Pick(1)))),
                CapsuleState(MarkMode.SPEAK, CapsuleText.Words("Завтра в Ашхабаде до двенадцати градусов тепла, без дождя.")),
                CapsuleState(MarkMode.LISTEN, CapsuleText.Words("Нажать «Отправить»? Подтвердите."), asksPermission = true)
            ).forEach { Capsule(it, level = { 0.4f }, onStop = {}, onConfirm = {}, onCancel = {}) }
        }
    }

    /** Главная с местом под нижние вкладки: плитки обязаны поместиться целиком и рядом с карточкой. */
    @Composable
    private fun Home(notice: HomeNotice? = null) {
        HomeScreen(state = OmnixUiState(), modifier = Modifier.systemBarsPadding().padding(bottom = 80.dp), notice = notice)
    }

    @Composable
    private fun Profile() {
        ProfileScreen(
            userName = "Мерген",
            license = ProfileLicense.ACTIVE,
            expiryText = "24 января 2027 г.",
            planId = "pro",
            onSaveName = {},
            modifier = Modifier.systemBarsPadding(),
            onBack = {}
        )
    }

    @Composable
    private fun Road(status: RoadStatus, ownLink: Boolean = false) = RoadScreen(
        state = RoadUiState(status = status, hasLink = ownLink, ownLink = ownLink, canUseLinks = true),
        modifier = Modifier.systemBarsPadding(),
        onBack = {}
    )

    /** [waiting] — заявка уже ждёт оплаты. */
    @Composable
    private fun Tariffs(waiting: Boolean = false) {
        TariffsScreen(
            state = TariffsUiState(
                loading = false,
                currentPlanId = "free",
                catalog = TariffsCatalog(
                    plans = listOf(
                        TariffPlan("free", "OMNIX Free", 0, "TMT", 30),
                        TariffPlan(
                            "pro", "OMNIX Pro", 5_000, "TMT", 30,
                            PlanEntitlements(
                                dailyBaseAi = 150, dailyVoiceAi = 150, dailyWebSearch = 30, maxAutomations = Int.MAX_VALUE,
                                uiControl = true, dailyProAi = 15, monthlyProAi = 150, aboutAnswersPerDay = 20, aboutStrongPerDay = 2
                            )
                        ),
                        TariffPlan(
                            "omnix", "OMNIX", 49_900, "TMT", 30,
                            PlanEntitlements(
                                dailyBaseAi = 300, dailyWebSearch = 100, maxAutomations = 50, screenReading = true, uiControl = true,
                                dailyProAi = 40, monthlyProAi = 400, aboutAnswersPerDay = 40, aboutStrongPerDay = 5
                            )
                        )
                    ),
                    contacts = listOf(PaymentContact("PHONE", "+993 00 000000", "Касса")),
                    orders = if (waiting) {
                        listOf(ManualOrder("1", "A-1042", "pro", ManualOrderStatus.PENDING, 5_000, "TMT", "2026-12-31T12:00:00Z"))
                    } else {
                        emptyList()
                    }
                )
            ),
            onRequest = {},
            onRefresh = {},
            modifier = Modifier.systemBarsPadding(),
            onBack = {}
        )
    }

    private fun memory() = MemoryUiState(
        activeCount = 4,
        historyCount = 1,
        categories = mapOf(FactCategory.LOCATION to 1, FactCategory.PREFERENCE to 2, FactCategory.HEALTH to 1),
        lastUpdatedAt = now,
        approxBytes = 48_000,
        facts = listOf(
            fact(1, "Живёт в Ашхабаде", FactCategory.LOCATION),
            fact(2, "Любит зелёный чай без сахара", FactCategory.PREFERENCE),
            fact(3, "По утрам слушает новости", FactCategory.PREFERENCE),
            fact(4, "Аллергия на пенициллин", FactCategory.HEALTH, phoneOnly = true)
        )
    )

    private fun fact(id: Long, text: String, category: FactCategory, phoneOnly: Boolean = false) =
        MemoryFactUi(id, text, category, FactStatus.ACTIVE, phoneOnly, now - id * HOUR_MS)

    @Composable
    private fun Copy(state: MemoryCopyState, screen: CopyScreenState = CopyScreenState()) {
        MemoryCopyScreen(state = state, screen = screen, modifier = Modifier.systemBarsPadding(), onBack = {})
    }

    @Composable
    private fun Devices(clip: ClipState) {
        DevicesScreen(
            clip = clip,
            modifier = Modifier.systemBarsPadding(),
            onBack = {},
            pairsSection = { MyEarbudsSection() }
        )
    }

    @Composable
    private fun Reminders() {
        val viewModel: RemindersViewModel = hiltViewModel()
        LaunchedEffect(Unit) {
            viewModel.save(null, "Позвонить в аптеку", now + HOUR_MS)
            viewModel.save(null, "Забрать документы", now + TimeUnit.DAYS.toMillis(2))
        }
        RemindersScreen(modifier = Modifier.systemBarsPadding(), onBack = {}, viewModel = viewModel)
    }

    private fun scenario() = AutomationUiModel(
        ruleId = "user_1",
        labels = RuleLabels(
            trigger = AutomationTriggerLabel.HEADPHONES_CONNECTED,
            triggerParam = null,
            hours = "06:00–12:00",
            actions = listOf(LabeledAction(AutomationActionLabel.PLAY), LabeledAction(AutomationActionLabel.VOLUME, "50"))
        ),
        lastTriggeredAt = now,
        triggerCount = 3,
        isEnabled = true
    )

    @Composable
    private fun Translator(state: ConversationState) {
        TranslatorScreen(
            state = state,
            outputToPhone = false,
            languages = TranslationLanguages.SUPPORTED,
            modifier = Modifier.systemBarsPadding()
        )
    }

    private fun talk() = ConversationState(
        running = true,
        hearing = true,
        theirLanguage = "en",
        lines = listOf(
            ConversationLine(1, Speaker.THEM, "Good morning! How can I help you?", "Доброе утро! Чем могу помочь?", "en", "ru"),
            ConversationLine(2, Speaker.THEM, "The train leaves at nine.", "Поезд отправляется в девять.", "en", "ru")
        )
    )

    @Composable
    private fun Gate(state: EarbudsGateUiState) {
        EarbudsGateScreen(state = state, onBind = {}, onOperatorContinue = {})
    }

    @Composable
    private fun Attach() {
        ChatAttachSheet(onDismiss = {}, onTakePhoto = {}, onPickPhoto = {}, onPickFile = {})
    }

    /** «Локально» не выполняет просьбу: вместо «Повторить» — «Включить «Авто»». */
    @Composable
    private fun localRefusal() = ChatUiState(
        messages = listOf(
            Message(id = 1, role = MessageRole.USER, text = "закажи пиццу", timestamp = now),
            Message(id = 2, role = MessageRole.ERROR, text = stringResource(R.string.api_err_on_device_declined), timestamp = now)
        )
    )

    /** Запас ответов подходит к концу, потом заканчивается: строка под ответом. */
    private fun reserveNotes() = ChatUiState(
        messages = listOf(
            Message(id = 1, role = MessageRole.USER, text = "сравни две квартиры", timestamp = now),
            Message(id = 2, role = MessageRole.ASSISTANT, text = "Вторая выгоднее: она дешевле на 12 % и ближе к школе.", timestamp = now),
            Message(id = 3, role = MessageRole.USER, text = "а какая тише?", timestamp = now),
            Message(id = 4, role = MessageRole.ASSISTANT, text = "Первая: окна выходят во двор.", timestamp = now)
        ),
        cloudMessageIds = setOf(2, 4),
        answeredTiers = mapOf(2L to AiTier.PRO, 4L to AiTier.FLASH),
        reserveNotes = mapOf(
            2L to ReserveNote(16, ResetWait(QuotaResetUnit.HOURS, 4)),
            4L to ReserveNote(0, ResetWait(QuotaResetUnit.HOURS, 4))
        )
    )

    /** Кто отвечает и сколько осталось. */
    @Composable
    private fun ModelSheet(reserve: AiReserve) {
        val unused = QuotaLine(limit = 0, remaining = null)
        ChatModelSheet(
            state = ChatModelPickerState(
                choice = AiModelChoice.AUTO,
                applying = null,
                failure = null,
                proAvailable = true,
                remaining = AiQuotaRemaining(unused, unused, unused, unused, reserve),
                localModelState = LocalModelState.Ready("", loadTimeMs = 0)
            ),
            onSelect = {},
            onOpenTariffs = {},
            onDismiss = {}
        )
    }

    /** Модель на телефоне ещё пишет: видно начало ответа вместо точек. */
    private fun liveAnswer() = ChatUiState(
        messages = listOf(Message(id = 1, role = MessageRole.USER, text = "посоветуй, чем заняться вечером", timestamp = now)),
        isSending = true,
        liveAnswer = "Прогуляйтесь у воды, пока не стемнело."
    )

    @Composable
    private fun LocalChat(state: ChatUiState) {
        OmnixChatScreen(
            state = state,
            isOnline = true,
            onInputChange = {},
            onSend = {},
            onConfirm = {},
            onCancel = {},
            onNewChat = {},
            onOpenHistory = {},
            onCloseHistory = {},
            onOpenConversation = {},
            onDeleteConversation = {},
            onAllowCloud = {},
            onKeepLocal = {},
            modelPicker = ChatModelPickerState(
                choice = AiModelChoice.ON_DEVICE,
                applying = null,
                failure = null,
                proAvailable = false,
                remaining = QuotaLine(limit = 0, remaining = null).let { AiQuotaRemaining(it, it, it, it) },
                localModelState = LocalModelState.Ready("", loadTimeMs = 0)
            ),
            onResend = { _, _ -> }
        )
    }

    @Composable
    private fun ChatMenu(role: MessageRole) {
        ChatMessageMenu(
            message = Message(id = 1, role = role, text = "Завтра в Ашхабаде ясно, днём до +9. Подробнее: https://example.com", timestamp = now),
            callbacks = ChatMessageCallbacks(onEdit = {}, onSendAgain = null, onDelete = {}),
            onDismiss = {}
        )
    }

    private companion object {
        const val START_MS = 6_000L
        const val SETTLE_MS = 1_500L
        const val SWIPE_MS = 1_300L
        const val MAX_PAGES = 4
        const val STATUS_BAR_PX = 66
        const val HOUR_MS = 3_600_000L
    }
}
