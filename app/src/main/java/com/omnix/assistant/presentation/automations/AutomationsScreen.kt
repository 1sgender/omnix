package com.omnix.assistant.presentation.automations

import android.app.TimePickerDialog
import android.text.format.DateFormat as AndroidDateFormat
import androidx.compose.foundation.BorderStroke
import com.omnix.assistant.presentation.design.OmnixSans
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omnix.assistant.presentation.design.OmnixMonoLabelStyle
import java.util.Locale
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.agent.automation.model.AutomationActionLabel
import com.omnix.assistant.agent.automation.model.AutomationTriggerLabel
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixCheckIcon
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixTextButton
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.settings.OmnixGroupDivider
import com.omnix.assistant.presentation.settings.OmnixSettingRow
import com.omnix.assistant.presentation.settings.OmnixSettingsGroup
import com.omnix.assistant.presentation.settings.OmnixSettingsSectionHeader
import com.omnix.assistant.presentation.settings.OmnixTextFieldRow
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

    SectionScaffold(stringResource(R.string.omnix_voice_automations), modifier, onBack) {
        val spacing = OmnixTheme.spacing
        val colors = OmnixTheme.colors

        Text(
            text = stringResource(R.string.omnix_protocols_subtitle),
            style = TextStyle(fontFamily = OmnixSans, fontSize = 14.sp, lineHeight = 20.sp),
            color = colors.textSecondary
        )
        Spacer(Modifier.height(spacing.md))

        // Протокол можно описать словами: чат поймёт и создаст его.
        if (onDescribe != null) {
            var described by rememberSaveable { mutableStateOf("") }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(colors.surface)
                    .border(BorderStroke(1.dp, colors.border), RoundedCornerShape(22.dp))
                    .padding(14.dp)
            ) {
                Text(
                    text = stringResource(R.string.omnix_protocols_new_label).uppercase(Locale.getDefault()),
                    style = OmnixMonoLabelStyle.copy(fontSize = 10.sp),
                    color = colors.textTertiary
                )
                Box(Modifier.padding(top = 8.dp, bottom = 12.dp).fillMaxWidth()) {
                    if (described.isEmpty()) {
                        Text(
                            text = stringResource(R.string.omnix_protocols_describe_hint),
                            style = TextStyle(fontFamily = OmnixSans, fontSize = 15.sp, lineHeight = 21.sp),
                            color = colors.textTertiary
                        )
                    }
                    BasicTextField(
                        value = described,
                        onValueChange = { described = it.take(300) },
                        textStyle = TextStyle(
                            fontFamily = OmnixSans,
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                            color = colors.textPrimary
                        ),
                        cursorBrush = SolidColor(colors.textPrimary),
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                // Подсказка, как сказать протокол, чтобы OMNIX понял правильно, и примеры:
                // нажатие подставляет пример в поле (владелец 13.12).
                Text(
                    text = stringResource(R.string.omnix_protocols_formula),
                    style = TextStyle(fontFamily = OmnixSans, fontSize = 12.sp, lineHeight = 17.sp),
                    color = colors.textSecondary
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.omnix_protocols_examples_label).uppercase(Locale.getDefault()),
                    style = OmnixMonoLabelStyle.copy(fontSize = 10.sp),
                    color = colors.textTertiary
                )
                Spacer(Modifier.height(6.dp))
                ExampleChips(
                    examples = stringArrayResource(R.array.omnix_protocols_examples).toList(),
                    onPick = { described = it }
                )
                Spacer(Modifier.height(12.dp))
                OmnixPrimaryButton(
                    text = stringResource(R.string.omnix_protocols_describe_button),
                    onClick = {
                        onDescribe(described)
                        described = ""
                    },
                    enabled = described.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        ProtocolsDivider(
            label = stringResource(R.string.omnix_protocols_yours_label),
            trailing = stringResource(R.string.omnix_protocols_active_count, state.rules.count { it.isEnabled })
        )

        if (state.rules.isEmpty()) {
            OmnixSettingsGroup {
                OmnixSettingRow(
                    title = stringResource(R.string.omnix_voice_automations_empty),
                    inset = true
                )
            }
        } else {
            state.rules.forEach { rule ->
                AutomationCard(
                    rule = rule,
                    onToggle = { enabled -> viewModel.toggleRule(rule.ruleId, enabled) },
                    onTest = { viewModel.testRule(rule.ruleId) },
                    onDelete = { deleteArmedRuleId = rule.ruleId }
                )
                Spacer(Modifier.height(spacing.sm))
            }
        }

        Spacer(Modifier.height(spacing.md))

        OmnixSecondaryButton(
            text = stringResource(R.string.omnix_automations_new),
            onClick = { creating = true },
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(spacing.md))

        // The ear briefing is the flagship demo action: one tap, offline,
        // plan-gated through the same tool the voice path uses.
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_automations_briefing_now),
                subtitle = when {
                    state.briefingRunning -> stringResource(R.string.omnix_automations_briefing_running)
                    state.briefingOutcome != null -> state.briefingOutcome
                    else -> stringResource(R.string.omnix_automations_briefing_body)
                },
                enabled = !state.briefingRunning,
                value = if (state.briefingSucceeded == true) {
                    stringResource(R.string.omnix_automations_briefing_ok)
                } else {
                    null
                },
                inset = true,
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

/** Одна карточка: переключатель с «когда → что», ниже статистика и «Удалить». */
@Composable
private fun AutomationCard(
    rule: AutomationUiModel,
    onToggle: (Boolean) -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = OmnixTheme.colors
    val isTime = rule.trigger == AutomationTriggerLabel.TIME_SCHEDULE && !rule.triggerParam.isNullOrBlank()
    OmnixSettingsGroup {
        // «Трафарет»: слева «когда» (время крупно или условие моноширинным),
        // в центре имя и действия чипами, справа переключатель.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (isTime) {
                Text(
                    text = rule.triggerParam.orEmpty(),
                    style = OmnixTheme.typography.headline,
                    color = if (rule.isEnabled) colors.textPrimary else colors.textTertiary,
                    modifier = Modifier.width(64.dp)
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Условие — строкой над именем: в узком столбце слева длинные слова рвались по букве.
                if (!isTime) {
                    Text(
                        text = triggerText(rule).uppercase(Locale.getDefault()),
                        style = OmnixMonoLabelStyle.copy(fontSize = 10.sp),
                        color = colors.textTertiary
                    )
                }
                Text(
                    text = ruleName(rule),
                    style = OmnixTheme.typography.headline.copy(fontSize = 15.sp),
                    color = if (rule.isEnabled) colors.textPrimary else colors.textSecondary
                )
                ActionChips(actionLabels(rule))
            }
            Switch(
                checked = rule.isEnabled,
                onCheckedChange = onToggle,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = colors.background,
                    checkedTrackColor = colors.actionPrimary,
                    checkedBorderColor = colors.actionPrimary,
                    uncheckedThumbColor = colors.textTertiary,
                    uncheckedTrackColor = colors.surface,
                    uncheckedBorderColor = colors.border
                )
            )
        }
        OmnixGroupDivider()
        Column(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp)) {
            Text(
                text = triggerStats(rule),
                style = OmnixTheme.typography.caption,
                color = colors.textTertiary
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OmnixTextButton(
                    text = stringResource(R.string.omnix_automations_test),
                    onClick = onTest
                )
                OmnixTextButton(
                    text = stringResource(R.string.omnix_automations_delete_confirm),
                    onClick = onDelete
                )
            }
        }
    }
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
                style = TextStyle(fontFamily = OmnixSans, fontSize = 13.sp, lineHeight = 18.sp),
                color = colors.textPrimary,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .border(BorderStroke(1.dp, colors.border), RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) { onPick(example) }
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
    return parts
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

/** Форма «Новая автоматизация»: когда → что сделать → «Создать». */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewAutomationSheet(
    onCreate: (AutomationDraft, String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = OmnixTheme.colors
    val spacing = OmnixTheme.spacing
    val context = LocalContext.current
    var draft by remember { mutableStateOf(AutomationDraft()) }

    val whenLabel = draftTriggerText(draft)
    val doLabel = draftActionText(draft)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surfaceElevated,
        scrimColor = colors.scrim,
        shape = RoundedCornerShape(topStart = OmnixTheme.radius.large, topEnd = OmnixTheme.radius.large)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.lg)
                .padding(bottom = spacing.xxl),
            verticalArrangement = Arrangement.spacedBy(spacing.xs)
        ) {
            Text(
                text = stringResource(R.string.omnix_automations_new),
                style = OmnixTheme.typography.heading,
                color = colors.textPrimary
            )

            OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_automations_new_when))
            OmnixSettingsGroup {
                DraftTrigger.entries.forEachIndexed { index, trigger ->
                    if (index > 0) OmnixGroupDivider()
                    ChoiceRow(
                        label = draftTriggerText(draft.copy(trigger = trigger), withTime = false),
                        selected = draft.trigger == trigger,
                        onSelect = { draft = draft.copy(trigger = trigger) }
                    )
                }
                if (draft.trigger == DraftTrigger.TIME) {
                    OmnixGroupDivider()
                    OmnixSettingRow(
                        title = stringResource(R.string.omnix_automations_new_time, draft.time),
                        inset = true,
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
            val listeningHint = when (draft.trigger) {
                DraftTrigger.WIFI, DraftTrigger.BATTERY_LOW -> R.string.omnix_automations_hint_needs_listening
                DraftTrigger.HEADPHONES_ON, DraftTrigger.HEADPHONES_OFF -> R.string.omnix_automations_hint_wired
                DraftTrigger.TIME -> null
            }
            if (listeningHint != null) {
                Text(
                    text = stringResource(listeningHint),
                    style = OmnixTheme.typography.caption,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }

            OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_automations_new_do))
            OmnixSettingsGroup {
                DraftAction.entries.forEachIndexed { index, action ->
                    if (index > 0) OmnixGroupDivider()
                    ChoiceRow(
                        label = draftActionText(draft.copy(action = action), withValue = false),
                        selected = draft.action == action,
                        onSelect = { draft = draft.copy(action = action) }
                    )
                }
            }

            when (draft.action) {
                DraftAction.VOLUME -> {
                    Text(
                        text = stringResource(R.string.omnix_automations_new_volume_value, draft.volumePercent),
                        style = OmnixTheme.typography.subheadline,
                        color = colors.textPrimary,
                        modifier = Modifier.padding(top = spacing.sm)
                    )
                    Slider(
                        value = draft.volumePercent.toFloat(),
                        onValueChange = { draft = draft.copy(volumePercent = it.toInt()) },
                        valueRange = 0f..100f,
                        steps = 9,
                        colors = SliderDefaults.colors(
                            thumbColor = colors.accentBrand,
                            activeTrackColor = colors.accentBrand
                        )
                    )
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

            Spacer(Modifier.height(spacing.md))
            OmnixPrimaryButton(
                text = stringResource(R.string.omnix_automations_new_create),
                onClick = { onCreate(draft, "$whenLabel → $doLabel") },
                enabled = draft.isComplete,
                modifier = Modifier.fillMaxWidth()
            )
            OmnixSecondaryButton(
                text = stringResource(R.string.omnix_cancel),
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            )
        }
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

/** Строка выбора с галочкой; «выбрано» и видно, и озвучивается (§55). */
@Composable
private fun ChoiceRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    OmnixSettingRow(
        title = label,
        inset = true,
        onClick = onSelect,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { this.selected = selected }
    ) {
        if (selected) OmnixCheckIcon(color = OmnixTheme.colors.textPrimary)
    }
}

/** Моно-подпись раздела с линией и необязательной меткой справа (макет «Протоколы»). */
@Composable
private fun ProtocolsDivider(label: String, trailing: String? = null) {
    val colors = OmnixTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 22.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = label.uppercase(Locale.getDefault()),
            style = OmnixMonoLabelStyle.copy(fontSize = 10.sp),
            color = colors.textTertiary
        )
        Box(
            Modifier
                .weight(1f)
                .height(1.dp)
                .background(colors.border)
        )
        if (trailing != null) {
            Text(
                text = trailing.uppercase(Locale.getDefault()),
                style = OmnixMonoLabelStyle.copy(fontSize = 10.sp),
                color = colors.textTertiary
            )
        }
    }
}
