package com.omnix.assistant.presentation.settings

import android.accounts.AccountManager
import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.omnix.assistant.R
import com.omnix.assistant.agent.messages.mail.MailProviders
import com.omnix.assistant.agent.messages.mail.MailSetup
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixPill
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixSheetAction
import com.omnix.assistant.presentation.components.OmnixTextButton
import com.omnix.assistant.presentation.design.OmnixTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Почта в несколько касаний:
 *  1. «Выбрать аккаунт Google» — адрес берётся из аккаунтов телефона, печатать не нужно;
 *  2. «Создать пароль» — сразу открывается страница паролей приложений у Google
 *     (Mail.ru, Яндекса), где человек уже вошёл;
 *  3. человек копирует пароль и возвращается — OMNIX сам вставляет его из буфера
 *     и подключает почту.
 * Сохраняется только после удачного входа на сервер. Незнакомый домен — как раньше,
 * с полем сервера.
 */
@Composable
fun MailConnectDialog(
    state: MailUiState,
    onConnect: (email: String, password: String, server: String) -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit
) {
    val connected = state.connectedEmail
    if (connected != null) {
        OmnixSheet(
            onDismiss = onDismiss,
            title = stringResource(R.string.omnix_mail_title),
            message = stringResource(R.string.omnix_mail_connected_body, connected)
        ) {
            OmnixPrimaryButton(
                text = stringResource(R.string.omnix_mail_done),
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            )
            OmnixSheetAction(
                text = stringResource(R.string.omnix_mail_disconnect),
                onClick = onDisconnect,
                danger = true,
                icon = OmnixCloseLineIcon
            )
        }
        return
    }

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var email by rememberSaveable { mutableStateOf("") }
    // Пароль не переживает пересоздание экрана: в сохранённом состоянии ему не место.
    var password by remember { mutableStateOf("") }
    var server by rememberSaveable { mutableStateOf("") }
    var pasted by remember { mutableStateOf(false) }
    // Буфер читаем только после того, как сами открыли страницу пароля, а не на каждом возврате.
    var waitingForPassword by rememberSaveable { mutableStateOf(false) }
    var resumes by remember { mutableIntStateOf(0) }

    val validEmail = MailProviders.isValidEmail(email)
    val askServer = validEmail && MailProviders.knownHost(email) == null
    val passwordUrl = if (validEmail) MailSetup.appPasswordUrl(email) else null
    val twoStepUrl = if (validEmail) MailSetup.twoStepUrl(email) else null

    fun connect(secret: String = password) {
        if (!state.checking && validEmail && secret.isNotBlank()) {
            onConnect(email, secret, if (askServer) server else "")
        }
    }

    fun pasteFromClipboard(auto: Boolean) {
        val found = MailSetup.appPasswordFromClipboard(clipboard.getText()?.text, email)
        if (found != null) {
            password = found
            pasted = true
            waitingForPassword = false
            if (auto) connect(found)
        } else if (!auto) {
            // «Вставить» вручную: кладём как есть, человек поправит.
            clipboard.getText()?.text?.trim()?.takeIf { it.length <= 64 && '\n' !in it }?.let { password = it }
        }
    }

    val pickAccount = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.let { email = it.trim() }
        }
    }

    fun open(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumes++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(resumes) {
        if (!waitingForPassword || resumes == 0) return@LaunchedEffect
        // Android 10+ отдаёт буфер только окну в фокусе: даём окну его получить.
        delay(CLIPBOARD_FOCUS_DELAY_MS)
        pasteFromClipboard(auto = true)
    }

    OmnixSheet(
        onDismiss = { if (!state.checking) onDismiss() },
        title = stringResource(R.string.omnix_mail_dialog_title)
    ) {
        if (!validEmail) {
            OmnixPrimaryButton(
                text = stringResource(R.string.omnix_mail_pick_google),
                onClick = {
                    runCatching {
                        pickAccount.launch(
                            AccountManager.newChooseAccountIntent(null, null, arrayOf(GOOGLE_ACCOUNT_TYPE), null, null, null, null)
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
        OmnixTextFieldRow(
            title = stringResource(R.string.omnix_mail_email),
            value = email,
            onValueChange = { email = it.trim() },
            placeholder = "name@gmail.com",
            isError = state.error == MailUiError.EMAIL,
            errorText = stringResource(R.string.omnix_mail_error_email)
        )
        if (passwordUrl != null) {
            OmnixHint(stringResource(R.string.omnix_mail_steps_body))
            OmnixSecondaryButton(
                text = stringResource(R.string.omnix_mail_make_password),
                onClick = {
                    waitingForPassword = true
                    open(passwordUrl)
                },
                modifier = Modifier.fillMaxWidth()
            )
            if (twoStepUrl != null) {
                OmnixTextButton(text = stringResource(R.string.omnix_mail_two_step), onClick = { open(twoStepUrl) })
            }
        } else if (validEmail) {
            OmnixHint(stringResource(R.string.omnix_mail_dialog_body))
        }
        if (validEmail) {
            OmnixTextFieldRow(
                title = stringResource(R.string.omnix_mail_password),
                subtitle = if (pasted) stringResource(R.string.omnix_mail_pasted) else null,
                value = password,
                onValueChange = { password = it; pasted = false },
                isError = state.error == MailUiError.PASSWORD,
                errorText = stringResource(R.string.omnix_mail_error_password),
                visualTransformation = PasswordVisualTransformation(),
                trailing = {
                    OmnixPill(
                        text = stringResource(R.string.omnix_mail_paste),
                        onClick = { pasteFromClipboard(auto = false) },
                        modifier = Modifier.padding(end = 8.dp)
                    )
                }
            )
        }
        if (askServer || state.error == MailUiError.SERVER) {
            OmnixTextFieldRow(
                title = stringResource(R.string.omnix_mail_server),
                value = server,
                onValueChange = { server = it.trim() },
                placeholder = MailProviders.guessHost(email).orEmpty(),
                isError = state.error == MailUiError.SERVER,
                errorText = stringResource(R.string.omnix_mail_error_server)
            )
        }
        val problem = when (state.error) {
            MailUiError.AUTH -> R.string.omnix_mail_error_auth
            MailUiError.NETWORK -> R.string.omnix_mail_error_network
            MailUiError.PROTOCOL -> R.string.omnix_mail_error_protocol
            else -> null
        }
        OmnixPresence(problem) { OmnixHint(stringResource(it), color = OmnixTheme.colors.stateError) }
        if (validEmail) {
            Spacer(Modifier.height(8.dp))
            OmnixPrimaryButton(
                text = stringResource(if (state.checking) R.string.omnix_mail_checking else R.string.omnix_mail_connect),
                onClick = { connect() },
                enabled = !state.checking && password.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

private const val GOOGLE_ACCOUNT_TYPE = "com.google"
private const val CLIPBOARD_FOCUS_DELAY_MS = 400L
