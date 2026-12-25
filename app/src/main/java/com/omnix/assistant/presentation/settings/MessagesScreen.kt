package com.omnix.assistant.presentation.settings

import android.content.Context
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.messages.OmnixNotificationListener
import com.omnix.assistant.presentation.components.OmnixChatBubbleLineIcon
import com.omnix.assistant.presentation.components.OmnixHeadphonesLineIcon
import com.omnix.assistant.presentation.components.OmnixInfoLineIcon
import com.omnix.assistant.presentation.components.OmnixMailLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme

/** Раздел «Я → Сообщения и почта»: что OMNIX читает вслух и где отвечает голосом. */
const val SECTION_MESSAGES = "messages"

@Composable
fun MessagesRoute(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    viewModel: MessengerSettingsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val announce by viewModel.announce.collectAsStateWithLifecycle()
    val mail by viewModel.mail.collectAsStateWithLifecycle()
    val messengers = remember { installedMessengerNames(context) }
    var access by remember { mutableStateOf(OmnixNotificationListener.isEnabled(context)) }
    var mailDialog by remember { mutableStateOf(false) }
    // Открывали доступ, вернулись, а он выключен: показываем, как снять ограничение Android.
    var askedAccess by rememberSaveable { mutableStateOf(false) }
    var restrictedHint by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        access = OmnixNotificationListener.isEnabled(context)
        if (askedAccess && !access) restrictedHint = true
    }

    MessagesScreen(
        state = MessagesUiState(
            access = access,
            messengers = messengers,
            restrictedHint = restrictedHint,
            announce = announce,
            mailEmail = mail.connectedEmail
        ),
        modifier = modifier,
        onBack = onBack,
        onOpenAccess = {
            askedAccess = true
            OmnixNotificationListener.openSettings(context)
        },
        onOpenAppInfo = { openAppDetails(context) },
        onAnnounceChange = viewModel::setAnnounce,
        onOpenMail = {
            viewModel.clearMailError()
            mailDialog = true
        }
    )
    if (mailDialog) {
        MailConnectDialog(
            state = mail,
            onConnect = viewModel::connectMail,
            onDisconnect = viewModel::disconnectMail,
            onDismiss = { mailDialog = false }
        )
    }
}

data class MessagesUiState(
    /** Доступ к уведомлениям: без него OMNIX не видит мессенджеров. */
    val access: Boolean = false,
    /** Установленные мессенджеры, которые OMNIX умеет читать: «Telegram, WhatsApp». */
    val messengers: String? = null,
    /** Доступ открывали, а он так и не включился: Android 13+ серым прячет переключатель. */
    val restrictedHint: Boolean = false,
    val announce: Boolean = true,
    val mailEmail: String? = null
)

/** Мессенджеры и почта голосом. Доступ к SMS спрашивает сама команда «прочитай сообщения». */
@Composable
fun MessagesScreen(
    state: MessagesUiState,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onOpenAccess: () -> Unit = {},
    onOpenAppInfo: () -> Unit = {},
    onAnnounceChange: (Boolean) -> Unit = {},
    onOpenMail: () -> Unit = {}
) {
    SectionScaffold(stringResource(R.string.omnix_messages_title), modifier, onBack) {
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_messages_access),
                subtitle = when {
                    state.messengers == null -> stringResource(R.string.omnix_messages_access_body)
                    state.access -> stringResource(R.string.omnix_messages_connected_apps, state.messengers)
                    else -> stringResource(R.string.omnix_messages_found_apps, state.messengers)
                },
                value = if (state.access) stringResource(R.string.omnix_messages_access_on) else null,
                icon = OmnixChatBubbleLineIcon,
                action = if (state.access) null else stringResource(R.string.omnix_messages_access_off),
                onClick = onOpenAccess
            )
            if (!state.access && state.restrictedHint) {
                OmnixGroupDivider(afterIcon = true)
                OmnixSettingRow(
                    title = stringResource(R.string.omnix_messages_restricted_title),
                    subtitle = stringResource(R.string.omnix_messages_restricted_body),
                    icon = OmnixInfoLineIcon,
                    chevron = true,
                    onClick = onOpenAppInfo
                )
            }
            if (state.access) {
                OmnixGroupDivider(afterIcon = true)
                OmnixToggleRow(
                    title = stringResource(R.string.omnix_messages_announce),
                    subtitle = stringResource(R.string.omnix_messages_announce_body),
                    icon = OmnixHeadphonesLineIcon,
                    checked = state.announce,
                    onCheckedChange = onAnnounceChange
                )
            }
        }
        Spacer(Modifier.height(OmnixTheme.spacing.md))
        OmnixSettingsGroup {
            // Весь почтовый ящик по паролю приложения (IMAP).
            OmnixSettingRow(
                title = stringResource(R.string.omnix_mail_title),
                subtitle = state.mailEmail ?: stringResource(R.string.omnix_mail_body),
                icon = OmnixMailLineIcon,
                action = if (state.mailEmail == null) stringResource(R.string.omnix_mail_connect) else null,
                chevron = state.mailEmail != null,
                onClick = onOpenMail
            )
        }
    }
}

/** Установленные мессенджеры, которые OMNIX читает по уведомлениям: «Telegram, WhatsApp». */
private fun installedMessengerNames(context: Context): String? {
    val pm = context.packageManager
    return MessengerApp.values()
        .filter { it != MessengerApp.SMS }
        .filter { app -> app.packages.any { pkg -> runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess } }
        .joinToString(", ") { it.label }
        .ifEmpty { null }
}
