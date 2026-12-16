package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.agent.messages.mail.MailProviders
import com.omnix.assistant.presentation.design.OmnixTheme

/**
 * Почта: адрес и пароль приложения (не основной пароль). Сохраняется только
 * после удачного входа на сервер; подключённый ящик можно отключить.
 * Сервер спрашивается, только если домен незнакомый.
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

    var email by rememberSaveable { mutableStateOf("") }
    // Пароль не переживает пересоздание экрана: в сохранённом состоянии ему не место.
    var password by remember { mutableStateOf("") }
    var server by rememberSaveable { mutableStateOf("") }
    val askServer = MailProviders.isValidEmail(email) && MailProviders.knownHost(email) == null

    AlertDialog(
        onDismissRequest = { if (!state.checking) onDismiss() },
        title = { Text(stringResource(R.string.omnix_mail_dialog_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(R.string.omnix_mail_dialog_body),
                    style = OmnixTheme.typography.caption,
                    color = OmnixTheme.colors.textSecondary
                )
                Spacer(Modifier.height(8.dp))
                OmnixTextFieldRow(
                    title = stringResource(R.string.omnix_mail_email),
                    value = email,
                    onValueChange = { email = it.trim() },
                    placeholder = "name@gmail.com",
                    isError = state.error == MailUiError.EMAIL,
                    errorText = stringResource(R.string.omnix_mail_error_email)
                )
                OmnixTextFieldRow(
                    title = stringResource(R.string.omnix_mail_password),
                    value = password,
                    onValueChange = { password = it },
                    isError = state.error == MailUiError.PASSWORD,
                    errorText = stringResource(R.string.omnix_mail_error_password),
                    visualTransformation = PasswordVisualTransformation()
                )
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
                onClick = { onConnect(email, password, if (askServer) server else "") },
                enabled = !state.checking && email.isNotBlank() && password.isNotBlank()
            ) {
                Text(stringResource(if (state.checking) R.string.omnix_mail_checking else R.string.omnix_mail_connect))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.checking) { Text(stringResource(R.string.omnix_cancel)) }
        }
    )
}
