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
import com.omnix.assistant.core.locale.AppLanguage
import com.omnix.assistant.presentation.components.OmnixAlarmLineIcon
import com.omnix.assistant.presentation.components.OmnixAppearanceLineIcon
import com.omnix.assistant.presentation.components.OmnixBoltLineIcon
import com.omnix.assistant.presentation.components.OmnixCheckLineIcon
import com.omnix.assistant.presentation.components.OmnixComputerLineIcon
import com.omnix.assistant.presentation.components.OmnixFolderLineIcon
import com.omnix.assistant.presentation.components.OmnixHeadphonesLineIcon
import com.omnix.assistant.presentation.components.OmnixInfoLineIcon
import com.omnix.assistant.presentation.components.OmnixKeyLineIcon
import com.omnix.assistant.presentation.components.OmnixLanguageLineIcon
import com.omnix.assistant.presentation.components.OmnixLockLineIcon
import com.omnix.assistant.presentation.components.OmnixMailLineIcon
import com.omnix.assistant.presentation.components.OmnixMemoryLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixShieldLineIcon
import com.omnix.assistant.presentation.components.OmnixSparkLineIcon
import com.omnix.assistant.presentation.components.OmnixTranslatorLineIcon
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
import com.omnix.assistant.presentation.design.OmnixAppearance
import com.omnix.assistant.presentation.navigation.OmnixDestination

/**
 * Список «Я»: каждая группа отвечает на один вопрос.
 *
 *  - **Возможности** — что OMNIX делает: переводит, напоминает, читает сообщения, управляет компьютером.
 *  - **Голос и наушники** — как с ним говорить.
 *  - **ИИ и память** — как он отвечает и что помнит.
 *  - **Доступ и приватность** — что ему разрешено и куда уходят данные.
 *  - **Приложение** — вид, язык, версия.
 *
 * Модель выбирается в чате. «Память» и «Для администратора» видит только админ.
 */
@Composable
fun MeRoute(
    onOpen: (OmnixDestination) -> Unit,
    modifier: Modifier = Modifier,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    appearanceViewModel: AppearanceViewModel = hiltViewModel(),
    aiModelViewModel: AiModelViewModel = hiltViewModel(),
    copyViewModel: MemoryCopyViewModel = hiltViewModel()
) {
    val settings by settingsViewModel.uiState.collectAsStateWithLifecycle()
    val appearance by appearanceViewModel.uiState.collectAsStateWithLifecycle()
    val isAdmin = aiModelViewModel.admin.collectAsStateWithLifecycle().value.isAdmin
    val copy by copyViewModel.state.collectAsStateWithLifecycle()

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
        groups = listOf(
            MeGroup(
                title = stringResource(R.string.omnix_me_section_features),
                rows = listOf(
                    MeRow(OmnixTranslatorLineIcon, stringResource(R.string.omnix_translator_title), "", OmnixDestination.Translator),
                    // Плитка на «Главной» видна только при выключенном OMNIX, поэтому вход есть и здесь.
                    MeRow(OmnixAlarmLineIcon, stringResource(R.string.omnix_home_card_reminders), "", OmnixDestination.Reminders),
                    MeRow(
                        icon = OmnixBoltLineIcon,
                        label = stringResource(R.string.omnix_home_card_automations),
                        value = settings.automations.size.takeIf { it > 0 }?.toString().orEmpty(),
                        destination = OmnixDestination.Automations
                    ),
                    sectionRow(OmnixMailLineIcon, R.string.omnix_messages_title, SECTION_MESSAGES),
                    // Команды компьютеру и задания Claude Code на нём.
                    sectionRow(OmnixComputerLineIcon, R.string.omnix_pc_title, SECTION_COMPUTER)
                )
            ),
            MeGroup(
                title = stringResource(R.string.omnix_me_section_voice),
                rows = listOf(
                    // Строкой, а не вкладкой (решение владельца 2026-10-21: три вкладки).
                    MeRow(OmnixHeadphonesLineIcon, stringResource(R.string.omnix_nav_headphones), "", OmnixDestination.Devices),
                    sectionRow(OmnixVoiceLineIcon, R.string.omnix_voice_title, SECTION_VOICE)
                )
            ),
            MeGroup(
                title = stringResource(R.string.omnix_me_section_ai),
                rows = listOfNotNull(
                    sectionRow(OmnixSparkLineIcon, R.string.omnix_ai_title, SECTION_ANSWER_STYLE),
                    MeRow(OmnixMemoryLineIcon, stringResource(R.string.omnix_me_row_memory), "", OmnixDestination.Memory)
                        .takeIf { isAdmin },
                    sectionRow(
                        icon = OmnixFolderLineIcon,
                        label = R.string.omnix_copy_title,
                        section = SECTION_MEMORY_COPY,
                        // Без кода копию не открыть, поэтому строка просит его записать.
                        value = if (copy.askToSaveCode) stringResource(R.string.omnix_copy_me_code) else ""
                    ),
                    // Всё, что скачивается на телефон: ИИ, голоса, распознавание.
                    sectionRow(OmnixOnDeviceLineIcon, R.string.omnix_offline_title, SECTION_OFFLINE_SPEECH)
                )
            ),
            MeGroup(
                title = stringResource(R.string.omnix_me_section_access),
                rows = listOf(
                    sectionRow(OmnixLockLineIcon, R.string.omnix_privacy_permissions, SECTION_PERMISSIONS),
                    MeRow(OmnixCheckLineIcon, stringResource(R.string.omnix_privacy_confirmations), "", OmnixDestination.Confirmations),
                    MeRow(OmnixShieldLineIcon, stringResource(R.string.omnix_privacy_title), "", OmnixDestination.Privacy)
                )
            ),
            MeGroup(
                title = stringResource(R.string.omnix_me_section_settings),
                rows = listOfNotNull(
                    sectionRow(OmnixAppearanceLineIcon, R.string.omnix_settings_appearance, SECTION_APPEARANCE, appearanceValue),
                    sectionRow(OmnixLanguageLineIcon, R.string.omnix_me_row_language, SECTION_LANGUAGE, AppLanguage.current().nativeName),
                    sectionRow(OmnixInfoLineIcon, R.string.omnix_about_title, SECTION_ABOUT, BuildConfig.VERSION_NAME),
                    sectionRow(OmnixKeyLineIcon, R.string.omnix_advanced_title, SECTION_ADVANCED).takeIf { isAdmin }
                )
            )
        ),
        modifier = modifier,
        onOpen = onOpen
    )
}

@Composable
private fun sectionRow(icon: ImageVector, @StringRes label: Int, section: String, value: String = "") =
    MeRow(icon = icon, label = stringResource(label), value = value, destination = OmnixDestination.SettingsSection(section))
