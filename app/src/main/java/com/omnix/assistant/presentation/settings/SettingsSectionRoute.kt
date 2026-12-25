package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.omnix.assistant.BuildConfig
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixHairline
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixScreenHeader
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.navigation.OmnixDestination
import java.text.DateFormat
import java.util.Date
import java.util.Locale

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
    onOpen: (OmnixDestination) -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
    appearanceViewModel: AppearanceViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsState()
    val appearanceState by appearanceViewModel.uiState.collectAsState()
    val onOpenSection = { next: String -> onOpen(OmnixDestination.SettingsSection(next)) }

    when (section) {
        SECTION_MESSAGES -> MessagesRoute(modifier = modifier, onBack = onBack)

        SECTION_VOICE -> {
            val policyViewModel: PrivacyPolicyViewModel = hiltViewModel()
            val policy by policyViewModel.uiState.collectAsState()
            VoiceSettingsScreen(
                speechRate = state.speechRate,
                wakeWordEnabled = state.wakeWordEnabled,
                asksFirst = policy.asksFirst,
                modifier = modifier,
                onBack = onBack,
                onSpeechRateChange = viewModel::onSpeechRateChanged,
                onWakeWordEnabledChange = viewModel::onWakeWordEnabledChanged,
                onAsksFirstChange = policyViewModel::setAsksFirst
            )
        }

        SECTION_ANSWER_STYLE -> AnswerStyleScreen(
            style = state.systemPrompt,
            saved = state.isSavedSuccess,
            modifier = modifier,
            onBack = onBack,
            onStyleChange = viewModel::onSystemPromptChanged,
            onSave = viewModel::saveSystemPrompt
        )

        SECTION_PERMISSIONS -> PermissionsRoute(
            onOpenAccessibility = { onOpenSection(SECTION_ACCESSIBILITY_WIZARD) },
            modifier = modifier,
            onBack = onBack
        )

        SECTION_APPEARANCE -> AppearanceScreen(
            modifier = modifier,
            onBack = onBack,
            appearance = appearanceState.appearance,
            onAppearanceChange = appearanceViewModel::setAppearance
        )

        SECTION_ABOUT -> {
            val aboutViewModel: AboutViewModel = hiltViewModel()
            AboutScreen(
                versionName = BuildConfig.VERSION_NAME,
                modifier = modifier,
                onBack = onBack,
                onVersionLongPress = aboutViewModel::revealDevMetrics
            )
        }

        SECTION_LANGUAGE -> LanguageSettingsScreen(modifier = modifier, onBack = onBack)

        SECTION_MEMORY_COPY -> MemoryCopyRoute(modifier = modifier, onBack = onBack)

        SECTION_PROFILE -> {
            val info = state.licenseInfo
            val copies: MemoryCopyViewModel = hiltViewModel()
            val copy by copies.state.collectAsState()
            ProfileScreen(
                planId = info?.planId.orEmpty(),
                account = copy.account,
                onOpenTariffs = { onOpenSection(SECTION_TARIFFS) },
                onOpenCopy = { onOpenSection(SECTION_MEMORY_COPY) },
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
                onSaveName = viewModel::saveUserName
            )
        }

        SECTION_ADVANCED -> AdminScreen(
            settings = state,
            viewModel = viewModel,
            onOpen = onOpen,
            modifier = modifier,
            onBack = onBack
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
