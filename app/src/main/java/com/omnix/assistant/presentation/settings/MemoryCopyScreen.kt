package com.omnix.assistant.presentation.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.agent.memory.copy.MemoryCopies
import com.omnix.assistant.agent.memory.copy.MemoryCopyState
import com.omnix.assistant.agent.memory.v2.MemoryBackupCodec
import com.omnix.assistant.agent.memory.v2.MemoryBackupException
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixCloudLineIcon
import com.omnix.assistant.presentation.components.OmnixEditLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixKeyLineIcon
import com.omnix.assistant.presentation.components.OmnixMoonLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixRefreshLineIcon
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixShieldLineIcon
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.design.OmnixTheme
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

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
    var changingPassword by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf<Uri?>(null) }
    val pickCloud = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) onCloud(uri)
    }
    val pickCopy = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> restoring = uri }

    SectionScaffold(
        stringResource(R.string.omnix_copy_title),
        modifier,
        onBack,
        intro = stringResource(R.string.omnix_copy_intro)
    ) {
        CopyStatus(state, screen, onMakeNow, onMessageShown)

        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_copy_places))
        OmnixSettingsGroup {
            OmnixToggleRow(
                title = stringResource(R.string.omnix_copy_enabled),
                subtitle = stringResource(R.string.omnix_copy_enabled_body),
                icon = OmnixMoonLineIcon,
                checked = state.enabled,
                onCheckedChange = onEnabled
            )
            OmnixGroupDivider(afterIcon = true)
            OmnixSettingRow(
                title = stringResource(R.string.omnix_copy_phone),
                subtitle = stringResource(R.string.omnix_copy_phone_body) + "\n" + dateOf(state.phoneAt),
                icon = OmnixOnDeviceLineIcon
            )
            OmnixGroupDivider(afterIcon = true)
            CloudCopyRow(state, enabled = !screen.busy) { pickCloud.launch(CLOUD_FILE) }
            if (state.cloudChosen) {
                OmnixGroupDivider(afterIcon = true)
                OmnixSettingRow(
                    title = stringResource(R.string.omnix_copy_cloud_off),
                    icon = OmnixCloseLineIcon,
                    onClick = onDisconnectCloud
                )
            }
        }

        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_copy_code))
        CopyCodeCard(screen.code, onShowCode, onCodeSaved, ownPasswordEnabled = !screen.busy) { changingPassword = true }

        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_copy_restore_section))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_copy_restore),
                subtitle = stringResource(R.string.omnix_copy_restore_body),
                icon = OmnixRefreshLineIcon,
                chevron = true,
                enabled = !screen.busy,
                onClick = { pickCopy.launch(arrayOf("*/*")) }
            )
        }
    }

    if (changingPassword) {
        PasswordSheet(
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
        PasswordSheet(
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

/** Главное на экране: есть ли копия, когда сделана и кнопка сделать её сейчас. */
@Composable
private fun CopyStatus(state: MemoryCopyState, screen: CopyScreenState, onMakeNow: () -> Unit, onMessageShown: () -> Unit) {
    val latest = maxOf(state.phoneAt, state.cloudAt)
    val cloudBroken = state.cloudChosen && state.cloudFailed
    OmnixStatusCard(
        icon = OmnixShieldLineIcon,
        title = stringResource(
            when {
                !state.enabled -> R.string.omnix_copy_state_off
                latest > 0 -> R.string.omnix_copy_state_ok
                else -> R.string.omnix_copy_state_none
            }
        ),
        body = when {
            cloudBroken -> stringResource(R.string.omnix_copy_cloud_failed)
            latest > 0 -> stringResource(R.string.omnix_mem2_last_backup, dateOf(latest))
            else -> null
        },
        tone = when {
            cloudBroken -> OmnixTone.PROBLEM
            state.enabled && latest > 0 -> OmnixTone.READY
            else -> OmnixTone.WAITING
        }
    ) {
        OmnixPrimaryButton(
            text = stringResource(if (screen.busy) R.string.omnix_copy_busy else R.string.omnix_copy_now),
            onClick = onMakeNow,
            enabled = !screen.busy && state.enabled,
            modifier = Modifier.fillMaxWidth()
        )
        OmnixPresence(screen.message) { message ->
            val bad = message is CopyMessage.Made && message.outcome == MemoryCopies.Outcome.FAILED ||
                message is CopyMessage.Restored && message.result is BackupMessage.Failed
            OmnixHint(
                text = textOf(message),
                color = if (bad) OmnixTheme.colors.stateError else OmnixTheme.colors.textPrimary,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .clickable(onClick = onMessageShown)
            )
        }
    }
}

@Composable
private fun CloudCopyRow(state: MemoryCopyState, enabled: Boolean, onChoose: () -> Unit) {
    val explanation = stringResource(
        when {
            !state.cloudChosen -> R.string.omnix_copy_cloud_none
            state.cloudFailed -> R.string.omnix_copy_cloud_failed
            else -> R.string.omnix_copy_cloud_on
        }
    )
    OmnixSettingRow(
        title = stringResource(R.string.omnix_copy_cloud),
        subtitle = if (state.cloudChosen) explanation + "\n" + dateOf(state.cloudAt) else explanation,
        icon = OmnixCloudLineIcon,
        enabled = enabled,
        // Пока место не выбрано, строка зовёт к действию; потом — тихая стрелка.
        action = if (state.cloudChosen) null else stringResource(R.string.omnix_copy_choose),
        chevron = state.cloudChosen,
        onClick = onChoose
    )
}

@Composable
private fun CopyCodeCard(
    code: String?,
    onShow: () -> Unit,
    onSaved: () -> Unit,
    ownPasswordEnabled: Boolean,
    onOwnPassword: () -> Unit
) {
    OmnixSettingsGroup {
        OmnixSettingRow(
            title = stringResource(R.string.omnix_copy_code_show),
            subtitle = stringResource(R.string.omnix_copy_code_body),
            icon = OmnixKeyLineIcon,
            chevron = code == null,
            onClick = if (code == null) onShow else null
        )
        if (code != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(OmnixTheme.spacing.sm)
            ) {
                SelectionContainer {
                    Text(
                        text = code,
                        style = OmnixTheme.typography.body.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
                        color = OmnixTheme.colors.textPrimary,
                        textAlign = TextAlign.Center
                    )
                }
                OmnixSecondaryButton(
                    text = stringResource(R.string.omnix_copy_code_saved),
                    onClick = onSaved,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        OmnixGroupDivider(afterIcon = true)
        OmnixSettingRow(
            title = stringResource(R.string.omnix_copy_own_password),
            icon = OmnixEditLineIcon,
            chevron = true,
            enabled = ownPasswordEnabled,
            onClick = onOwnPassword
        )
    }
}

@Composable
private fun dateOf(at: Long): String =
    if (at > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at)) else stringResource(R.string.omnix_copy_state_none)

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

/** Пароль файла: при создании копии его просят дважды, при открытии — один раз и видимым. */
@Composable
private fun PasswordSheet(title: String, body: String, repeat: Boolean, onDismiss: () -> Unit, onPassword: (CharArray) -> Unit) {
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

@Composable
private fun backupMessage(msg: BackupMessage): String = when (msg) {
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
