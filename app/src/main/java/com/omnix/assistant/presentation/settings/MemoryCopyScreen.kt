package com.omnix.assistant.presentation.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.agent.memory.copy.MemoryCopies
import com.omnix.assistant.agent.memory.copy.MemoryCopyState
import com.omnix.assistant.presentation.components.OmnixTextButton
import com.omnix.assistant.presentation.design.OmnixTheme
import java.text.DateFormat
import java.util.Date

/** Раздел «Я → Копия памяти»: виден каждому, а не только админу. */
const val SECTION_MEMORY_COPY = "memory_copy"

private const val CLOUD_FILE = "omnix-memory.omnixmem"

@Composable
fun MemoryCopyRoute(modifier: Modifier = Modifier, onBack: (() -> Unit)? = null, viewModel: MemoryCopyViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val screen by viewModel.screen.collectAsStateWithLifecycle()
    MemoryCopyScreen(
        state = state,
        screen = screen,
        modifier = modifier,
        onBack = onBack,
        onEnabled = viewModel::setEnabled,
        onMakeNow = viewModel::makeNow,
        onCloud = viewModel::chooseCloud,
        onDisconnectCloud = viewModel::disconnectCloud,
        onShowCode = viewModel::showCode,
        onCodeSaved = viewModel::codeWrittenDown,
        onPassword = viewModel::setPassword,
        onRestore = viewModel::restore,
        onMessageShown = viewModel::clearMessage
    )
}

@Composable
fun MemoryCopyScreen(
    state: MemoryCopyState,
    screen: CopyScreenState,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onEnabled: (Boolean) -> Unit = {},
    onMakeNow: () -> Unit = {},
    onCloud: (Uri) -> Unit = {},
    onDisconnectCloud: () -> Unit = {},
    onShowCode: () -> Unit = {},
    onCodeSaved: () -> Unit = {},
    onPassword: (CharArray) -> Unit = {},
    onRestore: (Uri, CharArray) -> Unit = { _, _ -> },
    onMessageShown: () -> Unit = {}
) {
    val spacing = OmnixTheme.spacing
    var changingPassword by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf<Uri?>(null) }
    val pickCloud = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) onCloud(uri)
    }
    val pickCopy = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> restoring = uri }

    SectionScaffold(stringResource(R.string.omnix_copy_title), modifier, onBack) {
        Caption(stringResource(R.string.omnix_copy_intro))
        OmnixSettingsGroup {
            OmnixToggleRow(
                title = stringResource(R.string.omnix_copy_enabled),
                subtitle = stringResource(R.string.omnix_copy_enabled_body),
                checked = state.enabled,
                onCheckedChange = onEnabled,
                inset = true
            )
            OmnixGroupDivider()
            OmnixSettingRow(
                title = stringResource(R.string.omnix_copy_phone),
                subtitle = stringResource(R.string.omnix_copy_phone_body),
                value = dateOf(state.phoneAt),
                inset = true
            )
            OmnixGroupDivider()
            OmnixSettingRow(
                title = stringResource(R.string.omnix_copy_cloud),
                subtitle = stringResource(
                    when {
                        !state.cloudChosen -> R.string.omnix_copy_cloud_none
                        state.cloudFailed -> R.string.omnix_copy_cloud_failed
                        else -> R.string.omnix_copy_cloud_on
                    }
                ),
                value = if (state.cloudChosen) dateOf(state.cloudAt) else null,
                inset = true,
                chevron = !screen.busy,
                onClick = if (screen.busy) null else ({ pickCloud.launch(CLOUD_FILE) })
            )
            if (state.cloudChosen) {
                OmnixGroupDivider()
                OmnixSettingRow(title = stringResource(R.string.omnix_copy_cloud_off), inset = true, onClick = onDisconnectCloud)
            }
            OmnixGroupDivider()
            OmnixSettingRow(
                title = stringResource(R.string.omnix_copy_now),
                inset = true,
                onClick = if (screen.busy || !state.enabled) null else onMakeNow
            )
        }

        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_copy_code))
        Caption(stringResource(R.string.omnix_copy_code_body))
        OmnixSettingsGroup {
            val code = screen.code
            if (code == null) {
                OmnixSettingRow(title = stringResource(R.string.omnix_copy_code_show), inset = true, chevron = true, onClick = onShowCode)
            } else {
                SelectionContainer {
                    Text(
                        text = code,
                        style = OmnixTheme.typography.body.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
                        color = OmnixTheme.colors.textPrimary,
                        modifier = Modifier.padding(spacing.md)
                    )
                }
                Row(Modifier.padding(horizontal = spacing.xs)) {
                    OmnixTextButton(text = stringResource(R.string.omnix_copy_code_saved), onClick = onCodeSaved)
                }
            }
            OmnixGroupDivider()
            OmnixSettingRow(
                title = stringResource(R.string.omnix_copy_own_password),
                inset = true,
                chevron = true,
                onClick = if (screen.busy) null else ({ changingPassword = true })
            )
        }

        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_copy_restore_section))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_copy_restore),
                subtitle = stringResource(R.string.omnix_copy_restore_body),
                inset = true,
                chevron = !screen.busy,
                onClick = if (screen.busy) null else ({ pickCopy.launch(arrayOf("*/*")) })
            )
        }
        if (screen.busy) Caption(stringResource(R.string.omnix_copy_busy))
        screen.message?.let { message ->
            val bad = message is CopyMessage.Made && message.outcome == MemoryCopies.Outcome.FAILED ||
                message is CopyMessage.Restored && message.result is BackupMessage.Failed
            Text(
                text = textOf(message),
                style = OmnixTheme.typography.caption,
                color = if (bad) OmnixTheme.colors.stateError else OmnixTheme.colors.textSecondary,
                modifier = Modifier.padding(top = spacing.xs).clickable(onClick = onMessageShown)
            )
        }
        Spacer(Modifier.height(spacing.lg))
    }

    if (changingPassword) {
        PasswordDialog(
            title = stringResource(R.string.omnix_mem2_password_title),
            body = stringResource(R.string.omnix_copy_own_password_body),
            repeat = true,
            onDismiss = { changingPassword = false },
            onPassword = {
                changingPassword = false
                onPassword(it)
            }
        )
    }
    restoring?.let { uri ->
        PasswordDialog(
            title = stringResource(R.string.omnix_copy_restore),
            body = stringResource(R.string.omnix_copy_enter_body),
            repeat = false,
            onDismiss = { restoring = null },
            onPassword = {
                restoring = null
                onRestore(uri, it)
            }
        )
    }
}

@Composable
private fun Caption(text: String) = Text(
    text = text,
    style = OmnixTheme.typography.caption,
    color = OmnixTheme.colors.textSecondary,
    modifier = Modifier.padding(bottom = OmnixTheme.spacing.sm)
)

@Composable
private fun dateOf(at: Long): String =
    if (at > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at)) else stringResource(R.string.omnix_mem2_never)

@Composable
private fun textOf(message: CopyMessage): String = when (message) {
    is CopyMessage.Made -> stringResource(
        when (message.outcome) {
            MemoryCopies.Outcome.DONE -> R.string.omnix_copy_done
            MemoryCopies.Outcome.NOTHING_TO_SAVE, MemoryCopies.Outcome.OFF -> R.string.omnix_copy_nothing
            MemoryCopies.Outcome.FAILED -> R.string.omnix_copy_failed
        }
    )
    is CopyMessage.Restored -> when (val result = message.result) {
        is BackupMessage.Imported -> stringResource(R.string.omnix_copy_restored, result.added, result.messages)
        else -> backupMessage(result)
    }
}
