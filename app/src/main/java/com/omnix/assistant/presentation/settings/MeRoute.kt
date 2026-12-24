package com.omnix.assistant.presentation.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.BuildConfig
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixAlarmLineIcon
import com.omnix.assistant.presentation.components.OmnixAppearanceLineIcon
import com.omnix.assistant.presentation.components.OmnixBoltLineIcon
import com.omnix.assistant.presentation.components.OmnixComputerLineIcon
import com.omnix.assistant.presentation.components.OmnixGlobeLineIcon
import com.omnix.assistant.presentation.components.OmnixHeadphonesLineIcon
import com.omnix.assistant.presentation.components.OmnixLockLineIcon
import com.omnix.assistant.presentation.components.OmnixMemoryLineIcon
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixPersonLineIcon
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
                    // Память — только для админа (владельца).
                ) + (if (isAdmin) listOf(
                    MeRow(
                        icon = OmnixMemoryLineIcon,
                        label = stringResource(R.string.omnix_me_row_memory),
                        value = "",
                        destination = OmnixDestination.Memory
                    )
                ) else emptyList()) + listOf(
                    // Приватность снова своей строкой: в v344 «Память» вела в неё,
                    // и память терялась среди политик звонков.
                    MeRow(
                        icon = OmnixLockLineIcon,
                        label = stringResource(R.string.omnix_privacy_title),
                        value = "",
                        destination = OmnixDestination.Privacy
                    ),
                    MeRow(
                        icon = OmnixMemoryLineIcon,
                        label = stringResource(R.string.omnix_copy_title),
                        value = "",
                        destination = OmnixDestination.SettingsSection(SECTION_MEMORY_COPY)
                    )
                )
            ),
            MeGroup(
                title = stringResource(R.string.omnix_me_section_settings),
                rows = listOf(
                    // Наушники — строкой здесь, а не вкладкой (решение владельца
                    // 2026-10-21: три вкладки); их статус виден и на «Главной».
                    MeRow(
                        icon = OmnixHeadphonesLineIcon,
                        label = stringResource(R.string.omnix_nav_headphones),
                        value = "",
                        destination = OmnixDestination.Devices
                    ),
                    // Команды компьютеру и задания Claude Code на нём.
                    MeRow(
                        icon = OmnixComputerLineIcon,
                        label = stringResource(R.string.omnix_pc_title),
                        value = "",
                        destination = OmnixDestination.SettingsSection(SECTION_COMPUTER)
                    ),
                    // «Голос»: прослушивание, «Омни», только с наушниками,
                    // чувствительность, работа в фоне, скорость речи.
                    MeRow(
                        icon = OmnixVoiceLineIcon,
                        label = stringResource(R.string.omnix_voice_title),
                        value = "",
                        destination = OmnixDestination.SettingsSection(SECTION_VOICE)
                    ),
                    // Модель выбирается в чате; здесь — характер ответов,
                    // модель на телефоне и остаток по тарифу.
                    MeRow(
                        icon = OmnixSparkLineIcon,
                        label = stringResource(R.string.omnix_ai_title),
                        value = "",
                        destination = OmnixDestination.SettingsSection(SECTION_AI)
                    ),
                    MeRow(
                        icon = OmnixAppearanceLineIcon,
                        label = stringResource(R.string.omnix_settings_appearance),
                        value = appearanceValue,
                        destination = OmnixDestination.SettingsSection(SECTION_APPEARANCE)
                    ),
                    MeRow(
                        icon = OmnixGlobeLineIcon,
                        label = stringResource(R.string.omnix_me_row_language),
                        value = com.omnix.assistant.core.locale.AppLanguage.current().nativeName,
                        destination = OmnixDestination.SettingsSection(SECTION_LANGUAGE)
                    ),
                    // Офлайн-голос: модели речи, которые работают без интернета.
                    MeRow(
                        icon = OmnixOnDeviceLineIcon,
                        label = stringResource(R.string.omnix_offline_title),
                        value = "",
                        destination = OmnixDestination.SettingsSection(SECTION_OFFLINE_SPEECH)
                    ),
                    // «Омни» учится узнавать голос хозяина: тренировка, проверка фона, выгрузка записей.
                    MeRow(
                        icon = OmnixMicLineIcon,
                        label = stringResource(R.string.omnix_wake_training_title),
                        value = "",
                        destination = OmnixDestination.SettingsSection(SECTION_WAKE_TRAINING)
                    ),
                    // Необязательная служба специальных возможностей: мастер включения.
                    MeRow(
                        icon = OmnixPersonLineIcon,
                        label = stringResource(R.string.omnix_a11y_title),
                        value = "",
                        destination = OmnixDestination.SettingsSection(SECTION_ACCESSIBILITY_WIZARD)
                    )
                    // «Дополнительно» (токен доступа, служба спецвозможностей) —
                    // только для админа, как и «Память».
                ) + (if (isAdmin) listOf(
                    MeRow(
                        icon = OmnixLockLineIcon,
                        label = stringResource(R.string.omnix_advanced_title),
                        value = "",
                        destination = OmnixDestination.SettingsSection(SECTION_ADVANCED)
                    )
                ) else emptyList())
            )
        ),
        modifier = modifier,
        onOpen = onOpen,
        onVersionTap = { onOpen(OmnixDestination.SettingsSection(SECTION_ABOUT)) },
        onVersionLongPress = { onOpen(OmnixDestination.SettingsSection(SECTION_DIAGNOSTICS)) }
    )
}
