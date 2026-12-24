package com.omnix.assistant.presentation.settings

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.agent.memory.v2.FactCategory
import com.omnix.assistant.agent.memory.v2.FactStatus
import com.omnix.assistant.agent.memory.v2.MemoryBackupCodec
import com.omnix.assistant.agent.memory.v2.MemoryBackupException
import com.omnix.assistant.agent.memory.v2.embed.EmbeddingModelState
import com.omnix.assistant.agent.memory.v2.recall.HiddenRequest
import com.omnix.assistant.agent.memory.v2.recall.RequestKind
import com.omnix.assistant.agent.memory.v2.store.MemoryState
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixBoltLineIcon
import com.omnix.assistant.presentation.components.OmnixClockLineIcon
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixCloudLineIcon
import com.omnix.assistant.presentation.components.OmnixDownloadLineIcon
import com.omnix.assistant.presentation.components.OmnixHairline
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixIconButton
import com.omnix.assistant.presentation.components.OmnixLockLineIcon
import com.omnix.assistant.presentation.components.OmnixMemoryLineIcon
import com.omnix.assistant.presentation.components.OmnixPill
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixProgressBar
import com.omnix.assistant.presentation.components.OmnixSearchLineIcon
import com.omnix.assistant.presentation.components.OmnixSegments
import com.omnix.assistant.presentation.components.OmnixShareLineIcon
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixSheetAction
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.OmnixTrashLineIcon
import com.omnix.assistant.presentation.components.omnixCard
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.state.ConfirmationRequest
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

/**
 * «Память» (OMNIX Memory 2.0). Пользователь видит, что OMNIX о нём запомнил,
 * и управляет этим:
 *
 * - обзор: сколько записей, по категориям, когда обновлялось, объём;
 * - управление: помнить ли, личное в облако, смысловой поиск, копия, очистка;
 * - просмотр: поиск, фильтр по категориям, прежние значения, история и связи записи.
 *
 * Каждая кнопка делает настоящее действие; декоративных элементов нет.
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
    onCloudPersonal: (Boolean) -> Unit = {},
    onDownloadModel: () -> Unit = {},
    onDeleteModel: () -> Unit = {},
    onExport: (Uri, CharArray) -> Unit = { _, _ -> },
    onImport: (Uri, CharArray) -> Unit = { _, _ -> },
    onWipe: () -> Unit = {},
    onRemoveProcedure: (String) -> Unit = {},
    onRestoreHidden: (Long) -> Unit = {},
    onMessageShown: () -> Unit = {}
) {
    val spacing = OmnixTheme.spacing
    var tab by rememberSaveable { mutableStateOf(MemoryTab.SAVED) }
    var confirmDelete by remember { mutableStateOf<MemoryFactUi?>(null) }
    var confirmWipe by remember { mutableStateOf(false) }
    var confirmModelDelete by remember { mutableStateOf(false) }
    var removeProcedure by remember { mutableStateOf<ProcedureEntryUi?>(null) }
    var passwordFor by remember { mutableStateOf<PasswordPurpose?>(null) }
    var pendingPassword by remember { mutableStateOf<CharArray?>(null) }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }

    val createFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val pwd = pendingPassword
        pendingPassword = null
        if (uri != null && pwd != null) onExport(uri, pwd)
    }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pendingImport = uri
            passwordFor = PasswordPurpose.IMPORT
        }
    }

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
        OmnixSegments(
            options = listOf(
                MemoryTab.SAVED to stringResource(R.string.omnix_memory_tab_saved),
                MemoryTab.CONTROLS to stringResource(R.string.omnix_mem2_controls)
            ),
            selected = tab,
            onSelect = { tab = it }
        )
        Spacer(Modifier.height(spacing.md))
        when (tab) {
            MemoryTab.SAVED -> SavedMemory(
                state = state,
                onAdd = onAdd,
                onQuery = onQuery,
                onFilter = onFilter,
                onShowHistory = onShowHistory,
                onOpen = onOpen,
                onRestoreHidden = onRestoreHidden,
                onRemoveProcedure = { removeProcedure = it }
            )
            MemoryTab.CONTROLS -> MemoryControls(
                state = state,
                onEnabled = onEnabled,
                onCloudPersonal = onCloudPersonal,
                onDownloadModel = onDownloadModel,
                onRemoveModel = { confirmModelDelete = true },
                onExport = { passwordFor = PasswordPurpose.EXPORT },
                onImport = { openFile.launch(arrayOf("*/*")) },
                onWipe = { confirmWipe = true },
                onMessageShown = onMessageShown
            )
        }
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
    if (confirmWipe) {
        ConfirmationSheet(
            request = ConfirmationRequest(
                title = stringResource(R.string.omnix_mem2_delete_all),
                detail = stringResource(R.string.omnix_mem2_delete_all_body),
                confirmLabel = stringResource(R.string.omnix_privacy_forget),
                cancelLabel = stringResource(R.string.omnix_cancel),
                voiceEnabled = false
            ),
            onConfirm = {
                confirmWipe = false
                onWipe()
            },
            onCancel = { confirmWipe = false }
        )
    }
    removeProcedure?.let { procedure ->
        ForgetSheet(procedure.trigger, stringResource(R.string.omnix_privacy_remove), onConfirm = {
            onRemoveProcedure(procedure.trigger)
            removeProcedure = null
        }, onCancel = { removeProcedure = null })
    }
    passwordFor?.let { purpose ->
        PasswordSheet(
            title = stringResource(R.string.omnix_mem2_password_title),
            body = stringResource(if (purpose == PasswordPurpose.EXPORT) R.string.omnix_mem2_password_body else R.string.omnix_copy_enter_body),
            repeat = purpose == PasswordPurpose.EXPORT,
            onDismiss = {
                passwordFor = null
                pendingImport = null
            },
            onPassword = { pwd ->
                passwordFor = null
                when (purpose) {
                    PasswordPurpose.EXPORT -> {
                        pendingPassword = pwd
                        createFile.launch("omnix-memory-${java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(Date())}.omnixmem")
                    }
                    PasswordPurpose.IMPORT -> pendingImport?.let { onImport(it, pwd) }.also { pendingImport = null }
                }
            }
        )
    }
}

private enum class PasswordPurpose { EXPORT, IMPORT }

/** Две вкладки экрана: то, что OMNIX помнит, и то, как этим управлять. */
private enum class MemoryTab { SAVED, CONTROLS }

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
        OmnixSettingsGroup {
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
        OmnixSettingsGroup {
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

/** «Управление»: помнить ли, что уходит в облако, поиск по смыслу, перенос и очистка. */
@Composable
private fun MemoryControls(
    state: MemoryUiState,
    onEnabled: (Boolean) -> Unit,
    onCloudPersonal: (Boolean) -> Unit,
    onDownloadModel: () -> Unit,
    onRemoveModel: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onWipe: () -> Unit,
    onMessageShown: () -> Unit
) {
    val spacing = OmnixTheme.spacing
    OmnixSettingsGroup {
        OmnixToggleRow(
            title = stringResource(R.string.omnix_mem2_enabled),
            subtitle = stringResource(R.string.omnix_mem2_enabled_body),
            icon = OmnixMemoryLineIcon,
            checked = state.enabled,
            onCheckedChange = onEnabled
        )
        OmnixGroupDivider(afterIcon = true)
        OmnixToggleRow(
            title = stringResource(R.string.omnix_mem2_cloud),
            subtitle = stringResource(R.string.omnix_mem2_cloud_body),
            icon = OmnixCloudLineIcon,
            checked = state.cloudPersonal,
            onCheckedChange = onCloudPersonal
        )
        OmnixGroupDivider(afterIcon = true)
        SemanticSearchRow(state.semantic, onDownload = onDownloadModel, onRemove = onRemoveModel)
    }

    OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_copy_title))
    OmnixSettingsGroup {
        val last = if (state.lastBackupAt > 0) {
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(state.lastBackupAt))
        } else {
            stringResource(R.string.omnix_mem2_never)
        }
        OmnixSettingRow(
            title = stringResource(R.string.omnix_mem2_export),
            subtitle = stringResource(R.string.omnix_mem2_export_body) + "\n" + stringResource(R.string.omnix_mem2_last_backup, last),
            icon = OmnixShareLineIcon,
            chevron = true,
            enabled = !state.busy,
            onClick = onExport
        )
        OmnixGroupDivider(afterIcon = true)
        OmnixSettingRow(
            title = stringResource(R.string.omnix_mem2_import),
            subtitle = stringResource(R.string.omnix_mem2_import_body),
            icon = OmnixDownloadLineIcon,
            chevron = true,
            enabled = !state.busy,
            onClick = onImport
        )
    }
    state.message?.let { message ->
        OmnixHint(
            text = backupMessage(message),
            color = if (message is BackupMessage.Failed) OmnixTheme.colors.stateError else OmnixTheme.colors.textPrimary,
            modifier = Modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .clickable(onClick = onMessageShown)
        )
    }

    Spacer(Modifier.height(spacing.xl))
    OmnixSettingsGroup {
        OmnixSettingRow(
            title = stringResource(R.string.omnix_mem2_delete_all),
            icon = OmnixTrashLineIcon,
            titleColor = OmnixTheme.colors.stateError,
            onClick = onWipe
        )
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
    if (state is EmbeddingModelState.Downloading) {
        OmnixProgressBar(state.percent / PERCENT, Modifier.padding(start = 62.dp, end = 14.dp, bottom = 14.dp))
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

/** Пароль файла: при создании копии его просят дважды, при открытии — один раз и видимым. */
@Composable
internal fun PasswordSheet(title: String, body: String, repeat: Boolean, onDismiss: () -> Unit, onPassword: (CharArray) -> Unit) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    val tooShort = first.length < MemoryBackupCodec.MIN_PASSWORD
    val mismatch = repeat && second.isNotEmpty() && first != second
    OmnixSheet(onDismiss = onDismiss, title = title, message = body) {
        OmnixTextFieldRow(
            title = stringResource(R.string.omnix_mem2_password),
            value = first,
            onValueChange = { first = it },
            // Код копии длинный: набирая его вслепую, легко ошибиться.
            visualTransformation = if (repeat) PasswordVisualTransformation() else VisualTransformation.None
        )
        if (repeat) {
            OmnixTextFieldRow(
                title = stringResource(R.string.omnix_mem2_password_repeat),
                value = second,
                onValueChange = { second = it },
                isError = mismatch,
                errorText = stringResource(R.string.omnix_mem2_password_mismatch),
                visualTransformation = PasswordVisualTransformation()
            )
        }
        Spacer(Modifier.height(OmnixTheme.spacing.sm))
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_mem2_continue),
            onClick = {
                onPassword(first.toCharArray())
                first = ""
                second = ""
            },
            enabled = !tooShort && (!repeat || first == second),
            modifier = Modifier.fillMaxWidth()
        )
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
    Box(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(CircleShape)
            .background(if (selected) colors.actionPrimary else colors.surface)
            .border(OmnixHairline, if (selected) colors.actionPrimary else colors.border, CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = OmnixTheme.typography.subheadline,
            color = if (selected) colors.onActionPrimary else colors.textPrimary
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
internal fun backupMessage(msg: BackupMessage): String = when (msg) {
    is BackupMessage.Saved -> stringResource(R.string.omnix_mem2_backup_done, msg.facts)
    is BackupMessage.Imported -> stringResource(R.string.omnix_mem2_import_done, msg.added, msg.skipped)
    is BackupMessage.Failed -> stringResource(
        when (msg.kind) {
            MemoryBackupException.Kind.WRONG_PASSWORD -> R.string.omnix_mem2_error_password
            MemoryBackupException.Kind.CORRUPTED -> R.string.omnix_mem2_error_corrupted
            MemoryBackupException.Kind.UNSUPPORTED_VERSION -> R.string.omnix_mem2_error_version
            MemoryBackupException.Kind.TOO_LARGE -> R.string.omnix_mem2_error_large
            MemoryBackupException.Kind.WEAK_PASSWORD -> R.string.omnix_mem2_error_weak
            null -> R.string.omnix_mem2_error_io
        }
    )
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
