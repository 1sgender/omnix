package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.BuildConfig
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixCheckLineIcon
import com.omnix.assistant.presentation.components.OmnixComputerLineIcon
import com.omnix.assistant.presentation.components.OmnixEyeLineIcon
import com.omnix.assistant.presentation.components.OmnixIconButton
import com.omnix.assistant.presentation.components.OmnixInfoLineIcon
import com.omnix.assistant.presentation.components.OmnixMemoryLineIcon
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSparkLineIcon
import com.omnix.assistant.presentation.components.OmnixTrashLineIcon
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.navigation.OmnixDestination

/**
 * «Для администратора»: служебные страницы, проверка моделей и фразы вызова, записи для обучения
 * «Омни» и токен. Обычному человеку раздел не показывается: ничего из этого не меняет его OMNIX к лучшему.
 */
@Composable
internal fun AdminScreen(
    settings: SettingsUiState,
    viewModel: SettingsViewModel,
    onOpen: (OmnixDestination) -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    models: AiModelViewModel = hiltViewModel()
) {
    val admin by models.admin.collectAsStateWithLifecycle()
    val listening by models.wakeListening.collectAsStateWithLifecycle()
    SectionScaffold(
        stringResource(R.string.omnix_advanced_title),
        modifier,
        onBack,
        intro = stringResource(R.string.omnix_advanced_body)
    ) {
        AdminPages(onOpen)
        AdminModelSection(state = admin, onPin = models::pinAdminModel)
        AdminWakeSection(current = listening, onSelect = models::setWakeListening)
        Spacer(Modifier.height(OmnixTheme.spacing.md))
        WakeSensitivity(settings.wakeWordSensitivity, viewModel::onWakeWordSensitivityChanged)

        Spacer(Modifier.height(OmnixTheme.spacing.md))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_wake_training_title),
                icon = OmnixVoiceLineIcon,
                chevron = true,
                onClick = { onOpen(OmnixDestination.SettingsSection(SECTION_WAKE_TRAINING)) }
            )
            // Почти распознанное «Омни» пишется только в dev/staging: в prod записи звука нет вовсе.
            if (BuildConfig.NEAR_MISS_CAPTURE_ENABLED) {
                OmnixGroupDivider(afterIcon = true)
                OmnixToggleRow(
                    title = stringResource(R.string.omnix_advanced_nearmiss_title),
                    subtitle = stringResource(R.string.omnix_advanced_nearmiss_body),
                    checked = settings.nearMissCapture,
                    onCheckedChange = viewModel::onNearMissCaptureChanged,
                    icon = OmnixMicLineIcon
                )
                if (settings.nearMissCapture) {
                    OmnixGroupDivider(afterIcon = true)
                    OmnixSettingRow(
                        title = stringResource(R.string.omnix_advanced_nearmiss_clear),
                        icon = OmnixTrashLineIcon,
                        titleColor = OmnixTheme.colors.stateError,
                        onClick = { viewModel.clearNearMissCaptures() }
                    )
                }
            }
        }

        Spacer(Modifier.height(OmnixTheme.spacing.md))
        AccessTokenCard(settings, viewModel)
    }
}

/** Страницы, которые обычному человеку только мешали бы в «Я». */
@Composable
private fun AdminPages(onOpen: (OmnixDestination) -> Unit) {
    val pages = listOf(
        Triple(OmnixMemoryLineIcon, R.string.omnix_me_row_memory, OmnixDestination.Memory),
        Triple(OmnixComputerLineIcon, R.string.omnix_pc_title, OmnixDestination.SettingsSection(SECTION_COMPUTER)),
        Triple(OmnixOnDeviceLineIcon, R.string.omnix_offline_title, OmnixDestination.SettingsSection(SECTION_OFFLINE_SPEECH)),
        Triple(OmnixSparkLineIcon, R.string.omnix_ai_title, OmnixDestination.SettingsSection(SECTION_ANSWER_STYLE)),
        Triple(OmnixCheckLineIcon, R.string.omnix_confirmations_title, OmnixDestination.Confirmations),
        Triple(OmnixInfoLineIcon, R.string.omnix_diagnostics_title, OmnixDestination.SettingsSection(SECTION_DIAGNOSTICS))
    )
    OmnixSettingsGroup {
        pages.forEachIndexed { index, (icon, title, page) ->
            if (index > 0) OmnixGroupDivider(afterIcon = true)
            OmnixSettingRow(title = stringResource(title), icon = icon, chevron = true, onClick = { onOpen(page) })
        }
    }
}

/** Токен можно ввести заново: так возвращают доступ, если он перестал работать. */
@Composable
private fun AccessTokenCard(settings: SettingsUiState, viewModel: SettingsViewModel) {
    val hidden = settings.isAccessTokenHidden
    OmnixSettingsGroup {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
            OmnixTextFieldRow(
                title = stringResource(R.string.omnix_advanced_access_token),
                subtitle = stringResource(R.string.omnix_advanced_access_token_body),
                value = settings.accessToken,
                onValueChange = viewModel::onAccessTokenChanged,
                placeholder = stringResource(R.string.omnix_not_configured),
                isError = settings.isAccessTokenInvalid,
                errorText = stringResource(R.string.omnix_advanced_token_invalid),
                visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
                trailing = {
                    OmnixIconButton(
                        onClick = viewModel::toggleAccessTokenVisibility,
                        contentDescription = stringResource(R.string.omnix_advanced_show_hide)
                    ) {
                        Icon(
                            OmnixEyeLineIcon,
                            contentDescription = null,
                            tint = if (hidden) OmnixTheme.colors.textSecondary else OmnixTheme.colors.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            )
            SaveRow(saved = settings.isSavedSuccess, onSave = viewModel::saveAllSettings)
        }
    }
}

/** «Стиль ответов»: как OMNIX говорит с человеком. Сама модель выбирается в чате. */
@Composable
internal fun AnswerStyleScreen(
    style: String,
    saved: Boolean,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onStyleChange: (String) -> Unit = {},
    onSave: () -> Unit = {}
) {
    SectionScaffold(
        stringResource(R.string.omnix_ai_title),
        modifier,
        onBack,
        intro = stringResource(R.string.omnix_ai_intro)
    ) {
        OmnixSettingsGroup {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                OmnixTextFieldRow(
                    title = stringResource(R.string.omnix_ai_personality),
                    subtitle = stringResource(R.string.omnix_ai_personality_body),
                    value = style,
                    onValueChange = onStyleChange,
                    placeholder = stringResource(R.string.omnix_ai_personality_example),
                    singleLine = false
                )
                SaveRow(saved = saved, onSave = onSave)
            }
        }
    }
}

/** Кнопка под полем, которое сохраняется не на каждую букву. */
@Composable
private fun SaveRow(saved: Boolean, onSave: () -> Unit) {
    Spacer(Modifier.height(OmnixTheme.spacing.sm))
    OmnixPrimaryButton(
        text = stringResource(if (saved) R.string.omnix_advanced_saved else R.string.omnix_advanced_save),
        onClick = onSave,
        enabled = !saved,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(OmnixTheme.spacing.sm))
}
