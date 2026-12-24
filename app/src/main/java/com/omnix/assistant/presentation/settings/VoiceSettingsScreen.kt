package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixBatteryLineIcon
import com.omnix.assistant.presentation.components.OmnixBellLineIcon
import com.omnix.assistant.presentation.components.OmnixBoltLineIcon
import com.omnix.assistant.presentation.components.OmnixChatBubbleLineIcon
import com.omnix.assistant.presentation.components.OmnixHeadphonesLineIcon
import com.omnix.assistant.presentation.components.OmnixInfoLineIcon
import com.omnix.assistant.presentation.components.OmnixMailLineIcon
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixSegments
import com.omnix.assistant.presentation.components.OmnixSpeedLineIcon
import com.omnix.assistant.presentation.components.OmnixTuneLineIcon
import com.omnix.assistant.presentation.components.OmnixVibrationLineIcon
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme
import kotlin.math.abs

/**
 * Voice settings (§25, §42).
 *
 * Everything the old app scattered across a 774-line preferences screen —
 * speech rate, pitch, wake sensitivity, background execution, automations —
 * lives here, phrased as things a person wants rather than as parameters.
 * Voice works only with OMNIX earbuds connected (14.12), so there is no
 * headset-only switch any more:
 *
 *  - "Speaking speed", not `speechRate = 1.0f`
 *  - "Keep OMNIX listening in the background", not "foreground service"
 *
 * One card per topic — listening, the answer, messages, protocols — with the
 * same icon rows as Me. What still needs the person's action carries a pill
 * («Включить»), what already works says so in plain words.
 */
@Composable
fun VoiceSettingsScreen(
    speechRate: Float,
    wakeSensitivity: Float,
    listeningActive: Boolean,
    haptics: Boolean,
    automationCount: Int,
    modifier: Modifier = Modifier,
    wakeWordEnabled: Boolean = false,
    backgroundAllowed: Boolean = false,
    onBack: (() -> Unit)? = null,
    onSpeechRateChange: (Float) -> Unit = {},
    onWakeSensitivityChange: (Float) -> Unit = {},
    onWakeWordEnabledChange: (Boolean) -> Unit = {},
    onListeningChange: (Boolean) -> Unit = {},
    onHapticsChange: (Boolean) -> Unit = {},
    onOpenBackgroundSettings: () -> Unit = {},
    onOpenAutomations: () -> Unit = {},
    messagesAccess: Boolean = false,
    announceMessages: Boolean = true,
    onOpenNotificationAccess: () -> Unit = {},
    onAnnounceMessagesChange: (Boolean) -> Unit = {},
    smsAccess: Boolean = false,
    onRequestSmsAccess: () -> Unit = {},
    mailEmail: String? = null,
    onOpenMail: () -> Unit = {},
    /** Установленные мессенджеры, которые OMNIX будет читать («Telegram, WhatsApp»). */
    installedMessengers: String? = null,
    /** Доступ открывали, а он так и не включился: Android 13+ серым прячет переключатель. */
    showRestrictedHint: Boolean = false,
    onOpenAppInfo: () -> Unit = {}
) {
    SectionScaffold(stringResource(R.string.omnix_voice_title), modifier, onBack) {
        ListeningCard(
            listeningActive = listeningActive,
            wakeWordEnabled = wakeWordEnabled,
            wakeSensitivity = wakeSensitivity,
            backgroundAllowed = backgroundAllowed,
            onListeningChange = onListeningChange,
            onWakeWordEnabledChange = onWakeWordEnabledChange,
            onWakeSensitivityChange = onWakeSensitivityChange,
            onOpenBackgroundSettings = onOpenBackgroundSettings
        )

        // «Голосовые ответы» убраны: тумблер сохранялся, но озвучку никто
        // не проверял — OMNIX всегда отвечает голосом.
        OmnixSettingsSectionHeader(stringResource(R.string.omnix_voice_answer))
        OmnixSettingsGroup {
            OmnixSettingRow(title = stringResource(R.string.omnix_voice_speaking_speed), icon = OmnixSpeedLineIcon)
            SpeedSegments(rate = speechRate, onSelect = onSpeechRateChange)
            OmnixGroupDivider(afterIcon = true)
            OmnixToggleRow(
                title = stringResource(R.string.omnix_voice_haptics),
                subtitle = stringResource(R.string.omnix_voice_haptics_body),
                icon = OmnixVibrationLineIcon,
                checked = haptics,
                onCheckedChange = onHapticsChange
            )
        }

        OmnixSettingsSectionHeader(stringResource(R.string.omnix_messages_title))
        MessagesCard(
            messagesAccess = messagesAccess,
            installedMessengers = installedMessengers,
            showRestrictedHint = showRestrictedHint,
            announceMessages = announceMessages,
            smsAccess = smsAccess,
            mailEmail = mailEmail,
            onOpenNotificationAccess = onOpenNotificationAccess,
            onOpenAppInfo = onOpenAppInfo,
            onAnnounceMessagesChange = onAnnounceMessagesChange,
            onRequestSmsAccess = onRequestSmsAccess,
            onOpenMail = onOpenMail
        )

        Spacer(Modifier.height(OmnixTheme.spacing.xl))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_voice_automations),
                subtitle = stringResource(R.string.omnix_protocols_subtitle),
                value = if (automationCount > 0) automationCount.toString() else null,
                icon = OmnixBoltLineIcon,
                chevron = true,
                onClick = onOpenAutomations
            )
        }
    }
}

/**
 * «Только с наушниками» не тумблер: голос всегда работает лишь с подключёнными
 * наушниками OMNIX (решение владельца 14.12).
 */
@Composable
private fun ListeningCard(
    listeningActive: Boolean,
    wakeWordEnabled: Boolean,
    wakeSensitivity: Float,
    backgroundAllowed: Boolean,
    onListeningChange: (Boolean) -> Unit,
    onWakeWordEnabledChange: (Boolean) -> Unit,
    onWakeSensitivityChange: (Float) -> Unit,
    onOpenBackgroundSettings: () -> Unit
) {
    OmnixSettingsGroup {
        OmnixToggleRow(
            title = stringResource(R.string.omnix_voice_listening),
            subtitle = stringResource(R.string.omnix_voice_listening_body),
            icon = OmnixMicLineIcon,
            checked = listeningActive,
            onCheckedChange = onListeningChange
        )
        OmnixGroupDivider(afterIcon = true)
        // Пишет сразу в wakeword.enabled — тот же ключ, который движок читает
        // на старте прослушивания.
        OmnixToggleRow(
            title = stringResource(R.string.omnix_voice_wake_word),
            subtitle = stringResource(R.string.omnix_voice_wake_word_body),
            icon = OmnixVoiceLineIcon,
            checked = wakeWordEnabled,
            onCheckedChange = onWakeWordEnabledChange
        )
        OmnixGroupDivider(afterIcon = true)
        // Сохраняется на каждом изменении; без фразы вызова не имеет смысла.
        OmnixSliderRow(
            title = stringResource(R.string.omnix_voice_sensitivity),
            value = wakeSensitivity,
            valueLabel = sensitivityLabel(wakeSensitivity),
            valueRange = 0f..1f,
            onValueChange = onWakeSensitivityChange,
            icon = OmnixTuneLineIcon,
            enabled = wakeWordEnabled,
            ends = stringResource(R.string.omnix_sensitivity_end_low) to stringResource(R.string.omnix_sensitivity_end_high)
        )
        OmnixGroupDivider(afterIcon = true)
        OmnixSettingRow(
            title = stringResource(R.string.omnix_voice_background),
            subtitle = stringResource(R.string.omnix_voice_background_body),
            value = if (backgroundAllowed) stringResource(R.string.omnix_voice_background_allowed) else null,
            icon = OmnixBatteryLineIcon,
            action = if (backgroundAllowed) null else stringResource(R.string.omnix_voice_background_action),
            onClick = onOpenBackgroundSettings
        )
    }
}

/** Мессенджеры, SMS и почта голосом: у каждого канала видно, подключён он или нет. */
@Composable
private fun MessagesCard(
    messagesAccess: Boolean,
    installedMessengers: String?,
    showRestrictedHint: Boolean,
    announceMessages: Boolean,
    smsAccess: Boolean,
    mailEmail: String?,
    onOpenNotificationAccess: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onAnnounceMessagesChange: (Boolean) -> Unit,
    onRequestSmsAccess: () -> Unit,
    onOpenMail: () -> Unit
) {
    val on = stringResource(R.string.omnix_messages_access_on)
    val turnOn = stringResource(R.string.omnix_messages_access_off)
    OmnixSettingsGroup {
        OmnixSettingRow(
            title = stringResource(R.string.omnix_messages_access),
            subtitle = when {
                installedMessengers == null -> stringResource(R.string.omnix_messages_access_body)
                messagesAccess -> stringResource(R.string.omnix_messages_connected_apps, installedMessengers)
                else -> stringResource(R.string.omnix_messages_found_apps, installedMessengers)
            },
            value = if (messagesAccess) on else null,
            icon = OmnixBellLineIcon,
            action = if (messagesAccess) null else turnOn,
            onClick = onOpenNotificationAccess
        )
        if (!messagesAccess && showRestrictedHint) {
            OmnixGroupDivider(afterIcon = true)
            OmnixSettingRow(
                title = stringResource(R.string.omnix_messages_restricted_title),
                subtitle = stringResource(R.string.omnix_messages_restricted_body),
                icon = OmnixInfoLineIcon,
                chevron = true,
                onClick = onOpenAppInfo
            )
        }
        if (messagesAccess) {
            OmnixGroupDivider(afterIcon = true)
            OmnixToggleRow(
                title = stringResource(R.string.omnix_messages_announce),
                subtitle = stringResource(R.string.omnix_messages_announce_body),
                icon = OmnixHeadphonesLineIcon,
                checked = announceMessages,
                onCheckedChange = onAnnounceMessagesChange
            )
        }
        // Весь ящик SMS (READ_SMS) — не только новые уведомления.
        OmnixGroupDivider(afterIcon = true)
        OmnixSettingRow(
            title = stringResource(R.string.omnix_messages_sms),
            subtitle = stringResource(R.string.omnix_messages_sms_body),
            value = if (smsAccess) on else null,
            icon = OmnixChatBubbleLineIcon,
            action = if (smsAccess) null else turnOn,
            onClick = if (smsAccess) null else onRequestSmsAccess
        )
        // Весь почтовый ящик по паролю приложения (IMAP).
        OmnixGroupDivider(afterIcon = true)
        OmnixSettingRow(
            title = stringResource(R.string.omnix_mail_title),
            subtitle = mailEmail ?: stringResource(R.string.omnix_mail_body),
            icon = OmnixMailLineIcon,
            action = if (mailEmail == null) stringResource(R.string.omnix_mail_connect) else null,
            chevron = mailEmail != null,
            onClick = onOpenMail
        )
    }
}

/** Медленнее, обычная, быстрее: три сегмента вместо ползунка. */
@Composable
private fun SpeedSegments(rate: Float, onSelect: (Float) -> Unit) {
    val options = listOf(
        SPEED_SLOW to stringResource(R.string.omnix_level_low),
        SPEED_NORMAL to stringResource(R.string.omnix_level_normal),
        SPEED_FAST to stringResource(R.string.omnix_level_high)
    )
    OmnixSegments(
        options = options,
        selected = options.minBy { (value, _) -> abs(value - rate) }.first,
        onSelect = onSelect,
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)
    )
}

private const val SPEED_SLOW = 0.8f
private const val SPEED_NORMAL = 1.0f
private const val SPEED_FAST = 1.3f

/**
 * Turns a raw float into a word.
 *
 * A slider that reports "1.35" tells the user nothing; "Faster" does. The
 * underlying value stays continuous — only the label is quantised.
 */
@Composable
private fun sensitivityLabel(value: Float): String {
    return stringResource(
        when {
            value < 0.2f -> R.string.omnix_sensitivity_lowest
            value < 0.4f -> R.string.omnix_sensitivity_low
            value < 0.6f -> R.string.omnix_sensitivity_normal
            value < 0.8f -> R.string.omnix_sensitivity_high
            else -> R.string.omnix_sensitivity_highest
        }
    )
}
