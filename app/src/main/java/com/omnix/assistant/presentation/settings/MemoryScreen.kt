package com.omnix.assistant.presentation.settings

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.agent.memory.v2.FactCategory
import com.omnix.assistant.agent.memory.v2.FactStatus
import com.omnix.assistant.agent.memory.v2.MemoryBackupCodec
import com.omnix.assistant.agent.memory.v2.MemoryBackupException
import com.omnix.assistant.agent.memory.v2.embed.EmbeddingModelState
import com.omnix.assistant.agent.memory.v2.store.MemoryState
import com.omnix.assistant.agent.memory.v2.recall.HiddenRequest
import com.omnix.assistant.agent.memory.v2.recall.RequestKind
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixTextButton
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.state.ConfirmationRequest
import java.text.DateFormat
import java.util.Date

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
    val context = LocalContext.current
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

    SectionScaffold(stringResource(R.string.omnix_me_row_memory), modifier, onBack) {
        Text(
            text = stringResource(R.string.omnix_memory_intro),
            style = OmnixTheme.typography.caption,
            color = OmnixTheme.colors.textSecondary,
            modifier = Modifier.padding(bottom = spacing.sm)
        )
        stateLine(state.state)?.let { line ->
            Text(line, style = OmnixTheme.typography.caption, color = OmnixTheme.colors.stateError, modifier = Modifier.padding(bottom = spacing.sm))
        }

        // ---------------------------------------------------------------- обзор
        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_memory_section_about))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_mem2_count, state.activeCount),
                subtitle = stringResource(R.string.omnix_mem2_history_count, state.historyCount),
                value = if (state.lastUpdatedAt > 0) DateFormat.getDateInstance(DateFormat.SHORT).format(Date(state.lastUpdatedAt)) else null,
                inset = true
            )
            OmnixGroupDivider()
            val byCategory = state.categories.entries.sortedByDescending { it.value }
                .map { "${categoryLabel(it.key)} ${it.value}" }
            OmnixSettingRow(
                title = stringResource(R.string.omnix_mem2_size, Formatter.formatShortFileSize(context, state.approxBytes)),
                subtitle = byCategory.joinToString(" · ").ifEmpty { null },
                inset = true
            )
        }

        // ----------------------------------------------------------- управление
        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_mem2_controls))
        OmnixSettingsGroup {
            OmnixToggleRow(
                title = stringResource(R.string.omnix_mem2_enabled),
                subtitle = stringResource(R.string.omnix_mem2_enabled_body),
                checked = state.enabled,
                onCheckedChange = onEnabled,
                inset = true
            )
            OmnixGroupDivider()
            OmnixToggleRow(
                title = stringResource(R.string.omnix_mem2_cloud),
                subtitle = stringResource(R.string.omnix_mem2_cloud_body),
                checked = state.cloudPersonal,
                onCheckedChange = onCloudPersonal,
                inset = true
            )
            OmnixGroupDivider()
            OmnixSettingRow(
                title = stringResource(R.string.omnix_mem2_semantic),
                subtitle = stringResource(R.string.omnix_mem2_semantic_body),
                value = when (val s = state.semantic) {
                    EmbeddingModelState.Ready -> stringResource(R.string.omnix_mem2_semantic_ready)
                    is EmbeddingModelState.Downloading -> stringResource(R.string.omnix_mem2_semantic_progress, s.percent)
                    is EmbeddingModelState.Failed -> stringResource(R.string.omnix_mem2_semantic_retry)
                    EmbeddingModelState.NotInstalled -> stringResource(R.string.omnix_mem2_semantic_download)
                },
                inset = true,
                chevron = state.semantic !is EmbeddingModelState.Downloading,
                onClick = when (state.semantic) {
                    EmbeddingModelState.Ready -> ({ confirmModelDelete = true })
                    is EmbeddingModelState.Downloading -> null
                    else -> onDownloadModel
                }
            )
            OmnixGroupDivider()
            OmnixSettingRow(
                title = stringResource(R.string.omnix_mem2_export),
                subtitle = stringResource(R.string.omnix_mem2_export_body) + "\n" + stringResource(
                    R.string.omnix_mem2_last_backup,
                    if (state.lastBackupAt > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(state.lastBackupAt))
                    else stringResource(R.string.omnix_mem2_never)
                ),
                inset = true,
                chevron = !state.busy,
                onClick = if (state.busy) null else ({ passwordFor = PasswordPurpose.EXPORT })
            )
            OmnixGroupDivider()
            OmnixSettingRow(
                title = stringResource(R.string.omnix_mem2_import),
                subtitle = stringResource(R.string.omnix_mem2_import_body),
                inset = true,
                chevron = !state.busy,
                onClick = if (state.busy) null else ({ openFile.launch(arrayOf("*/*")) })
            )
            OmnixGroupDivider()
            OmnixSettingRow(
                title = stringResource(R.string.omnix_mem2_delete_all),
                titleColor = OmnixTheme.colors.stateError,
                inset = true,
                onClick = { confirmWipe = true }
            )
        }
        state.message?.let { msg ->
            Text(
                text = backupMessage(msg),
                style = OmnixTheme.typography.caption,
                color = if (msg is BackupMessage.Failed) OmnixTheme.colors.stateError else OmnixTheme.colors.textSecondary,
                modifier = Modifier.padding(top = spacing.xs).clickable(onClick = onMessageShown)
            )
        }

        // ------------------------------------------------------------- просмотр
        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_memory_section_saved))
        OmnixSettingsGroup {
            Box(Modifier.padding(horizontal = spacing.md)) {
                AddRow(
                    fieldHint = stringResource(R.string.omnix_memory_add_hint),
                    addLabel = stringResource(R.string.omnix_memory_add),
                    onAdd = onAdd
                )
            }
        }
        Spacer(Modifier.height(spacing.xs))
        OmnixTextFieldRow(
            title = stringResource(R.string.omnix_mem2_search_hint),
            value = state.query,
            onValueChange = onQuery
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(vertical = spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FilterChip(stringResource(R.string.omnix_mem2_filter_all), state.filter == null) { onFilter(null) }
            state.categories.keys.sortedBy { it.ordinal }.forEach { c ->
                FilterChip(categoryLabel(c), state.filter == c) { onFilter(c) }
            }
        }
        OmnixSettingsGroup {
            OmnixToggleRow(
                title = stringResource(R.string.omnix_mem2_show_history),
                checked = state.showHistory,
                onCheckedChange = onShowHistory,
                inset = true
            )
            if (state.facts.isEmpty()) {
                OmnixGroupDivider()
                val searching = state.query.isNotBlank() || state.filter != null
                OmnixSettingRow(
                    title = stringResource(if (searching) R.string.omnix_privacy_facts_empty else R.string.omnix_privacy_memories_empty),
                    inset = true
                )
            }
            state.facts.forEach { fact ->
                OmnixGroupDivider()
                OmnixSettingRow(
                    title = fact.text,
                    subtitle = factSubtitle(fact),
                    inset = true,
                    chevron = true,
                    onClick = { onOpen(fact.id) }
                )
            }
        }

        if (state.hidden.isNotEmpty()) HiddenSection(state.hidden, onRestoreHidden)

        if (state.procedures.isNotEmpty()) {
            OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_memory_section_habits))
            OmnixSettingsGroup {
                state.procedures.forEachIndexed { index, procedure ->
                    if (index > 0) OmnixGroupDivider()
                    OmnixSettingRow(
                        title = procedure.trigger,
                        inset = true,
                        trailing = {
                            OmnixTextButton(text = stringResource(R.string.omnix_privacy_remove), onClick = { removeProcedure = procedure })
                        }
                    )
                }
            }
        }
        Spacer(Modifier.height(spacing.lg))
    }

    state.detail?.let { detail ->
        DetailDialog(detail, onClose = onCloseDetail, onDelete = { confirmDelete = detail.fact })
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
        PasswordDialog(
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

@Composable
internal fun PasswordDialog(title: String, body: String, repeat: Boolean, onDismiss: () -> Unit, onPassword: (CharArray) -> Unit) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    val tooShort = first.length < MemoryBackupCodec.MIN_PASSWORD
    val mismatch = repeat && second.isNotEmpty() && first != second
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(body, style = OmnixTheme.typography.caption, color = OmnixTheme.colors.textSecondary)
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
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onPassword(first.toCharArray())
                    first = ""
                    second = ""
                },
                enabled = !tooShort && (!repeat || first == second)
            ) { Text(stringResource(R.string.omnix_mem2_continue)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.omnix_cancel)) } }
    )
}

@Composable
private fun DetailDialog(detail: MemoryDetailUi, onClose: () -> Unit, onDelete: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(detail.fact.text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(factSubtitle(detail.fact), style = OmnixTheme.typography.caption, color = OmnixTheme.colors.textSecondary)
                if (detail.history.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.omnix_mem2_history), style = OmnixTheme.typography.body.copy(fontWeight = FontWeight.SemiBold))
                    detail.history.forEach { Text("• ${it.text} — ${factSubtitle(it)}", style = OmnixTheme.typography.caption) }
                }
                if (detail.related.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.omnix_mem2_related), style = OmnixTheme.typography.body.copy(fontWeight = FontWeight.SemiBold))
                    detail.related.forEach { Text("• ${it.text}", style = OmnixTheme.typography.caption) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.omnix_mem2_close)) } },
        dismissButton = { TextButton(onClick = onDelete) { Text(stringResource(R.string.omnix_privacy_forget)) } }
    )
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        style = OmnixTheme.typography.subheadline.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
        color = if (selected) OmnixTheme.colors.textPrimary else OmnixTheme.colors.textSecondary,
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp)
    )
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
    Text(
        text = stringResource(R.string.omnix_memory_hidden_body),
        style = OmnixTheme.typography.caption,
        color = OmnixTheme.colors.textSecondary,
        modifier = Modifier.padding(bottom = OmnixTheme.spacing.xs)
    )
    OmnixSettingsGroup {
        hidden.forEachIndexed { index, request ->
            if (index > 0) OmnixGroupDivider()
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
                inset = true,
                trailing = {
                    OmnixTextButton(text = stringResource(R.string.omnix_memory_restore), onClick = { onRestore(request.requestTurnId) })
                }
            )
        }
    }
}
