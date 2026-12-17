package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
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
 * Stage 5: each concept cluster is an [OmnixSettingsGroup] — the same
 * grouped cards as Me — with inset rows and hairline insets.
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
        OmnixSettingsSectionHeader(stringResource(R.string.omnix_voice_listening))
        OmnixSettingsGroup {
            OmnixToggleRow(
                title = stringResource(R.string.omnix_voice_listening),
                subtitle = stringResource(R.string.omnix_voice_listening_body),
                checked = listeningActive,
                onCheckedChange = onListeningChange,
                inset = true
            )
            OmnixGroupDivider()
            // Мастер-выключатель wake-word (план пересборки фронта 2026-09-26):
            // пишет immediate в wakeword.enabled — тот же ключ, который движок
            // читает на старте прослушивания. Чувствительность без него не имеет
            // смысла, поэтому тумблер стоит первым в группе.
            OmnixToggleRow(
                title = stringResource(R.string.omnix_voice_wake_word),
                subtitle = stringResource(R.string.omnix_voice_wake_word_body),
                checked = wakeWordEnabled,
                onCheckedChange = onWakeWordEnabledChange,
                inset = true
            )
            // «Только с наушниками» больше не тумблер: голос всегда работает лишь
            // с подключёнными наушниками OMNIX (решение владельца 14.12).
            OmnixGroupDivider()
            OmnixSliderRow(
                title = stringResource(R.string.omnix_voice_sensitivity),
                value = wakeSensitivity,
                valueLabel = levelLabel(wakeSensitivity, 0f, 1f),
                valueRange = 0f..1f,
                // Сохраняется на каждом изменении (onWakeWordSensitivityChanged);
                // общий «сохранить всё» здесь не нужен.
                onValueChange = onWakeSensitivityChange,
                inset = true
            )
            OmnixGroupDivider()
            OmnixSettingRow(
                title = stringResource(R.string.omnix_voice_background),
                subtitle = stringResource(R.string.omnix_voice_background_body),
                value = stringResource(
                    if (backgroundAllowed) {
                        R.string.omnix_voice_background_allowed
                    } else {
                        R.string.omnix_voice_background_action
                    }
                ),
                inset = true,
                chevron = true,
                onClick = onOpenBackgroundSettings
            )
        }

        OmnixSettingsSectionHeader(stringResource(R.string.omnix_voice_title))
        // «Трафарет»: скорость речи — три сегмента вместо ползунка.
        Text(
            text = stringResource(R.string.omnix_voice_speaking_speed),
            style = OmnixTheme.typography.body,
            color = OmnixTheme.colors.textPrimary,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        SpeedSegments(rate = speechRate, onSelect = onSpeechRateChange)
        Spacer(Modifier.height(12.dp))
        // «Голосовые ответы» убраны: тумблер сохранялся, но озвучку никто
        // не проверял — OMNIX всегда отвечает голосом.
        OmnixSettingsGroup {
            OmnixToggleRow(
                title = stringResource(R.string.omnix_voice_haptics),
                subtitle = stringResource(R.string.omnix_voice_haptics_body),
                checked = haptics,
                onCheckedChange = onHapticsChange,
                inset = true
            )
        }

        // Мессенджеры голосом: доступ к уведомлениям и «пишет первым» в наушниках.
        OmnixSettingsSectionHeader(stringResource(R.string.omnix_messages_title))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_messages_access),
                subtitle = when {
                    installedMessengers == null -> stringResource(R.string.omnix_messages_access_body)
                    messagesAccess -> stringResource(R.string.omnix_messages_connected_apps, installedMessengers)
                    else -> stringResource(R.string.omnix_messages_found_apps, installedMessengers)
                },
                value = stringResource(
                    if (messagesAccess) R.string.omnix_messages_access_on else R.string.omnix_messages_access_off
                ),
                inset = true,
                chevron = true,
                onClick = onOpenNotificationAccess
            )
            if (!messagesAccess && showRestrictedHint) {
                OmnixGroupDivider()
                OmnixSettingRow(
                    title = stringResource(R.string.omnix_messages_restricted_title),
                    subtitle = stringResource(R.string.omnix_messages_restricted_body),
                    value = stringResource(R.string.omnix_messages_open_app_info),
                    inset = true,
                    chevron = true,
                    onClick = onOpenAppInfo
                )
            }
            if (messagesAccess) {
                OmnixGroupDivider()
                OmnixToggleRow(
                    title = stringResource(R.string.omnix_messages_announce),
                    subtitle = stringResource(R.string.omnix_messages_announce_body),
                    checked = announceMessages,
                    onCheckedChange = onAnnounceMessagesChange,
                    inset = true
                )
            }
            // Весь ящик SMS (READ_SMS) — не только новые уведомления.
            OmnixGroupDivider()
            OmnixSettingRow(
                title = stringResource(R.string.omnix_messages_sms),
                subtitle = stringResource(R.string.omnix_messages_sms_body),
                value = stringResource(
                    if (smsAccess) R.string.omnix_messages_access_on else R.string.omnix_messages_access_off
                ),
                inset = true,
                chevron = !smsAccess,
                onClick = if (smsAccess) null else onRequestSmsAccess
            )
            // Весь почтовый ящик по паролю приложения (IMAP).
            OmnixGroupDivider()
            OmnixSettingRow(
                title = stringResource(R.string.omnix_mail_title),
                subtitle = mailEmail ?: stringResource(R.string.omnix_mail_body),
                value = stringResource(if (mailEmail != null) R.string.omnix_mail_on else R.string.omnix_mail_connect),
                inset = true,
                chevron = true,
                onClick = onOpenMail
            )
        }

        OmnixSettingsSectionHeader(stringResource(R.string.omnix_voice_automations))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_voice_automations),
                subtitle = if (automationCount == 0) {
                    stringResource(R.string.omnix_voice_automations_empty)
                } else {
                    null
                },
                value = if (automationCount > 0) automationCount.toString() else null,
                inset = true,
                chevron = true,
                onClick = onOpenAutomations
            )
        }
    }
}

/** Slow / normal / fast: the chosen segment is a raised card on a filled track. */
@Composable
private fun SpeedSegments(rate: Float, onSelect: (Float) -> Unit) {
    val colors = OmnixTheme.colors
    val options = listOf(
        SPEED_SLOW to R.string.omnix_level_low,
        SPEED_NORMAL to R.string.omnix_level_normal,
        SPEED_FAST to R.string.omnix_level_high
    )
    val current = options.minBy { (value, _) -> abs(value - rate) }.first
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceFilled, RoundedCornerShape(16.dp))
            .padding(4.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        options.forEach { (value, label) ->
            val selected = value == current
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .background(if (selected) colors.surface else Color.Transparent, RoundedCornerShape(12.dp))
                    .selectable(selected = selected, role = Role.RadioButton) { onSelect(value) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(label),
                    style = OmnixTheme.typography.subheadline.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                    ),
                    color = if (selected) colors.textPrimary else colors.textSecondary,
                    maxLines = 1
                )
            }
        }
    }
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
private fun levelLabel(value: Float, min: Float, max: Float): String {
    val normalised = ((value - min) / (max - min)).coerceIn(0f, 1f)
    return stringResource(
        when {
            normalised < 0.2f -> R.string.omnix_level_lowest
            normalised < 0.4f -> R.string.omnix_level_low
            normalised < 0.6f -> R.string.omnix_level_normal
            normalised < 0.8f -> R.string.omnix_level_high
            else -> R.string.omnix_level_highest
        }
    )
}
