package com.omnix.assistant.presentation.settings

import android.Manifest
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
import com.omnix.assistant.presentation.components.OmnixBellLineIcon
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
    var smsAccess by remember { mutableStateOf(context.isGranted(Manifest.permission.READ_SMS)) }
    var mailDialog by remember { mutableStateOf(false) }
    // Открывали доступ, вернулись, а он выключен: показываем, как снять ограничение Android.
    var askedAccess by rememberSaveable { mutableStateOf(false) }
    var restrictedHint by rememberSaveable { mutableStateOf(false) }
    val refresh = {
        access = OmnixNotificationListener.isEnabled(context)
        if (askedAccess && !access) restrictedHint = true
        smsAccess = context.isGranted(Manifest.permission.READ_SMS)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }
    val requestPermissions = rememberPermissionRequest(onResult = refresh)

    MessagesScreen(
        state = MessagesUiState(
            access = access,
            messengers = messengers,
            restrictedHint = restrictedHint,
            announce = announce,
            smsAccess = smsAccess,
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
        onRequestSms = { requestPermissions(listOf(Manifest.permission.READ_SMS)) },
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
    val smsAccess: Boolean = false,
    val mailEmail: String? = null
)

/** Мессенджеры, SMS и почта голосом: у каждого канала видно, подключён он или нет. */
@Composable
fun MessagesScreen(
    state: MessagesUiState,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onOpenAccess: () -> Unit = {},
    onOpenAppInfo: () -> Unit = {},
    onAnnounceChange: (Boolean) -> Unit = {},
    onRequestSms: () -> Unit = {},
    onOpenMail: () -> Unit = {}
) {
    val on = stringResource(R.string.omnix_messages_access_on)
    val turnOn = stringResource(R.string.omnix_messages_access_off)
    SectionScaffold(
        stringResource(R.string.omnix_messages_title),
        modifier,
        onBack,
        intro = stringResource(R.string.omnix_messages_intro)
    ) {
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_messages_access),
                subtitle = when {
                    state.messengers == null -> stringResource(R.string.omnix_messages_access_body)
                    state.access -> stringResource(R.string.omnix_messages_connected_apps, state.messengers)
                    else -> stringResource(R.string.omnix_messages_found_apps, state.messengers)
                },
                value = if (state.access) on else null,
                icon = OmnixBellLineIcon,
                action = if (state.access) null else turnOn,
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
            // Весь ящик SMS (READ_SMS), а не только новые уведомления.
            OmnixSettingRow(
                title = stringResource(R.string.omnix_messages_sms),
                subtitle = stringResource(R.string.omnix_messages_sms_body),
                value = if (state.smsAccess) on else null,
                icon = OmnixChatBubbleLineIcon,
                action = if (state.smsAccess) null else turnOn,
                onClick = if (state.smsAccess) null else onRequestSms
            )
            // Весь почтовый ящик по паролю приложения (IMAP).
            OmnixGroupDivider(afterIcon = true)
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
