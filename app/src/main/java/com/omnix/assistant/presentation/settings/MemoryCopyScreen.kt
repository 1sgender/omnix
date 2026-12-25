package com.omnix.assistant.presentation.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.agent.memory.copy.MemoryCopies
import com.omnix.assistant.agent.memory.copy.MemoryCopyState
import com.omnix.assistant.agent.memory.v2.MemoryBackupCodec
import com.omnix.assistant.agent.memory.v2.MemoryBackupException
import com.omnix.assistant.presentation.account.SignInState
import com.omnix.assistant.presentation.account.SignInViewModel
import com.omnix.assistant.presentation.account.rememberGoogleSignIn
import com.omnix.assistant.presentation.components.OmnixDetails
import com.omnix.assistant.presentation.components.OmnixDownloadLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixPersonLineIcon
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixShieldLineIcon
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.OmnixTuneLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

/** Раздел «Я → Сохранение памяти»: виден каждому, а не только админу. */
const val SECTION_MEMORY_COPY = "memory_copy"

private const val SAVED_COPIES = "content://com.android.externalstorage.documents/document/primary%3ADownload%2FOMNIX"

@Composable
fun MemoryCopyRoute(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    viewModel: MemoryCopyViewModel = hiltViewModel(),
    account: SignInViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val screen by viewModel.screen.collectAsStateWithLifecycle()
    val signIn by account.state.collectAsStateWithLifecycle()
    val enter = rememberGoogleSignIn(signIn, account)
    MemoryCopyScreen(
        state = state,
        screen = screen,
        signIn = signIn,
        modifier = modifier,
        onBack = onBack,
        onEnabled = viewModel::setEnabled,
        onMakeNow = viewModel::makeNow,
        onSignIn = { again -> enter(state.account.takeIf { again }) },
        onRestore = viewModel::restore,
        onLockedClosed = viewModel::closeLocked,
        onMessageShown = {
            viewModel.clearMessage()
            account.seen()
        }
    )
}

@Composable
fun MemoryCopyScreen(
    state: MemoryCopyState,
    screen: CopyScreenState,
    modifier: Modifier = Modifier,
    signIn: SignInState = SignInState.Ready(),
    onBack: (() -> Unit)? = null,
    onEnabled: (Boolean) -> Unit = {},
    onMakeNow: () -> Unit = {},
    onSignIn: (again: Boolean) -> Unit = {},
    onRestore: (Uri, CharArray?) -> Unit = { _, _ -> },
    onLockedClosed: () -> Unit = {},
    onMessageShown: () -> Unit = {}
) {
    val busy = screen.busy || signIn is SignInState.Working || signIn is SignInState.Asking
    val step = nextCopyStep(state)

    SectionScaffold(stringResource(R.string.omnix_copy_title), modifier, onBack) {
        OmnixStatusCard(
            icon = OmnixShieldLineIcon,
            title = stringResource(step.title),
            body = stringResource(step.body),
            tone = when (step) {
                CopyStep.TURN_ON -> OmnixTone.WAITING
                CopyStep.SIGN_IN_AGAIN -> OmnixTone.PROBLEM
                CopyStep.NOTHING -> OmnixTone.READY
            },
            actions = step.action?.let { action ->
                {
                    OmnixPrimaryButton(
                        text = stringResource(if (busy) R.string.omnix_copy_busy else action),
                        onClick = { if (step == CopyStep.TURN_ON) onEnabled(true) else onSignIn(true) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        )
        OmnixPresence(noteOf(screen.message, signIn)) { note ->
            OmnixHint(
                text = note.text,
                color = if (note.bad) OmnixTheme.colors.stateError else OmnixTheme.colors.textPrimary,
                modifier = Modifier
                    .padding(top = OmnixTheme.spacing.sm)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .clickable(onClick = onMessageShown)
            )
        }

        Spacer(Modifier.height(OmnixTheme.spacing.lg))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_copy_account),
                subtitle = state.account,
                icon = OmnixPersonLineIcon,
                chevron = true,
                enabled = !busy,
                onClick = { onSignIn(false) }
            )
            OmnixGroupDivider(afterIcon = true)
            OmnixSettingRow(
                title = stringResource(R.string.omnix_copy_now),
                subtitle = dateOf(state.accountAt),
                icon = OmnixDownloadLineIcon,
                enabled = !busy && state.enabled,
                onClick = onMakeNow
            )
        }
        Spacer(Modifier.height(OmnixTheme.spacing.lg))
        MoreAboutCopy(state, busy, onEnabled, onRestore)
    }

    screen.locked?.let { file ->
        OldCodeSheet(onDismiss = onLockedClosed, onCode = { onRestore(file, it) })
    }
}

/** Что человеку сделать сейчас. Обычно — ничего: память сохраняется сама. */
internal enum class CopyStep(@StringRes val title: Int, @StringRes val body: Int, @StringRes val action: Int?) {
    TURN_ON(R.string.omnix_copy_step_on, R.string.omnix_copy_step_on_body, R.string.omnix_copy_step_on_action),
    SIGN_IN_AGAIN(R.string.omnix_copy_step_retry, R.string.omnix_copy_step_retry_body, R.string.omnix_copy_step_retry_action),
    NOTHING(R.string.omnix_copy_step_done, R.string.omnix_copy_step_done_body, null)
}

internal fun nextCopyStep(state: MemoryCopyState): CopyStep = when {
    !state.enabled -> CopyStep.TURN_ON
    state.account == null || state.accountLate -> CopyStep.SIGN_IN_AGAIN
    else -> CopyStep.NOTHING
}

/** Нужно редко: выключить сохранение или вернуть память из файла на телефоне. */
@Composable
private fun MoreAboutCopy(state: MemoryCopyState, busy: Boolean, onEnabled: (Boolean) -> Unit, onRestore: (Uri, CharArray?) -> Unit) {
    val pickCopy = rememberLauncherForActivityResult(OpenSavedCopy()) { uri -> uri?.let { onRestore(it, null) } }
    OmnixDetails(stringResource(R.string.omnix_copy_more), icon = OmnixTuneLineIcon) {
        OmnixToggleRow(
            title = stringResource(R.string.omnix_copy_enabled),
            subtitle = stringResource(R.string.omnix_copy_enabled_body),
            checked = state.enabled,
            onCheckedChange = onEnabled
        )
        OmnixSettingRow(
            title = stringResource(R.string.omnix_copy_restore),
            subtitle = stringResource(R.string.omnix_copy_phone_body) + "\n" + dateOf(state.phoneAt),
            chevron = true,
            enabled = !busy,
            onClick = { pickCopy.launch(arrayOf("*/*")) }
        )
    }
}

private class Note(val text: String, val bad: Boolean)

/** Итог последнего действия: входа или сохранения. */
@Composable
private fun noteOf(message: CopyMessage?, signIn: SignInState): Note? = when {
    signIn is SignInState.Ready && signIn.problem != null -> Note(stringResource(signIn.problem), bad = true)
    signIn is SignInState.Done && signIn.remembered -> Note(stringResource(R.string.omnix_copy_restored, signIn.facts, signIn.messages), bad = false)
    message == null -> null
    else -> Note(
        textOf(message),
        bad = message is CopyMessage.Made && message.outcome == MemoryCopies.Outcome.FAILED ||
            message is CopyMessage.Restored && message.result is BackupMessage.Failed
    )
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

/** Файл сохранён до входа в аккаунт: открывается только своим прежним кодом. */
@Composable
private fun OldCodeSheet(onDismiss: () -> Unit, onCode: (CharArray) -> Unit) {
    var code by remember { mutableStateOf("") }
    OmnixSheet(onDismiss = onDismiss, title = stringResource(R.string.omnix_copy_restore), message = stringResource(R.string.omnix_copy_enter_body)) {
        OmnixTextFieldRow(
            title = stringResource(R.string.omnix_mem2_password),
            value = code,
            onValueChange = { code = it }
        )
        Spacer(Modifier.height(OmnixTheme.spacing.sm))
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_mem2_continue),
            onClick = { onCode(code.toCharArray()) },
            enabled = code.length >= MemoryBackupCodec.MIN_PASSWORD,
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
