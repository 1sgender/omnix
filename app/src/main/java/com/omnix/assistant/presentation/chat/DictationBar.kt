package com.omnix.assistant.presentation.chat

import android.Manifest
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixVoiceWave
import com.omnix.assistant.presentation.components.omnixDimmed
import com.omnix.assistant.presentation.components.omnixTap
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.settings.isGranted
import com.omnix.assistant.presentation.settings.rememberPermissionRequest
import com.omnix.assistant.voice.audio.Haptics

/** Чем поле ввода управляет голосовым вводом; [level] — громкость голоса 0..1, читается при рисовании. */
data class DictationControls(
    val level: () -> Float = { 0f },
    val onStart: () -> Unit = {},
    val onFinish: () -> Unit = {},
    val onCancel: () -> Unit = {}
)

/**
 * Голосовой ввод вместе с разрешением на микрофон. Чат закрыли или свернули — микрофон
 * выключается, а сказанное остаётся в поле.
 */
@Composable
internal fun rememberDictationControls(dictation: ChatDictation): DictationControls {
    val context = LocalContext.current
    val ask = rememberPermissionRequest {
        if (context.isGranted(Manifest.permission.RECORD_AUDIO)) dictation.start()
    }
    LifecycleStartEffect(dictation) { onStopOrDispose { dictation.finish() } }
    return remember(dictation, ask) {
        DictationControls(
            level = { dictation.level.value },
            onStart = {
                if (context.isGranted(Manifest.permission.RECORD_AUDIO)) {
                    Haptics.tick(context)
                    dictation.start()
                } else {
                    ask(listOf(Manifest.permission.RECORD_AUDIO))
                }
            },
            onFinish = dictation::finish,
            onCancel = dictation::cancel
        )
    }
}

/** Низ поля во время голосового ввода: слева отмена, справа «Готово», между ними живой голос. */
@Composable
internal fun DictationBar(phase: DictationPhase, controls: DictationControls) {
    val colors = OmnixTheme.colors
    val cancel = stringResource(R.string.omnix_cancel)
    val listening = phase == DictationPhase.LISTENING
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .omnixTap(pressedScale = 0.86f, onClick = controls.onCancel)
                .size(ButtonSize)
                .border(1.dp, colors.border, CircleShape)
                .clearAndSetSemantics {
                    contentDescription = cancel
                    role = Role.Button
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(OmnixCloseLineIcon, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(18.dp))
        }
        OmnixVoiceWave(
            level = controls.level,
            listening = listening,
            modifier = Modifier.weight(1f).height(WaveHeight)
        )
        Box(
            modifier = Modifier
                .omnixTap(enabled = listening, role = Role.Button, onClick = controls.onFinish)
                .omnixDimmed(!listening)
                .height(ButtonSize)
                .background(colors.textPrimary)
                .padding(horizontal = 18.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = stringResource(R.string.omnix_result_done),
                style = OmnixTheme.typography.subheadline.copy(fontWeight = FontWeight.SemiBold),
                color = colors.background,
                maxLines = 1
            )
        }
    }
}

private val ButtonSize = 44.dp
private val WaveHeight = 32.dp
