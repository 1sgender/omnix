package com.omnix.assistant.presentation.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.BuildConfig
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixAccessibilityLineIcon
import com.omnix.assistant.presentation.components.OmnixAlarmLineIcon
import com.omnix.assistant.presentation.components.OmnixAppearanceLineIcon
import com.omnix.assistant.presentation.components.OmnixBoltLineIcon
import com.omnix.assistant.presentation.components.OmnixComputerLineIcon
import com.omnix.assistant.presentation.components.OmnixFolderLineIcon
import com.omnix.assistant.presentation.components.OmnixHeadphonesLineIcon
import com.omnix.assistant.presentation.components.OmnixKeyLineIcon
import com.omnix.assistant.presentation.components.OmnixLanguageLineIcon
import com.omnix.assistant.presentation.components.OmnixMemoryLineIcon
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixShieldLineIcon
import com.omnix.assistant.presentation.components.OmnixSparkLineIcon
import com.omnix.assistant.presentation.components.OmnixTranslatorLineIcon
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
import com.omnix.assistant.presentation.design.OmnixAppearance
import com.omnix.assistant.presentation.navigation.OmnixDestination

/**
 * Feeds [MeScreen]. Two groups, each a different kind of thing:
 *
 *  - **Features** — what OMNIX does: the translator, automations, memory
 *    and privacy.
 *  - **Settings** — how it behaves: voice and the wake word, the AI model,
 *    appearance, language, notifications.
 *
 * The headphones live in their own tab and are not repeated here. Support
 * pages are behind the version at the bottom (tap — About, long press —
 * Diagnostics). Values are real: the automation count, the plan, the
 * appearance in use. The AI model is picked in the chat, not here.
 */
@Composable
fun MeRoute(
    onOpen: (OmnixDestination) -> Unit,
    modifier: Modifier = Modifier,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    appearanceViewModel: AppearanceViewModel = hiltViewModel(),
    aiModelViewModel: AiModelViewModel = hiltViewModel()
) {
    val settings by settingsViewModel.uiState.collectAsStateWithLifecycle()
    val appearance by appearanceViewModel.uiState.collectAsStateWithLifecycle()
    val isAdmin = aiModelViewModel.admin.collectAsStateWithLifecycle().value.isAdmin

    val license = settings.licenseInfo?.takeIf { it.isActivated && !it.isExpired }
    val appearanceValue = stringResource(
        when (appearance.appearance) {
            OmnixAppearance.System -> R.string.omnix_appearance_system
            OmnixAppearance.Dark -> R.string.omnix_appearance_dark
            OmnixAppearance.Light -> R.string.omnix_appearance_light
        }
    )

    MeScreen(
        userName = settings.userName,
        licenseActive = license != null,
        plan = license?.planId.orEmpty(),
        versionName = BuildConfig.VERSION_NAME,
        groups = listOf(
            MeGroup(
                title = stringResource(R.string.omnix_me_section_features),
                rows = listOf(
                    MeRow(
                        icon = OmnixTranslatorLineIcon,
                        label = stringResource(R.string.omnix_translator_title),
                        value = "",
                        destination = OmnixDestination.Translator
                    ),
                    // Напоминания: плитка на «Главной» видна только при
                    // выключенном OMNIX, поэтому вход есть и здесь.
                    MeRow(
                        icon = OmnixAlarmLineIcon,
                        label = stringResource(R.string.omnix_home_card_reminders),
                        value = "",
                        destination = OmnixDestination.Reminders
                    ),
                    MeRow(
                        icon = OmnixBoltLineIcon,
                        label = stringResource(R.string.omnix_home_card_automations),
                        value = settings.automations.size.takeIf { it > 0 }?.toString().orEmpty(),
                        destination = OmnixDestination.Automations
                    ),
                    // Команды компьютеру и задания Claude Code на нём.
                    sectionRow(OmnixComputerLineIcon, R.string.omnix_pc_title, SECTION_COMPUTER)
                )
            ),
            MeGroup(
                title = stringResource(R.string.omnix_me_section_voice),
                rows = listOf(
                    // Наушники — строкой здесь, а не вкладкой (решение владельца
                    // 2026-10-21: три вкладки); их статус виден и на «Главной».
                    MeRow(
                        icon = OmnixHeadphonesLineIcon,
                        label = stringResource(R.string.omnix_nav_headphones),
                        value = "",
                        destination = OmnixDestination.Devices
                    ),
                    // «Голос»: прослушивание, «Омни», чувствительность, работа в фоне, скорость речи.
                    sectionRow(OmnixVoiceLineIcon, R.string.omnix_voice_title, SECTION_VOICE),
                    // «Омни» учится узнавать голос хозяина: тренировка, проверка фона, выгрузка записей.
                    sectionRow(OmnixMicLineIcon, R.string.omnix_wake_training_title, SECTION_WAKE_TRAINING),
                    // Модели речи, которые работают без интернета.
                    sectionRow(OmnixOnDeviceLineIcon, R.string.omnix_offline_title, SECTION_OFFLINE_SPEECH)
                )
            ),
            // «Память» и «Дополнительно» (токен доступа) — только для админа (владельца).
            MeGroup(
                title = stringResource(R.string.omnix_me_section_data),
                rows = listOfNotNull(
                    MeRow(
                        icon = OmnixMemoryLineIcon,
                        label = stringResource(R.string.omnix_me_row_memory),
                        value = "",
                        destination = OmnixDestination.Memory
                    ).takeIf { isAdmin },
                    sectionRow(OmnixFolderLineIcon, R.string.omnix_copy_title, SECTION_MEMORY_COPY),
                    MeRow(
                        icon = OmnixShieldLineIcon,
                        label = stringResource(R.string.omnix_privacy_title),
                        value = "",
                        destination = OmnixDestination.Privacy
                    )
                )
            ),
            MeGroup(
                title = stringResource(R.string.omnix_me_section_settings),
                rows = listOfNotNull(
                    // Модель выбирается в чате; здесь — характер ответов,
                    // модель на телефоне и остаток по тарифу.
                    sectionRow(OmnixSparkLineIcon, R.string.omnix_ai_title, SECTION_AI),
                    sectionRow(OmnixAppearanceLineIcon, R.string.omnix_settings_appearance, SECTION_APPEARANCE, appearanceValue),
                    sectionRow(
                        OmnixLanguageLineIcon,
                        R.string.omnix_me_row_language,
                        SECTION_LANGUAGE,
                        com.omnix.assistant.core.locale.AppLanguage.current().nativeName
                    ),
                    // Необязательная служба специальных возможностей: мастер включения.
                    sectionRow(OmnixAccessibilityLineIcon, R.string.omnix_a11y_title, SECTION_ACCESSIBILITY_WIZARD),
                    sectionRow(OmnixKeyLineIcon, R.string.omnix_advanced_title, SECTION_ADVANCED).takeIf { isAdmin }
                )
            )
        ),
        modifier = modifier,
        onOpen = onOpen,
        onVersionTap = { onOpen(OmnixDestination.SettingsSection(SECTION_ABOUT)) },
        onVersionLongPress = { onOpen(OmnixDestination.SettingsSection(SECTION_DIAGNOSTICS)) }
    )
}

@Composable
private fun sectionRow(icon: ImageVector, @StringRes label: Int, section: String, value: String = "") =
    MeRow(icon = icon, label = stringResource(label), value = value, destination = OmnixDestination.SettingsSection(section))
