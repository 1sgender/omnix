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
import com.omnix.assistant.presentation.components.OmnixAppearanceLineIcon
import com.omnix.assistant.presentation.components.OmnixComputerLineIcon
import com.omnix.assistant.presentation.components.OmnixFolderLineIcon
import com.omnix.assistant.presentation.components.OmnixHeadphonesLineIcon
import com.omnix.assistant.presentation.components.OmnixKeyLineIcon
import com.omnix.assistant.presentation.components.OmnixLanguageLineIcon
import com.omnix.assistant.presentation.components.OmnixLockLineIcon
import com.omnix.assistant.presentation.components.OmnixMailLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixShieldLineIcon
import com.omnix.assistant.presentation.components.OmnixSpeakerLineIcon
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
import com.omnix.assistant.presentation.components.OmnixWifiLineIcon
import com.omnix.assistant.presentation.design.OmnixAppearance
import com.omnix.assistant.presentation.navigation.OmnixDestination

/**
 * Список «Я». Строка здесь есть, только если это настоящий выбор человека или OMNIX сейчас что-то
 * от него нужно: сделанное пропадает само. Служебное — на странице администратора, а «Переводчик»,
 * «Напоминания» и «Протоколы» открываются плитками с «Главной» (решение владельца 25.12.2026).
 */
@Composable
fun MeRoute(
    onOpen: (OmnixDestination) -> Unit,
    modifier: Modifier = Modifier,
    settingsViewModel: SettingsViewModel = hiltViewModel(),
    appearanceViewModel: AppearanceViewModel = hiltViewModel(),
    aiModelViewModel: AiModelViewModel = hiltViewModel(),
    copyViewModel: MemoryCopyViewModel = hiltViewModel(),
    offlineViewModel: OfflineSpeechViewModel = hiltViewModel()
) {
    val settings by settingsViewModel.uiState.collectAsStateWithLifecycle()
    val appearance by appearanceViewModel.uiState.collectAsStateWithLifecycle()
    val admin by aiModelViewModel.admin.collectAsStateWithLifecycle()
    val copy by copyViewModel.state.collectAsStateWithLifecycle()
    val offlineReady by offlineViewModel.ready.collectAsStateWithLifecycle()
    val granted = rememberGrantedAccess()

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
            // Ждёт человека: сделал — строки больше нет.
            listOfNotNull(
                sectionRow(
                    icon = OmnixLockLineIcon,
                    label = R.string.omnix_privacy_permissions,
                    section = SECTION_PERMISSIONS,
                    value = if (AccessItem.entries.any { it.needed && it !in granted }) stringResource(R.string.omnix_voice_background_action) else ""
                ).takeIf { granted.size < AccessItem.entries.size },
                sectionRow(OmnixOnDeviceLineIcon, R.string.omnix_offline_title, SECTION_OFFLINE_SPEECH).takeIf { offlineReady == false },
                // Без ключа копию не открыть, поэтому строка просит его записать.
                sectionRow(OmnixFolderLineIcon, R.string.omnix_copy_title, SECTION_MEMORY_COPY, stringResource(R.string.omnix_copy_me_code))
                    .takeIf { copy.askToSaveCode }
            ),
            listOf(
                MeRow(OmnixHeadphonesLineIcon, stringResource(R.string.omnix_nav_headphones), "", OmnixDestination.Devices),
                sectionRow(OmnixVoiceLineIcon, R.string.omnix_voice_title, SECTION_VOICE),
                sectionRow(OmnixMailLineIcon, R.string.omnix_messages_title, SECTION_MESSAGES),
                sectionRow(OmnixComputerLineIcon, R.string.omnix_pc_title, SECTION_COMPUTER),
                sectionRow(OmnixSpeakerLineIcon, R.string.omnix_station_title, SECTION_STATION),
                sectionRow(OmnixWifiLineIcon, R.string.omnix_road_title, SECTION_ROAD)
            ),
            listOf(
                sectionRow(OmnixLanguageLineIcon, R.string.omnix_me_row_language, SECTION_LANGUAGE, AppLanguage.current().nativeName),
                sectionRow(OmnixAppearanceLineIcon, R.string.omnix_settings_appearance, SECTION_APPEARANCE, appearanceValue),
                MeRow(OmnixShieldLineIcon, stringResource(R.string.omnix_privacy_title), "", OmnixDestination.Privacy)
            ),
            listOfNotNull(
                sectionRow(OmnixKeyLineIcon, R.string.omnix_advanced_title, SECTION_ADVANCED).takeIf { admin.isAdmin }
            )
        ).filter { it.isNotEmpty() },
        version = BuildConfig.VERSION_NAME,
        modifier = modifier,
        onOpen = onOpen
    )
}

@Composable
private fun sectionRow(icon: ImageVector, @StringRes label: Int, section: String, value: String = "") =
    MeRow(icon = icon, label = stringResource(label), value = value, destination = OmnixDestination.SettingsSection(section))
