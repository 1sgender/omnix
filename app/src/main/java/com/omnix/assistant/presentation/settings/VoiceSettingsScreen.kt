package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixLayersLineIcon
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixSegments
import com.omnix.assistant.presentation.components.OmnixSpeedLineIcon
import com.omnix.assistant.presentation.components.OmnixTuneLineIcon
import com.omnix.assistant.presentation.components.OmnixVibrationLineIcon
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
import kotlin.math.abs

/**
 * «Голос»: как OMNIX слышит и как отвечает. Голос работает только с подключёнными наушниками
 * OMNIX (решение владельца 14.12), поэтому тумблера «только с наушниками» нет. Работа в фоне —
 * в «Разрешениях», сообщения и почта — в своём разделе.
 */
@Composable
fun VoiceSettingsScreen(
    speechRate: Float,
    wakeSensitivity: Float,
    listeningActive: Boolean,
    haptics: Boolean,
    modifier: Modifier = Modifier,
    wakeWordEnabled: Boolean = false,
    capsuleEnabled: Boolean = true,
    canShowOverApps: Boolean = true,
    onBack: (() -> Unit)? = null,
    onSpeechRateChange: (Float) -> Unit = {},
    onWakeSensitivityChange: (Float) -> Unit = {},
    onWakeWordEnabledChange: (Boolean) -> Unit = {},
    onCapsuleEnabledChange: (Boolean) -> Unit = {},
    onListeningChange: (Boolean) -> Unit = {},
    onHapticsChange: (Boolean) -> Unit = {}
) {
    SectionScaffold(stringResource(R.string.omnix_voice_title), modifier, onBack) {
        ListeningCard(
            listeningActive = listeningActive,
            wakeWordEnabled = wakeWordEnabled,
            wakeSensitivity = wakeSensitivity,
            onListeningChange = onListeningChange,
            onWakeWordEnabledChange = onWakeWordEnabledChange,
            onWakeSensitivityChange = onWakeSensitivityChange
        )

        // «Голосовые ответы» убраны: тумблер сохранялся, но озвучку никто
        // не проверял — OMNIX всегда отвечает голосом.
        OmnixSettingsSectionHeader(stringResource(R.string.omnix_voice_answer))
        OmnixSettingsGroup {
            OmnixSettingRow(title = stringResource(R.string.omnix_voice_speaking_speed), icon = OmnixSpeedLineIcon)
            SpeedSegments(rate = speechRate, onSelect = onSpeechRateChange)
            OmnixGroupDivider(afterIcon = true)
            CapsuleRow(capsuleEnabled, canShowOverApps, onCapsuleEnabledChange)
            OmnixGroupDivider(afterIcon = true)
            OmnixToggleRow(
                title = stringResource(R.string.omnix_voice_haptics),
                subtitle = stringResource(R.string.omnix_voice_haptics_body),
                icon = OmnixVibrationLineIcon,
                checked = haptics,
                onCheckedChange = onHapticsChange
            )
        }
    }
}

/** Капсула поверх приложений. Без разрешения Android её не показать — тогда нажатие открывает это разрешение. */
@Composable
private fun CapsuleRow(enabled: Boolean, allowed: Boolean, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    OmnixToggleRow(
        title = stringResource(R.string.omnix_voice_capsule),
        subtitle = stringResource(if (allowed) R.string.omnix_voice_capsule_body else R.string.omnix_voice_capsule_access),
        icon = OmnixLayersLineIcon,
        checked = enabled && allowed,
        onCheckedChange = { on ->
            onChange(on)
            if (on && !allowed) openOverlaySettings(context)
        }
    )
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
    onListeningChange: (Boolean) -> Unit,
    onWakeWordEnabledChange: (Boolean) -> Unit,
    onWakeSensitivityChange: (Float) -> Unit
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
