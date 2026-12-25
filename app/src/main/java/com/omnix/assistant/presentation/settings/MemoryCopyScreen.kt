package com.omnix.assistant.presentation.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import com.omnix.assistant.presentation.components.OmnixDownloadLineIcon
import com.omnix.assistant.presentation.components.OmnixEditLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixKeyLineIcon
import com.omnix.assistant.presentation.components.OmnixMoonLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixRefreshLineIcon
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixShieldLineIcon
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.OmnixTuneLineIcon
import com.omnix.assistant.presentation.components.conceal
import com.omnix.assistant.presentation.components.reveal
import com.omnix.assistant.presentation.design.OmnixTheme
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

/** Раздел «Я → Сохранение памяти»: виден каждому, а не только админу. */
const val SECTION_MEMORY_COPY = "memory_copy"

private const val CLOUD_FILE = "omnix-memory.omnixmem"
private const val SAVED_COPIES = "content://com.android.externalstorage.documents/document/primary%3ADownload%2FOMNIX"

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
    var more by rememberSaveable { mutableStateOf(false) }
    val motion = OmnixTheme.motion
    val pickCloud = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) onCloud(uri)
    }
    val pickCopy = rememberLauncherForActivityResult(OpenSavedCopy()) { uri -> restoring = uri }
    val chooseCloud = { pickCloud.launch(CLOUD_FILE) }

    SectionScaffold(stringResource(R.string.omnix_copy_title), modifier, onBack) {
        NextStepCard(
            state = state,
            screen = screen,
            onStep = { step ->
                when (step) {
                    CopyStep.TURN_ON -> onEnabled(true)
                    CopyStep.SAVE, CopyStep.RETRY_CLOUD -> onMakeNow()
                    CopyStep.WRITE_KEY -> if (screen.code == null) onShowCode() else onCodeSaved()
                    CopyStep.ADD_CLOUD -> chooseCloud()
                    CopyStep.NOTHING -> Unit
                }
            },
            onMessageShown = onMessageShown
        )

        Spacer(Modifier.height(OmnixTheme.spacing.lg))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_copy_restore),
                subtitle = stringResource(R.string.omnix_copy_restore_body),
                icon = OmnixRefreshLineIcon,
                chevron = true,
                enabled = !screen.busy,
                onClick = { pickCopy.launch(arrayOf("*/*")) }
            )
            OmnixGroupDivider(afterIcon = true)
            OmnixSettingRow(
                title = stringResource(R.string.omnix_copy_more),
                icon = OmnixTuneLineIcon,
                chevron = !more,
                onClick = { more = !more }
            )
        }

        AnimatedVisibility(more, enter = motion.reveal(), exit = motion.conceal()) {
            Column {
                Spacer(Modifier.height(OmnixTheme.spacing.lg))
                MoreAboutCopy(
                    state = state,
                    screen = screen,
                    onEnabled = onEnabled,
                    onMakeNow = onMakeNow,
                    onChooseCloud = chooseCloud,
                    onDisconnectCloud = onDisconnectCloud,
                    onShowCode = onShowCode,
                    onOwnPassword = { changingPassword = true }
                )
            }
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

/** Что человеку сделать дальше. Экран всегда предлагает одно действие, а не список настроек. */
internal enum class CopyStep { TURN_ON, SAVE, WRITE_KEY, RETRY_CLOUD, ADD_CLOUD, NOTHING }

/** Ключ раньше Google: без записанного ключа копию не открыть, где бы она ни лежала. */
internal fun nextCopyStep(state: MemoryCopyState): CopyStep = when {
    !state.enabled -> CopyStep.TURN_ON
    state.phoneAt == 0L && state.cloudAt == 0L -> CopyStep.SAVE
    !state.codeSaved -> CopyStep.WRITE_KEY
    state.cloudChosen && state.cloudFailed -> CopyStep.RETRY_CLOUD
    !state.cloudChosen -> CopyStep.ADD_CLOUD
    else -> CopyStep.NOTHING
}

/** Главное на экране: сохранена ли память и единственная кнопка — следующий шаг. */
@Composable
private fun NextStepCard(state: MemoryCopyState, screen: CopyScreenState, onStep: (CopyStep) -> Unit, onMessageShown: () -> Unit) {
    val step = nextCopyStep(state)
    val (title, body, action) = when (step) {
        CopyStep.TURN_ON -> Triple(R.string.omnix_copy_step_on, R.string.omnix_copy_step_on_body, R.string.omnix_copy_step_on_action)
        CopyStep.SAVE -> Triple(R.string.omnix_copy_step_save, R.string.omnix_copy_step_save_body, R.string.omnix_copy_step_save_action)
        CopyStep.WRITE_KEY -> Triple(
            R.string.omnix_copy_step_key,
            R.string.omnix_copy_step_key_body,
            if (screen.code == null) R.string.omnix_copy_code_show else R.string.omnix_copy_code_saved
        )
        CopyStep.RETRY_CLOUD -> Triple(R.string.omnix_copy_step_retry, R.string.omnix_copy_cloud_failed, R.string.omnix_copy_step_retry_action)
        CopyStep.ADD_CLOUD -> Triple(R.string.omnix_copy_step_cloud, R.string.omnix_copy_step_cloud_body, R.string.omnix_copy_step_cloud_action)
        CopyStep.NOTHING -> Triple(R.string.omnix_copy_step_done, R.string.omnix_copy_step_done_body, null)
    }
    OmnixStatusCard(
        icon = OmnixShieldLineIcon,
        title = stringResource(title),
        body = stringResource(body),
        tone = when (step) {
            CopyStep.RETRY_CLOUD -> OmnixTone.PROBLEM
            CopyStep.ADD_CLOUD, CopyStep.NOTHING -> OmnixTone.READY
            else -> OmnixTone.WAITING
        }
    ) {
        OmnixPresence(screen.code.takeIf { step == CopyStep.WRITE_KEY }) { CopyKey(it) }
        OmnixPresence(action) { label ->
            OmnixPrimaryButton(
                text = stringResource(if (screen.busy) R.string.omnix_copy_busy else label),
                onClick = { onStep(step) },
                enabled = !screen.busy,
                modifier = Modifier.fillMaxWidth()
            )
        }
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

/** Ключ крупно: его переписывают на бумагу. */
@Composable
private fun CopyKey(code: String) {
    SelectionContainer {
        Text(
            text = code,
            style = OmnixTheme.typography.body.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 22.sp),
            color = OmnixTheme.colors.textPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = OmnixTheme.spacing.sm)
        )
    }
}

/** Для тех, кому нужно больше: где лежит копия, ещё раз ключ, свой пароль, выключить. */
@Composable
private fun MoreAboutCopy(
    state: MemoryCopyState,
    screen: CopyScreenState,
    onEnabled: (Boolean) -> Unit,
    onMakeNow: () -> Unit,
    onChooseCloud: () -> Unit,
    onDisconnectCloud: () -> Unit,
    onShowCode: () -> Unit,
    onOwnPassword: () -> Unit
) {
    val keyIsAbove = nextCopyStep(state) == CopyStep.WRITE_KEY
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
            title = stringResource(R.string.omnix_copy_now),
            icon = OmnixDownloadLineIcon,
            enabled = !screen.busy && state.enabled,
            onClick = onMakeNow
        )
        OmnixGroupDivider(afterIcon = true)
        OmnixSettingRow(
            title = stringResource(R.string.omnix_copy_phone),
            subtitle = stringResource(R.string.omnix_copy_phone_body) + "\n" + dateOf(state.phoneAt),
            icon = OmnixOnDeviceLineIcon
        )
        OmnixGroupDivider(afterIcon = true)
        OmnixSettingRow(
            title = stringResource(R.string.omnix_copy_cloud),
            subtitle = if (state.cloudChosen) stringResource(R.string.omnix_copy_cloud_on) + "\n" + dateOf(state.cloudAt) else null,
            icon = OmnixCloudLineIcon,
            enabled = !screen.busy,
            chevron = true,
            onClick = onChooseCloud
        )
        if (state.cloudChosen) {
            OmnixGroupDivider(afterIcon = true)
            OmnixSettingRow(
                title = stringResource(R.string.omnix_copy_cloud_off),
                icon = OmnixCloseLineIcon,
                onClick = onDisconnectCloud
            )
        }
        if (!keyIsAbove) {
            OmnixGroupDivider(afterIcon = true)
            OmnixSettingRow(
                title = stringResource(R.string.omnix_copy_code_show),
                icon = OmnixKeyLineIcon,
                chevron = screen.code == null,
                onClick = if (screen.code == null) onShowCode else null
            )
            OmnixPresence(screen.code) { CopyKey(it) }
        }
        OmnixGroupDivider(afterIcon = true)
        OmnixSettingRow(
            title = stringResource(R.string.omnix_copy_own_password),
            icon = OmnixEditLineIcon,
            chevron = true,
            enabled = !screen.busy,
            onClick = onOwnPassword
        )
    }
}

/** Выбор файла открывается сразу в «Загрузки» → OMNIX: искать папку не нужно. */
private class OpenSavedCopy : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(SAVED_COPIES))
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
