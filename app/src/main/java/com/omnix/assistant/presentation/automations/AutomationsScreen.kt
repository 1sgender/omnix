package com.omnix.assistant.presentation.automations

import android.app.TimePickerDialog
import android.text.format.DateFormat as AndroidDateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.agent.automation.model.AutomationActionLabel
import com.omnix.assistant.agent.automation.model.AutomationTriggerLabel
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixBatteryLineIcon
import com.omnix.assistant.presentation.components.OmnixBoltLineIcon
import com.omnix.assistant.presentation.components.OmnixClockLineIcon
import com.omnix.assistant.presentation.components.OmnixDetails
import com.omnix.assistant.presentation.components.OmnixHeadphonesLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixIconButton
import com.omnix.assistant.presentation.components.OmnixInfoLineIcon
import com.omnix.assistant.presentation.components.OmnixPill
import com.omnix.assistant.presentation.components.OmnixPlayLineIcon
import com.omnix.assistant.presentation.components.OmnixPlusLineIcon
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixTrashLineIcon
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
import com.omnix.assistant.presentation.components.OmnixWifiLineIcon
import com.omnix.assistant.presentation.components.omnixCard
import com.omnix.assistant.presentation.components.omnixListSize
import com.omnix.assistant.presentation.components.omnixTap
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.settings.OmnixChoiceRow
import com.omnix.assistant.presentation.settings.OmnixGroupDivider
import com.omnix.assistant.presentation.settings.OmnixSettingRow
import com.omnix.assistant.presentation.settings.OmnixSettingsGroup
import com.omnix.assistant.presentation.settings.OmnixSettingsSectionHeader
import com.omnix.assistant.presentation.settings.OmnixSliderRow
import com.omnix.assistant.presentation.settings.OmnixTextFieldRow
import com.omnix.assistant.presentation.settings.OmnixToggleRow
import com.omnix.assistant.presentation.settings.SectionScaffold
import com.omnix.assistant.presentation.state.ConfirmationRequest
import java.text.DateFormat
import java.util.Date

/**
 * Automations (gap report 2026-09-26, block 1; owner report on v344).
 *
 * The list is the same live Room stream the engine matches against: a rule
 * toggled off here stops firing because the matcher reads the same rows —
 * the screen never fakes state (§3). Deletion asks through the shared
 * confirmation sheet; deleted built-in rules are remembered so the engine
 * does not resurrect them.
 *
 * v344 could only create rules by voice; «Новая автоматизация» now opens a
 * two-question form — when and what to do — with only actions the engine runs
 * without extra permissions.
 */
@Composable
fun AutomationsScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onDescribe: ((String) -> Unit)? = null,
    viewModel: AutomationsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var deleteArmedRuleId by remember { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    val deleteArmedRule = state.rules.firstOrNull { it.ruleId == deleteArmedRuleId }

    SectionScaffold(
        stringResource(R.string.omnix_voice_automations),
        modifier,
        onBack,
        intro = stringResource(R.string.omnix_protocols_subtitle)
    ) {
        val spacing = OmnixTheme.spacing
        // Протокол можно описать словами: чат поймёт и создаст его.
        if (onDescribe != null) {
            DescribeCard(onDescribe)
            Spacer(Modifier.height(spacing.md))
        }
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_automations_new_manual),
                subtitle = stringResource(R.string.omnix_automations_new_body),
                icon = OmnixPlusLineIcon,
                chevron = true,
                onClick = { creating = true }
            )
        }

        OmnixSettingsSectionHeader(
            text = stringResource(R.string.omnix_protocols_yours_label) + " · " +
                stringResource(R.string.omnix_protocols_active_count, state.rules.count { it.isEnabled })
        )
        if (state.rules.isEmpty()) {
            OmnixHint(stringResource(R.string.omnix_voice_automations_empty))
        } else {
            Column(Modifier.omnixListSize(), verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
                state.rules.forEach { rule ->
                    key(rule.ruleId) {
                        AutomationCard(
                            rule = rule,
                            onToggle = { enabled -> viewModel.toggleRule(rule.ruleId, enabled) },
                            onTest = { viewModel.testRule(rule.ruleId) },
                            onDelete = { deleteArmedRuleId = rule.ruleId }
                        )
                    }
                }
            }
        }

        // The ear briefing is the flagship demo action: one tap, offline,
        // plan-gated through the same tool the voice path uses.
        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_automations_action_briefing))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_automations_briefing_now),
                subtitle = when {
                    state.briefingRunning -> stringResource(R.string.omnix_automations_briefing_running)
                    state.briefingOutcome != null -> state.briefingOutcome
                    else -> stringResource(R.string.omnix_automations_briefing_body)
                },
                icon = OmnixPlayLineIcon,
                enabled = !state.briefingRunning,
                value = if (state.briefingSucceeded == true) {
                    stringResource(R.string.omnix_automations_briefing_ok)
                } else {
                    null
                },
                chevron = true,
                titleColor = if (state.briefingSucceeded == false) OmnixTheme.colors.stateError else null,
                onClick = viewModel::runBriefingNow
            )
        }
    }

    if (creating) {
        NewAutomationSheet(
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

    if (deleteArmedRule != null) {
        ConfirmationSheet(
            request = ConfirmationRequest(
                title = stringResource(R.string.omnix_automations_delete_title),
                detail = stringResource(R.string.omnix_automations_delete_body, ruleName(deleteArmedRule)),
                confirmLabel = stringResource(R.string.omnix_automations_delete_confirm),
                cancelLabel = stringResource(R.string.omnix_cancel),
                voiceEnabled = false
            ),
            onConfirm = {
                viewModel.deleteRule(deleteArmedRule.ruleId)
                deleteArmedRuleId = null
            },
            onCancel = { deleteArmedRuleId = null }
        )
    }
}

/** Протокол своими словами: поле, примеры, которые подставляются нажатием, и кнопка. */
@Composable
private fun DescribeCard(onDescribe: (String) -> Unit) {
    val spacing = OmnixTheme.spacing
    var described by rememberSaveable { mutableStateOf("") }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .omnixCard()
            .padding(horizontal = 14.dp, vertical = 4.dp)
    ) {
        OmnixTextFieldRow(
            title = stringResource(R.string.omnix_protocols_new_label),
            value = described,
            onValueChange = { described = it.take(MAX_DESCRIPTION) },
            placeholder = stringResource(R.string.omnix_protocols_describe_hint),
            singleLine = false
        )
        Text(
            text = stringResource(R.string.omnix_protocols_examples_label),
            style = OmnixTheme.typography.caption,
            color = OmnixTheme.colors.textSecondary,
            modifier = Modifier.padding(bottom = spacing.xs)
        )
        ExampleChips(
            examples = stringArrayResource(R.array.omnix_protocols_examples).toList(),
            onPick = { described = it }
        )
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_protocols_describe_button),
            onClick = {
                onDescribe(described)
                described = ""
            },
            enabled = described.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = spacing.sm)
        )
    }
    Spacer(Modifier.height(spacing.md))
    // Как сказать протокол, чтобы OMNIX понял правильно (владелец 13.12): нужно не каждый раз.
    OmnixDetails(title = stringResource(R.string.omnix_protocols_formula_title), icon = OmnixInfoLineIcon) {
        OmnixHint(stringResource(R.string.omnix_protocols_formula))
    }
}

private const val MAX_DESCRIPTION = 300

/** Одна карточка: когда и что делает, переключатель, ниже — когда срабатывал, «Проверить» и «Удалить». */
@Composable
private fun AutomationCard(
    rule: AutomationUiModel,
    onToggle: (Boolean) -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = OmnixTheme.colors
    val name = ruleName(rule)
    OmnixSettingsGroup {
        OmnixToggleRow(
            title = name,
            subtitle = triggerText(rule),
            icon = triggerIcon(rule.trigger),
            checked = rule.isEnabled,
            onCheckedChange = onToggle
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 62.dp, end = 14.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ActionChips(actionLabels(rule))
            Text(text = triggerStats(rule), style = OmnixTheme.typography.caption, color = colors.textTertiary)
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OmnixPill(text = stringResource(R.string.omnix_automations_test), onClick = onTest)
                Spacer(Modifier.weight(1f))
                // Удаление спрашивает подтверждение, поэтому здесь спокойный значок, а не красная кнопка на каждой карточке.
                OmnixIconButton(
                    onClick = onDelete,
                    contentDescription = stringResource(R.string.omnix_automations_delete_confirm) + ": " + name
                ) {
                    Icon(OmnixTrashLineIcon, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(20.dp))
                }
            }
        }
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

/** Встроенные правила хранят русское имя в БД; на экране — перевод. */
@Composable
private fun ruleName(rule: AutomationUiModel): String = when (rule.ruleId) {
    "default_morning_schedule" -> stringResource(R.string.omnix_automations_default_morning)
    "default_morning_headphones" -> stringResource(R.string.omnix_automations_default_morning_headphones)
    "default_home_wifi" -> stringResource(R.string.omnix_automations_default_home)
    "default_battery_low" -> stringResource(R.string.omnix_automations_default_battery)
    "default_headphones_disconnected" -> stringResource(R.string.omnix_automations_default_pause)
    else -> if (rule.isDefault) stringResource(R.string.omnix_automations_builtin) else rule.name
}

@Composable
private fun triggerText(rule: AutomationUiModel): String = when (rule.trigger) {
    AutomationTriggerLabel.TIME_SCHEDULE ->
        stringResource(R.string.omnix_automations_trigger_time, rule.triggerParam.orEmpty())
    AutomationTriggerLabel.HEADPHONES_CONNECTED ->
        stringResource(R.string.omnix_automations_trigger_headphones_on)
    AutomationTriggerLabel.HEADPHONES_DISCONNECTED ->
        stringResource(R.string.omnix_automations_trigger_headphones_off)
    AutomationTriggerLabel.BATTERY_LOW ->
        stringResource(R.string.omnix_automations_trigger_battery)
    AutomationTriggerLabel.WIFI_CONNECTED ->
        stringResource(R.string.omnix_automations_trigger_wifi)
    AutomationTriggerLabel.VOICE_MACRO ->
        stringResource(R.string.omnix_automations_trigger_voice)
    AutomationTriggerLabel.UNKNOWN ->
        stringResource(R.string.omnix_automations_trigger_unknown)
}

/** Примеры протоколов: нажатие подставляет текст в поле описания. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExampleChips(examples: List<String>, onPick: (String) -> Unit) {
    val colors = OmnixTheme.colors
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        examples.forEach { example ->
            Text(
                text = example,
                style = OmnixTheme.typography.caption,
                color = colors.textPrimary,
                modifier = Modifier
                    .omnixTap(RoundedCornerShape(12.dp), pressedScale = 0.95f, role = Role.Button) { onPick(example) }
                    .border(BorderStroke(1.dp, colors.border), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            )
        }
    }
}

/** Действия чипами в рамке; переносятся на новую строку, если не помещаются. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActionChips(labels: List<String>) {
    val colors = OmnixTheme.colors
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        labels.forEach { label ->
            Text(
                text = label,
                style = OmnixTheme.typography.caption2,
                color = colors.textSecondary,
                modifier = Modifier
                    .border(BorderStroke(1.dp, colors.border), RoundedCornerShape(8.dp))
                    .padding(horizontal = 7.dp, vertical = 3.dp)
            )
        }
    }
}

@Composable
private fun actionLabels(rule: AutomationUiModel): List<String> {
    if (rule.actions.isEmpty()) {
        return listOf(stringResource(R.string.omnix_automations_no_actions))
    }
    val parts = ArrayList<String>(rule.actions.size)
    for (action in rule.actions) {
        parts.add(actionLabel(action.label, action.param))
    }
    // Две громкости подряд (звонок и музыка) для человека — одно действие.
    return parts.distinct()
}

@Composable
private fun actionLabel(label: AutomationActionLabel, param: String?): String = when (label) {
    AutomationActionLabel.OPEN_APP -> stringResource(
        R.string.omnix_automations_action_app,
        // Встроенное правило хранит техническое имя приложения.
        if (param == "calendar") stringResource(R.string.omnix_automations_app_calendar) else param.orEmpty()
    )
    AutomationActionLabel.WEATHER -> stringResource(R.string.omnix_automations_action_weather)
    AutomationActionLabel.TIME -> stringResource(R.string.omnix_automations_action_time)
    AutomationActionLabel.MEMORY -> stringResource(R.string.omnix_automations_action_memory)
    AutomationActionLabel.VOLUME -> stringResource(R.string.omnix_automations_action_volume)
    AutomationActionLabel.MEDIA -> stringResource(R.string.omnix_automations_action_media)
    AutomationActionLabel.BRIEFING -> stringResource(R.string.omnix_automations_action_briefing)
    AutomationActionLabel.SAY -> stringResource(R.string.omnix_automations_action_say, param.orEmpty())
    AutomationActionLabel.OTHER -> stringResource(R.string.omnix_automations_action_other)
}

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

/** Форма «Новый протокол»: когда → что сделать → «Создать». */
@Composable
private fun NewAutomationSheet(
    onCreate: (AutomationDraft, String) -> Unit,
    onDismiss: () -> Unit
) {
    val spacing = OmnixTheme.spacing
    val context = LocalContext.current
    var draft by remember { mutableStateOf(AutomationDraft()) }

    val whenLabel = draftTriggerText(draft)
    val doLabel = draftActionText(draft)

    OmnixSheet(onDismiss = onDismiss, title = stringResource(R.string.omnix_automations_new)) {
        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_automations_new_when))
        OmnixSettingsGroup(Modifier.selectableGroup()) {
            DraftTrigger.entries.forEachIndexed { index, trigger ->
                if (index > 0) OmnixGroupDivider()
                OmnixChoiceRow(
                    title = draftTriggerText(draft.copy(trigger = trigger), withTime = false),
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
                    title = draftActionText(draft.copy(action = action), withValue = false),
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
            onClick = { onCreate(draft, "$whenLabel → $doLabel") },
            enabled = draft.isComplete,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun draftTriggerText(draft: AutomationDraft, withTime: Boolean = true): String = when (draft.trigger) {
    DraftTrigger.TIME -> if (withTime) {
        stringResource(R.string.omnix_automations_trigger_time, draft.time)
    } else {
        stringResource(R.string.omnix_automations_trigger_time, "…")
    }
    DraftTrigger.HEADPHONES_ON -> stringResource(R.string.omnix_automations_trigger_headphones_on)
    DraftTrigger.HEADPHONES_OFF -> stringResource(R.string.omnix_automations_trigger_headphones_off)
    DraftTrigger.WIFI -> stringResource(R.string.omnix_automations_trigger_wifi)
    DraftTrigger.BATTERY_LOW -> stringResource(R.string.omnix_automations_trigger_battery)
}

@Composable
private fun draftActionText(draft: AutomationDraft, withValue: Boolean = true): String = when (draft.action) {
    DraftAction.BRIEFING -> stringResource(R.string.omnix_automations_briefing_now)
    DraftAction.PAUSE_MEDIA -> stringResource(R.string.omnix_automations_new_action_pause)
    DraftAction.VOLUME -> if (withValue) {
        stringResource(R.string.omnix_automations_new_volume_value, draft.volumePercent)
    } else {
        stringResource(R.string.omnix_automations_new_action_volume)
    }
    DraftAction.OPEN_APP -> if (withValue && draft.appName.isNotBlank()) {
        stringResource(R.string.omnix_automations_action_app, draft.appName.trim())
    } else {
        stringResource(R.string.omnix_automations_new_action_app)
    }
}
