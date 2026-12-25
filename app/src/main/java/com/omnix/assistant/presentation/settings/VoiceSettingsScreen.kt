package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixCallLineIcon
import com.omnix.assistant.presentation.components.OmnixSegments
import com.omnix.assistant.presentation.components.OmnixSpeedLineIcon
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme
import kotlin.math.abs

/** «Голос»: как OMNIX говорит, откликается и переспрашивает. Чувствительность подбирает администратор. */
@Composable
fun VoiceSettingsScreen(
    speechRate: Float,
    wakeWordEnabled: Boolean,
    asksFirst: Boolean,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onSpeechRateChange: (Float) -> Unit = {},
    onWakeWordEnabledChange: (Boolean) -> Unit = {},
    onAsksFirstChange: (Boolean) -> Unit = {}
) {
    SectionScaffold(stringResource(R.string.omnix_voice_title), modifier, onBack) {
        OmnixSettingsGroup {
            OmnixSettingRow(title = stringResource(R.string.omnix_voice_speaking_speed), icon = OmnixSpeedLineIcon)
            SpeedSegments(rate = speechRate, onSelect = onSpeechRateChange)
        }
        Spacer(Modifier.height(OmnixTheme.spacing.md))
        OmnixSettingsGroup {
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
            OmnixToggleRow(
                title = stringResource(R.string.omnix_voice_ask_first),
                subtitle = stringResource(R.string.omnix_voice_ask_first_body),
                icon = OmnixCallLineIcon,
                checked = asksFirst,
                onCheckedChange = onAsksFirstChange
            )
        }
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
