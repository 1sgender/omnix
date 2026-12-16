package com.omnix.assistant.presentation.settings

import android.accounts.AccountManager
import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.omnix.assistant.presentation.design.OmnixTheme
import kotlinx.coroutines.delay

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
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.omnix_mail_title)) },
            text = { Text(stringResource(R.string.omnix_mail_connected_body, connected)) },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.omnix_mail_done)) }
            },
            dismissButton = {
                TextButton(onClick = onDisconnect) { Text(stringResource(R.string.omnix_mail_disconnect)) }
            }
        )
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

    AlertDialog(
        onDismissRequest = { if (!state.checking) onDismiss() },
        title = { Text(stringResource(R.string.omnix_mail_dialog_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (!validEmail) {
                    Button(
                        onClick = {
                            runCatching {
                                pickAccount.launch(
                                    AccountManager.newChooseAccountIntent(
                                        null, null, arrayOf(GOOGLE_ACCOUNT_TYPE), null, null, null, null
                                    )
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(stringResource(R.string.omnix_mail_pick_google)) }
                    Spacer(Modifier.height(8.dp))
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
                    Text(
                        text = stringResource(R.string.omnix_mail_steps_body),
                        style = OmnixTheme.typography.caption,
                        color = OmnixTheme.colors.textSecondary
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            waitingForPassword = true
                            open(passwordUrl)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(stringResource(R.string.omnix_mail_make_password)) }
                    if (twoStepUrl != null) {
                        TextButton(onClick = { open(twoStepUrl) }) {
                            Text(
                                text = stringResource(R.string.omnix_mail_two_step),
                                style = OmnixTheme.typography.caption
                            )
                        }
                    }
                } else if (validEmail) {
                    Text(
                        text = stringResource(R.string.omnix_mail_dialog_body),
                        style = OmnixTheme.typography.caption,
                        color = OmnixTheme.colors.textSecondary
                    )
                }
                if (validEmail) {
                    Spacer(Modifier.height(8.dp))
                    OmnixTextFieldRow(
                        title = stringResource(R.string.omnix_mail_password),
                        subtitle = if (pasted) stringResource(R.string.omnix_mail_pasted) else null,
                        value = password,
                        onValueChange = { password = it; pasted = false },
                        isError = state.error == MailUiError.PASSWORD,
                        errorText = stringResource(R.string.omnix_mail_error_password),
                        visualTransformation = PasswordVisualTransformation(),
                        trailing = {
                            OutlinedButton(onClick = { pasteFromClipboard(auto = false) }) {
                                Text(stringResource(R.string.omnix_mail_paste))
                            }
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
                val failure = when (state.error) {
                    MailUiError.AUTH -> R.string.omnix_mail_error_auth
                    MailUiError.NETWORK -> R.string.omnix_mail_error_network
                    MailUiError.PROTOCOL -> R.string.omnix_mail_error_protocol
                    else -> null
                }
                if (failure != null) {
                    Text(
                        text = stringResource(failure),
                        style = OmnixTheme.typography.caption,
                        color = OmnixTheme.colors.stateError
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { connect() },
                enabled = !state.checking && validEmail && password.isNotBlank()
            ) {
                Text(stringResource(if (state.checking) R.string.omnix_mail_checking else R.string.omnix_mail_connect))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.checking) { Text(stringResource(R.string.omnix_cancel)) }
        }
    )
}

private const val GOOGLE_ACCOUNT_TYPE = "com.google"
private const val CLIPBOARD_FOCUS_DELAY_MS = 400L
