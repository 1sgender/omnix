package com.omnix.assistant.presentation.automations

import android.app.TimePickerDialog
import android.content.res.Resources
import android.text.format.DateFormat as AndroidDateFormat
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.agent.automation.model.AutomationTexts
import com.omnix.assistant.agent.automation.model.AutomationTriggerLabel
import com.omnix.assistant.agent.automation.model.LabeledAction
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixBatteryLineIcon
import com.omnix.assistant.presentation.components.OmnixBoltLineIcon
import com.omnix.assistant.presentation.components.OmnixChatBubbleLineIcon
import com.omnix.assistant.presentation.components.OmnixClockLineIcon
import com.omnix.assistant.presentation.components.OmnixHeadphonesLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixPlayLineIcon
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixSheetAction
import com.omnix.assistant.presentation.components.OmnixTrashLineIcon
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
import com.omnix.assistant.presentation.components.OmnixWifiLineIcon
import com.omnix.assistant.presentation.components.omnixListSize
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.settings.OmnixChoiceRow
import com.omnix.assistant.presentation.settings.OmnixGroupDivider
import com.omnix.assistant.presentation.settings.OmnixSettingRow
import com.omnix.assistant.presentation.settings.OmnixSettingsGroup
import com.omnix.assistant.presentation.settings.OmnixSettingsSectionHeader
import com.omnix.assistant.presentation.settings.OmnixSliderRow
import com.omnix.assistant.presentation.settings.OmnixSwitch
import com.omnix.assistant.presentation.settings.OmnixTextFieldRow
import com.omnix.assistant.presentation.settings.SectionScaffold
import com.omnix.assistant.presentation.state.ConfirmationRequest
import com.omnix.assistant.voice.audio.Haptics
import java.text.DateFormat
import java.util.Date

/**
 * «Сценарии» (до 26.12 — «Протоколы», просьба владельца: понятное название и простой экран).
 *
 * Строка — «когда» и «что сделает», справа выключатель; нажатие на строку открывает «Проверить
 * сейчас» и «Удалить». Новый сценарий собирают двумя ответами в форме или говорят словами в чате
 * ([onDescribe]). Включать, выключать и удалять можно и из чата (ScenarioVoiceCommand).
 *
 * The list is the same live Room stream the engine matches against, so the screen never fakes
 * state (§3).
 */
@Composable
fun AutomationsScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onDescribe: (() -> Unit)? = null,
    viewModel: AutomationsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val rules = state.rules.orEmpty()
    var openedId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    val spacing = OmnixTheme.spacing

    SectionScaffold(
        stringResource(R.string.omnix_voice_automations),
        modifier,
        onBack,
        intro = stringResource(R.string.omnix_protocols_subtitle)
    ) {
        if (state.rules?.isEmpty() == true) OmnixHint(stringResource(R.string.omnix_voice_automations_empty))
        if (rules.isNotEmpty()) {
            OmnixSettingsGroup(Modifier.omnixListSize()) {
                rules.forEachIndexed { index, rule ->
                    key(rule.ruleId) {
                        if (index > 0) OmnixGroupDivider(afterIcon = true)
                        ScenarioRow(
                            rule = rule,
                            onOpen = { openedId = rule.ruleId },
                            onToggle = { enabled -> viewModel.toggleRule(rule.ruleId, enabled) }
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(spacing.md))
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_automations_new),
            onClick = { creating = true },
            modifier = Modifier.fillMaxWidth()
        )
        if (onDescribe != null) {
            Spacer(Modifier.height(spacing.md))
            OmnixSettingsGroup {
                OmnixSettingRow(
                    title = stringResource(R.string.omnix_scenario_say_title),
                    subtitle = stringResource(R.string.omnix_scenario_say_example),
                    icon = OmnixChatBubbleLineIcon,
                    chevron = true,
                    onClick = onDescribe
                )
            }
        }
    }

    rules.firstOrNull { it.ruleId == openedId }?.let { rule ->
        ScenarioSheet(
            rule = rule,
            onTest = { viewModel.testRule(rule.ruleId) },
            onDelete = {
                openedId = null
                deletingId = rule.ruleId
            },
            onDismiss = { openedId = null }
        )
    }

    if (creating) {
        NewScenarioSheet(
            onCreate = { draft, name ->
                viewModel.createRule(draft, name)
                creating = false
            },
            onDismiss = { creating = false }
        )
    }

    state.limitReached?.let { max ->
        ConfirmationSheet(
            request = ConfirmationRequest(
                title = stringResource(R.string.omnix_automations_limit_title),
                detail = stringResource(R.string.omnix_automations_limit_body, max),
                confirmLabel = stringResource(R.string.omnix_automations_limit_ok),
                cancelLabel = stringResource(R.string.omnix_cancel),
                voiceEnabled = false
            ),
            onConfirm = viewModel::dismissLimit,
            onCancel = viewModel::dismissLimit
        )
    }

    rules.firstOrNull { it.ruleId == deletingId }?.let { rule ->
        ConfirmationSheet(
            request = ConfirmationRequest(
                title = stringResource(R.string.omnix_automations_delete_title),
                detail = stringResource(R.string.omnix_automations_delete_body, AutomationTexts.whenText(resources(), rule.labels)),
                confirmLabel = stringResource(R.string.omnix_automations_delete_confirm),
                cancelLabel = stringResource(R.string.omnix_cancel),
                voiceEnabled = false
            ),
            onConfirm = {
                viewModel.deleteRule(rule.ruleId)
                deletingId = null
            },
            onCancel = { deletingId = null }
        )
    }
}

/** Когда и что сделает. Нажатие открывает сценарий, выключатель справа работает сам по себе. */
@Composable
private fun ScenarioRow(rule: AutomationUiModel, onOpen: () -> Unit, onToggle: (Boolean) -> Unit) {
    val context = LocalContext.current
    val title = AutomationTexts.whenText(resources(), rule.labels)
    val touch = remember { MutableInteractionSource() }
    OmnixSettingRow(
        title = title,
        subtitle = AutomationTexts.whatText(resources(), rule.labels),
        icon = triggerIcon(rule.labels.trigger),
        onClick = onOpen,
        trailing = {
            Box(
                Modifier
                    .toggleable(rule.isEnabled, touch, indication = null, role = Role.Switch) {
                        Haptics.select(context)
                        onToggle(it)
                    }
                    .semantics { contentDescription = title }
                    .minimumInteractiveComponentSize()
            ) {
                OmnixSwitch(checked = rule.isEnabled, touch = touch)
            }
        }
    )
}

@Composable
internal fun ScenarioSheet(rule: AutomationUiModel, onTest: () -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    OmnixSheet(
        onDismiss = onDismiss,
        title = AutomationTexts.whenText(resources(), rule.labels),
        message = AutomationTexts.whatText(resources(), rule.labels) + ".\n" + triggerStats(rule) + "."
    ) {
        OmnixSheetAction(stringResource(R.string.omnix_automations_test), onTest, icon = OmnixPlayLineIcon)
        OmnixSheetAction(
            stringResource(R.string.omnix_automations_delete_confirm),
            onDelete,
            danger = true,
            icon = OmnixTrashLineIcon
        )
    }
}

private fun triggerIcon(trigger: AutomationTriggerLabel): ImageVector = when (trigger) {
    AutomationTriggerLabel.TIME_SCHEDULE -> OmnixClockLineIcon
    AutomationTriggerLabel.HEADPHONES_CONNECTED, AutomationTriggerLabel.HEADPHONES_DISCONNECTED -> OmnixHeadphonesLineIcon
    AutomationTriggerLabel.BATTERY_LOW -> OmnixBatteryLineIcon
    AutomationTriggerLabel.WIFI_CONNECTED -> OmnixWifiLineIcon
    AutomationTriggerLabel.VOICE_MACRO -> OmnixVoiceLineIcon
    AutomationTriggerLabel.UNKNOWN -> OmnixBoltLineIcon
}

@Composable
private fun resources(): Resources = LocalContext.current.resources

@Composable
private fun triggerStats(rule: AutomationUiModel): String {
    if (rule.lastTriggeredAt == null || rule.triggerCount <= 0) {
        return stringResource(R.string.omnix_automations_never_fired)
    }
    val formatted = remember(rule.lastTriggeredAt) {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(rule.lastTriggeredAt))
    }
    return pluralStringResource(
        R.plurals.omnix_automations_fired,
        rule.triggerCount,
        rule.triggerCount,
        formatted
    )
}

/** Форма «Новый сценарий»: когда → что сделать → «Создать». */
@Composable
internal fun NewScenarioSheet(
    onCreate: (AutomationDraft, String) -> Unit,
    onDismiss: () -> Unit
) {
    val spacing = OmnixTheme.spacing
    val context = LocalContext.current
    val res = resources()
    var draft by remember { mutableStateOf(AutomationDraft()) }

    OmnixSheet(onDismiss = onDismiss, title = stringResource(R.string.omnix_automations_new)) {
        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_automations_new_when))
        OmnixSettingsGroup(Modifier.selectableGroup()) {
            DraftTrigger.entries.forEachIndexed { index, trigger ->
                if (index > 0) OmnixGroupDivider()
                OmnixChoiceRow(
                    title = AutomationTexts.whenText(res, trigger.label, "…"),
                    selected = draft.trigger == trigger,
                    onSelect = { draft = draft.copy(trigger = trigger) }
                )
            }
        }
        if (draft.trigger == DraftTrigger.TIME) {
            Spacer(Modifier.height(spacing.sm))
            OmnixSettingsGroup {
                OmnixSettingRow(
                    title = stringResource(R.string.omnix_automations_new_time, draft.time),
                    icon = OmnixClockLineIcon,
                    chevron = true,
                    onClick = {
                        TimePickerDialog(
                            context,
                            { _, hour, minute -> draft = draft.copy(hour = hour, minute = minute) },
                            draft.hour,
                            draft.minute,
                            AndroidDateFormat.is24HourFormat(context)
                        ).show()
                    }
                )
            }
        }
        // Wi-Fi, заряд и проводные наушники Android сообщает только работающей службе
        // прослушивания — форма предупреждает так же, как голосовой путь (аудит 13.12).
        val triggerHint = when (draft.trigger) {
            DraftTrigger.WIFI, DraftTrigger.BATTERY_LOW -> R.string.omnix_automations_hint_needs_listening
            DraftTrigger.HEADPHONES_ON, DraftTrigger.HEADPHONES_OFF -> R.string.omnix_automations_hint_wired
            DraftTrigger.TIME -> null
        }
        OmnixPresence(triggerHint) { OmnixHint(stringResource(it)) }

        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_automations_new_do))
        OmnixSettingsGroup(Modifier.selectableGroup()) {
            DraftAction.entries.forEachIndexed { index, action ->
                if (index > 0) OmnixGroupDivider()
                OmnixChoiceRow(
                    title = AutomationTexts.actionText(res, LabeledAction(action.label)),
                    selected = draft.action == action,
                    onSelect = { draft = draft.copy(action = action) }
                )
            }
        }

        when (draft.action) {
            DraftAction.VOLUME -> {
                Spacer(Modifier.height(spacing.sm))
                OmnixSettingsGroup {
                    OmnixSliderRow(
                        title = stringResource(R.string.omnix_automations_action_volume),
                        value = draft.volumePercent.toFloat(),
                        valueLabel = stringResource(R.string.omnix_percent, draft.volumePercent),
                        onValueChange = { draft = draft.copy(volumePercent = it.toInt()) },
                        valueRange = 0f..100f,
                        steps = 9
                    )
                }
            }
            DraftAction.OPEN_APP -> OmnixTextFieldRow(
                title = stringResource(R.string.omnix_automations_new_action_app),
                value = draft.appName,
                onValueChange = { draft = draft.copy(appName = it) },
                placeholder = stringResource(R.string.omnix_automations_new_app_hint),
                modifier = Modifier.padding(top = spacing.sm)
            )
            else -> Unit
        }

        Spacer(Modifier.height(spacing.lg))
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_automations_new_create),
            onClick = { onCreate(draft, AutomationTexts.sentence(res, draft.labels)) },
            enabled = draft.isComplete,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
