package com.omnix.assistant.presentation.overlay

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenRunStep
import com.omnix.assistant.agent.tools.accessibility.screen.ScreenStep
import com.omnix.assistant.presentation.components.OmnixHairline
import com.omnix.assistant.presentation.components.OmnixIconButton
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.omnixArrive
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.home.MarkMode
import com.omnix.assistant.presentation.home.drawMark
import kotlin.math.max
import kotlin.math.sin

/**
 * Капсула поверх приложений: знак OMNIX, что он слышит или делает, и «Стоп».
 * Перед отправкой, удалением и оплатой вместо «Стоп» — «Отмена» и «Подтвердить».
 */
@Composable
fun Capsule(
    state: CapsuleState,
    level: () -> Float,
    onStop: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = OmnixTheme.colors
    val shape = RoundedCornerShape(CORNER)
    Column(
        modifier = modifier
            .fillMaxWidth()
            // Раскрывается от строки состояния; работу не задерживает — движется только картинка.
            .omnixArrive(origin = TransformOrigin(0.5f, 0f), fromScale = 0.8f, rise = 0.dp)
            .clip(shape)
            .background(colors.surface)
            .border(OmnixHairline, colors.actionSecondaryBorder, shape)
            .animateContentSize(tween(MOVE_MS))
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CapsuleMark(state.mark, level, colors.textPrimary, Modifier.size(MARK))
            // Меняется только вид текста, а не каждое новое слово: иначе строка мигала бы при речи.
            AnimatedContent(
                targetState = state,
                contentKey = { it.text::class to (it.text as? CapsuleText.Step)?.run?.number },
                transitionSpec = { fadeIn(tween(MOVE_MS)) togetherWith fadeOut(tween(MOVE_MS)) },
                label = "capsuleText",
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 6.dp)
            ) { shown -> CapsuleLine(shown) }
            if (!state.asksPermission) StopButton(onStop)
        }
        if (state.asksPermission) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp, end = 8.dp, bottom = 8.dp)
            ) {
                OmnixSecondaryButton(stringResource(R.string.omnix_cancel), onCancel, Modifier.weight(1f))
                OmnixPrimaryButton(stringResource(R.string.omnix_confirm_confirm), onConfirm, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun CapsuleLine(state: CapsuleState) {
    val words = state.text is CapsuleText.Words
    Column {
        Text(
            text = capsuleText(state.text),
            style = OmnixTheme.typography.callout,
            color = if (words) OmnixTheme.colors.textPrimary else OmnixTheme.colors.textSecondary,
            maxLines = if (state.asksPermission) QUESTION_LINES else SPEECH_LINES,
            overflow = TextOverflow.Ellipsis,
            // Чтение с экрана говорит вопрос, но не перебивает человека его же словами.
            modifier = if (state.asksPermission) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier
        )
        (state.text as? CapsuleText.Step)?.run?.takeIf { it.total > 1 }?.let { run ->
            Text(
                text = stringResource(R.string.omnix_onboarding_step_a11y, run.number, run.total),
                style = OmnixTheme.typography.caption,
                color = OmnixTheme.colors.textTertiary
            )
        }
    }
}

@Composable
private fun StopButton(onStop: () -> Unit) {
    val color = OmnixTheme.colors.textPrimary
    OmnixIconButton(onClick = onStop, contentDescription = stringResource(R.string.omnix_chat_stop)) {
        Canvas(Modifier.size(14.dp)) { drawRoundRect(color, cornerRadius = CornerRadius(3.dp.toPx())) }
    }
}

@Composable
private fun capsuleText(text: CapsuleText): String = when (text) {
    // Видны последние слова, а не начало длинной фразы: человек следит за тем, что говорит сейчас.
    is CapsuleText.Words -> if (text.text.length > TAIL_CHARS) "…" + text.text.takeLast(TAIL_CHARS).substringAfter(' ') else text.text
    CapsuleText.Listening -> stringResource(R.string.omnix_state_listening)
    CapsuleText.Thinking -> stringResource(R.string.omnix_state_thinking)
    CapsuleText.Speaking -> stringResource(R.string.omnix_state_speaking)
    is CapsuleText.Step -> stepText(text.run)
}

@Composable
private fun stepText(run: ScreenRunStep): String = when (val step = run.step) {
    is ScreenStep.Open ->
        if (step.search == null) stringResource(R.string.omnix_capsule_open, step.app)
        else stringResource(R.string.omnix_capsule_find, step.search)
    is ScreenStep.Tap -> stringResource(R.string.omnix_capsule_tap, step.labels.first())
    is ScreenStep.Pick -> stringResource(R.string.omnix_capsule_pick, step.number)
    is ScreenStep.Type, ScreenStep.Submit -> stringResource(R.string.omnix_capsule_type)
    is ScreenStep.Scroll -> stringResource(R.string.omnix_capsule_scroll)
    ScreenStep.Back, ScreenStep.Home, ScreenStep.Recents -> stringResource(R.string.omnix_capsule_go)
}

/** Знак «Трафарет» без диска и лучей: в капсуле он размером с букву, и живут только его половинки. */
@Composable
private fun CapsuleMark(mode: MarkMode, level: () -> Float, color: Color, modifier: Modifier = Modifier) {
    val currentLevel by rememberUpdatedState(level)
    val still = OmnixTheme.reducedMotion
    var time by remember { mutableFloatStateOf(0f) }
    var smooth by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(still) {
        if (still) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                time = (now - start) / NANOS_PER_SECOND
                smooth += (currentLevel().coerceIn(0f, 1f) - smooth) * LEVEL_SMOOTHING
            }
        }
    }
    Canvas(modifier) {
        val unit = size.minDimension / MARK_UNITS
        val (apart, open) = when (mode) {
            MarkMode.LISTEN -> 1f + 4f * smooth to 0f
            MarkMode.THINK -> (1f + sin(time * 4.4f)).let { 0.8f * it to 1.2f * it }
            MarkMode.SPEAK -> 0f to 4f * max(0f, sin(time * 8.1f)) * (0.6f + 0.4f * sin(time * 1.7f))
            MarkMode.IDLE -> 0f to 0f
        }
        translate(size.width / 2f, size.height / 2f) { drawMark(color, unit, apart, open) }
    }
}

private val CORNER = 28.dp
private val MARK = 32.dp
private const val MOVE_MS = 160
private const val SPEECH_LINES = 2
private const val QUESTION_LINES = 4
private const val TAIL_CHARS = 70
private const val MARK_UNITS = 72f
private const val NANOS_PER_SECOND = 1_000_000_000f
private const val LEVEL_SMOOTHING = 0.18f
