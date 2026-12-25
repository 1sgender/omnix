package com.omnix.assistant.presentation.settings

import android.text.format.Formatter
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.agent.memory.v2.FactCategory
import com.omnix.assistant.agent.memory.v2.FactStatus
import com.omnix.assistant.agent.memory.v2.embed.EmbeddingModelState
import com.omnix.assistant.agent.memory.v2.recall.HiddenRequest
import com.omnix.assistant.agent.memory.v2.recall.RequestKind
import com.omnix.assistant.agent.memory.v2.store.MemoryState
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixBoltLineIcon
import com.omnix.assistant.presentation.components.OmnixClockLineIcon
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixHairline
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixIconButton
import com.omnix.assistant.presentation.components.OmnixLockLineIcon
import com.omnix.assistant.presentation.components.OmnixMemoryLineIcon
import com.omnix.assistant.presentation.components.OmnixPill
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixProgressBar
import com.omnix.assistant.presentation.components.OmnixSearchLineIcon
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixSheetAction
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.OmnixTrashLineIcon
import com.omnix.assistant.presentation.components.omnixCard
import com.omnix.assistant.presentation.components.omnixListSize
import com.omnix.assistant.presentation.components.omnixPressScale
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.state.ConfirmationRequest
import java.text.DateFormat
import java.util.Date

/**
 * «Память» (OMNIX Memory 2.0), только для админа: помнить ли, искать ли по смыслу, что уже
 * запомнено, с поиском, прежними значениями и связями, и что скрыто по просьбе.
 *
 * Личное для облачных ответов и полное удаление — в «Конфиденциальности», копия — в «Копии
 * памяти»: у каждого действия одно место.
 */
@Composable
fun MemoryScreen(
    state: MemoryUiState,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onAdd: (String) -> Unit = {},
    onQuery: (String) -> Unit = {},
    onFilter: (FactCategory?) -> Unit = {},
    onShowHistory: (Boolean) -> Unit = {},
    onOpen: (Long) -> Unit = {},
    onCloseDetail: () -> Unit = {},
    onDelete: (Long) -> Unit = {},
    onEnabled: (Boolean) -> Unit = {},
    onDownloadModel: () -> Unit = {},
    onDeleteModel: () -> Unit = {},
    onRemoveProcedure: (String) -> Unit = {},
    onRestoreHidden: (Long) -> Unit = {}
) {
    val spacing = OmnixTheme.spacing
    var confirmDelete by remember { mutableStateOf<MemoryFactUi?>(null) }
    var confirmModelDelete by remember { mutableStateOf(false) }
    var removeProcedure by remember { mutableStateOf<ProcedureEntryUi?>(null) }

    SectionScaffold(
        stringResource(R.string.omnix_me_row_memory),
        modifier,
        onBack,
        intro = stringResource(R.string.omnix_memory_intro)
    ) {
        stateLine(state.state)?.let { line ->
            OmnixStatusCard(
                icon = OmnixMemoryLineIcon,
                title = line,
                tone = if (state.state is MemoryState.Unavailable) OmnixTone.PROBLEM else OmnixTone.WAITING
            )
            Spacer(Modifier.height(spacing.md))
        }
        OmnixSettingsGroup {
            OmnixToggleRow(
                title = stringResource(R.string.omnix_mem2_enabled),
                subtitle = stringResource(R.string.omnix_mem2_enabled_body),
                icon = OmnixMemoryLineIcon,
                checked = state.enabled,
                onCheckedChange = onEnabled
            )
            OmnixGroupDivider(afterIcon = true)
            SemanticSearchRow(state.semantic, onDownload = onDownloadModel, onRemove = { confirmModelDelete = true })
        }
        Spacer(Modifier.height(spacing.md))
        SavedMemory(
            state = state,
            onAdd = onAdd,
            onQuery = onQuery,
            onFilter = onFilter,
            onShowHistory = onShowHistory,
            onOpen = onOpen,
            onRestoreHidden = onRestoreHidden,
            onRemoveProcedure = { removeProcedure = it }
        )
    }

    state.detail?.let { detail ->
        MemoryDetailSheet(detail, onClose = onCloseDetail, onDelete = { confirmDelete = detail.fact })
    }
    confirmDelete?.let { fact ->
        ForgetSheet(fact.text, stringResource(R.string.omnix_privacy_forget), onConfirm = {
            onDelete(fact.id)
            confirmDelete = null
        }, onCancel = { confirmDelete = null })
    }
    if (confirmModelDelete) {
        ConfirmationSheet(
            request = ConfirmationRequest(
                title = stringResource(R.string.omnix_mem2_semantic_delete),
                detail = stringResource(R.string.omnix_mem2_semantic_delete_body),
                confirmLabel = stringResource(R.string.omnix_privacy_remove),
                cancelLabel = stringResource(R.string.omnix_cancel),
                voiceEnabled = false
            ),
            onConfirm = {
                confirmModelDelete = false
                onDeleteModel()
            },
            onCancel = { confirmModelDelete = false }
        )
    }
    removeProcedure?.let { procedure ->
        ForgetSheet(procedure.trigger, stringResource(R.string.omnix_privacy_remove), onConfirm = {
            onRemoveProcedure(procedure.trigger)
            removeProcedure = null
        }, onCancel = { removeProcedure = null })
    }
}

/** «Что помнит»: сколько записей, добавить свою, найти, открыть; ниже скрытое и сценарии. */
@Composable
private fun SavedMemory(
    state: MemoryUiState,
    onAdd: (String) -> Unit,
    onQuery: (String) -> Unit,
    onFilter: (FactCategory?) -> Unit,
    onShowHistory: (Boolean) -> Unit,
    onOpen: (Long) -> Unit,
    onRestoreHidden: (Long) -> Unit,
    onRemoveProcedure: (ProcedureEntryUi) -> Unit
) {
    val spacing = OmnixTheme.spacing
    val context = LocalContext.current
    val size = stringResource(R.string.omnix_mem2_size, Formatter.formatShortFileSize(context, state.approxBytes))
    val updated = if (state.lastUpdatedAt > 0) {
        stringResource(R.string.omnix_memory_updated, DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(state.lastUpdatedAt)))
    } else {
        null
    }
    OmnixSettingsGroup {
        OmnixSettingRow(
            title = stringResource(R.string.omnix_mem2_count, state.activeCount),
            subtitle = listOfNotNull(updated, size).joinToString("\n"),
            icon = OmnixMemoryLineIcon
        )
        OmnixGroupDivider(afterIcon = true)
        AddRow(
            fieldHint = stringResource(R.string.omnix_memory_add_hint),
            addLabel = stringResource(R.string.omnix_memory_add),
            onAdd = onAdd
        )
    }
    if (state.activeCount == 0 && state.facts.isEmpty() && state.query.isBlank() && state.filter == null) {
        Spacer(Modifier.height(spacing.md))
        OmnixStatusCard(icon = OmnixMemoryLineIcon, title = stringResource(R.string.omnix_privacy_memories_empty))
        return
    }
    OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_memory_section_saved))
    SearchField(value = state.query, hint = stringResource(R.string.omnix_mem2_search_hint), onChange = onQuery)
    if (state.categories.isNotEmpty()) {
        Row(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .selectableGroup()
                .padding(vertical = spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(stringResource(R.string.omnix_mem2_filter_all), state.filter == null) { onFilter(null) }
            state.categories.entries.sortedByDescending { it.value }.forEach { (category, count) ->
                FilterChip("${categoryLabel(category)} $count", state.filter == category) { onFilter(category) }
            }
        }
    } else {
        Spacer(Modifier.height(spacing.sm))
    }
    if (state.facts.isEmpty()) {
        val searching = state.query.isNotBlank() || state.filter != null
        OmnixHint(stringResource(if (searching) R.string.omnix_privacy_facts_empty else R.string.omnix_privacy_memories_empty))
    } else {
        OmnixSettingsGroup(Modifier.omnixListSize()) {
            state.facts.forEachIndexed { index, fact ->
                if (index > 0) OmnixGroupDivider()
                OmnixSettingRow(
                    title = fact.text,
                    subtitle = factSubtitle(fact),
                    chevron = true,
                    onClick = { onOpen(fact.id) }
                )
            }
        }
    }
    if (state.historyCount > 0) {
        Spacer(Modifier.height(spacing.md))
        OmnixSettingsGroup {
            OmnixToggleRow(
                title = stringResource(R.string.omnix_mem2_show_history),
                subtitle = stringResource(R.string.omnix_mem2_history_count, state.historyCount),
                icon = OmnixClockLineIcon,
                checked = state.showHistory,
                onCheckedChange = onShowHistory
            )
        }
    }

    if (state.hidden.isNotEmpty()) HiddenSection(state.hidden, onRestoreHidden)

    if (state.procedures.isNotEmpty()) {
        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_memory_section_habits))
        OmnixSettingsGroup(Modifier.omnixListSize()) {
            state.procedures.forEachIndexed { index, procedure ->
                if (index > 0) OmnixGroupDivider(afterIcon = true)
                OmnixSettingRow(
                    title = procedure.trigger,
                    icon = OmnixBoltLineIcon,
                    trailing = {
                        OmnixPill(text = stringResource(R.string.omnix_privacy_remove), onClick = { onRemoveProcedure(procedure) })
                    }
                )
            }
        }
    }
}

@Composable
private fun SemanticSearchRow(state: EmbeddingModelState, onDownload: () -> Unit, onRemove: () -> Unit) {
    val title = stringResource(R.string.omnix_mem2_semantic)
    val removeLabel = stringResource(R.string.omnix_privacy_remove) + ": " + title
    OmnixSettingRow(
        title = title,
        subtitle = if (state is EmbeddingModelState.Downloading) {
            stringResource(R.string.omnix_mem2_semantic_progress, state.percent)
        } else {
            stringResource(R.string.omnix_mem2_semantic_body)
        },
        icon = OmnixSearchLineIcon,
        trailing = {
            when (state) {
                EmbeddingModelState.Ready -> OmnixIconButton(onClick = onRemove, contentDescription = removeLabel) {
                    Icon(OmnixTrashLineIcon, contentDescription = null, tint = OmnixTheme.colors.textSecondary, modifier = Modifier.size(20.dp))
                }
                is EmbeddingModelState.Downloading -> Unit
                is EmbeddingModelState.Failed -> OmnixPill(stringResource(R.string.omnix_mem2_semantic_retry), onDownload)
                EmbeddingModelState.NotInstalled -> OmnixPill(stringResource(R.string.omnix_mem2_semantic_download), onDownload)
            }
        }
    )
    OmnixPresence(state as? EmbeddingModelState.Downloading) {
        OmnixProgressBar(it.percent / PERCENT, Modifier.padding(start = 62.dp, end = 14.dp, bottom = 14.dp))
    }
}

private const val PERCENT = 100f

/** Поле поиска: скруглённая плашка с лупой, крестик очищает. */
@Composable
private fun SearchField(value: String, hint: String, onChange: (String) -> Unit) {
    val colors = OmnixTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .omnixCard()
            .heightIn(min = 48.dp)
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(OmnixSearchLineIcon, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(18.dp))
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = OmnixTheme.typography.callout.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.textPrimary),
            decorationBox = { innerField ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(hint, style = OmnixTheme.typography.callout, color = colors.textTertiary)
                    innerField()
                }
            },
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .semantics { contentDescription = hint }
        )
        if (value.isNotEmpty()) {
            OmnixIconButton(onClick = { onChange("") }, contentDescription = stringResource(R.string.omnix_memory_search_clear)) {
                Icon(OmnixCloseLineIcon, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** Одна запись: что это, прежние значения, связанное и «Забыть». */
@Composable
private fun MemoryDetailSheet(detail: MemoryDetailUi, onClose: () -> Unit, onDelete: () -> Unit) {
    OmnixSheet(onDismiss = onClose, title = detail.fact.text, message = factSubtitle(detail.fact)) {
        if (detail.history.isNotEmpty()) {
            OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_mem2_history))
            detail.history.forEach { OmnixSettingRow(title = it.text, subtitle = factSubtitle(it), icon = OmnixClockLineIcon) }
        }
        if (detail.related.isNotEmpty()) {
            OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_mem2_related))
            detail.related.forEach { OmnixSettingRow(title = it.text, icon = OmnixMemoryLineIcon) }
        }
        OmnixSheetAction(
            text = stringResource(R.string.omnix_privacy_forget),
            onClick = onDelete,
            danger = true,
            icon = OmnixTrashLineIcon
        )
    }
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = OmnixTheme.colors
    val touch = remember { MutableInteractionSource() }
    val change = tween<Color>(OmnixTheme.motion.contentFadeMs)
    val fill by animateColorAsState(if (selected) colors.actionPrimary else colors.surface, change, label = "filterFill")
    val ink by animateColorAsState(if (selected) colors.onActionPrimary else colors.textPrimary, change, label = "filterInk")
    Box(
        modifier = Modifier
            .omnixPressScale(touch, 0.95f)
            .heightIn(min = 40.dp)
            .clip(CircleShape)
            .drawBehind { drawRect(fill) }
            .border(OmnixHairline, if (selected) colors.actionPrimary else colors.border, CircleShape)
            .selectable(selected, touch, LocalIndication.current, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = OmnixTheme.typography.subheadline,
            color = ink
        )
    }
}

@Composable
private fun factSubtitle(fact: MemoryFactUi): String {
    val parts = ArrayList<String>()
    parts += categoryLabel(fact.category)
    when (fact.status) {
        FactStatus.HISTORICAL, FactStatus.SUPERSEDED -> parts += stringResource(R.string.omnix_mem2_status_past)
        FactStatus.DISPUTED -> parts += stringResource(R.string.omnix_mem2_status_disputed)
        else -> Unit
    }
    if (fact.onPhoneOnly) parts += stringResource(R.string.omnix_mem2_private)
    parts += DateFormat.getDateInstance(DateFormat.SHORT).format(Date(fact.updatedAt))
    return parts.joinToString(" · ")
}

@Composable
private fun stateLine(state: MemoryState): String? = when (state) {
    MemoryState.Ready -> null
    MemoryState.Migrating -> stringResource(R.string.omnix_mem2_state_migrating)
    is MemoryState.Unavailable -> stringResource(R.string.omnix_mem2_state_unavailable)
}

@Composable
private fun categoryLabel(c: FactCategory): String = stringResource(
    when (c) {
        FactCategory.IDENTITY -> R.string.omnix_mem2_cat_identity
        FactCategory.LOCATION -> R.string.omnix_mem2_cat_location
        FactCategory.FAMILY -> R.string.omnix_mem2_cat_family
        FactCategory.PEOPLE -> R.string.omnix_mem2_cat_people
        FactCategory.WORK -> R.string.omnix_mem2_cat_work
        FactCategory.PROJECT -> R.string.omnix_mem2_cat_project
        FactCategory.DECISION -> R.string.omnix_mem2_cat_decision
        FactCategory.PREFERENCE -> R.string.omnix_mem2_cat_preference
        FactCategory.HABIT -> R.string.omnix_mem2_cat_habit
        FactCategory.ROUTINE -> R.string.omnix_mem2_cat_routine
        FactCategory.GOAL -> R.string.omnix_mem2_cat_goal
        FactCategory.EVENT -> R.string.omnix_mem2_cat_event
        FactCategory.HEALTH -> R.string.omnix_mem2_cat_health
        FactCategory.POSSESSION -> R.string.omnix_mem2_cat_possession
        FactCategory.INSTRUCTION -> R.string.omnix_mem2_cat_instruction
        FactCategory.NOTE -> R.string.omnix_mem2_cat_note
    }
)

@Composable
private fun ForgetSheet(detail: String, confirmLabel: String, onConfirm: () -> Unit, onCancel: () -> Unit) {
    ConfirmationSheet(
        request = ConfirmationRequest(
            title = stringResource(R.string.omnix_privacy_forget_confirm_title),
            detail = stringResource(R.string.omnix_privacy_forget_confirm_body, detail),
            confirmLabel = confirmLabel,
            cancelLabel = stringResource(R.string.omnix_cancel),
            voiceEnabled = false
        ),
        onConfirm = onConfirm,
        onCancel = onCancel
    )
}

/** «Скрыто по вашей просьбе»: OMNIX это не использует, но запись цела и возвращается одной кнопкой. */
@Composable
internal fun HiddenSection(hidden: List<HiddenRequest>, onRestore: (Long) -> Unit) {
    OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_memory_section_hidden))
    OmnixSettingsGroup {
        hidden.forEachIndexed { index, request ->
            if (index > 0) OmnixGroupDivider(afterIcon = true)
            val kind = stringResource(
                when (request.kind) {
                    RequestKind.HOLD -> R.string.omnix_memory_hidden_hold
                    RequestKind.DO_NOT_KEEP -> R.string.omnix_memory_hidden_not_kept
                    else -> R.string.omnix_memory_hidden_forget
                }
            )
            OmnixSettingRow(
                title = request.topic,
                subtitle = kind + " · " + DateFormat.getDateInstance(DateFormat.SHORT).format(Date(request.createdAt)),
                icon = OmnixLockLineIcon,
                trailing = {
                    OmnixPill(text = stringResource(R.string.omnix_memory_restore), onClick = { onRestore(request.requestTurnId) })
                }
            )
        }
    }
    OmnixHint(stringResource(R.string.omnix_memory_hidden_body))
}
