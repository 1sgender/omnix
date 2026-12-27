package com.omnix.assistant.presentation.components

import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import com.omnix.assistant.presentation.design.OmnixTheme
import kotlin.math.pow

/**
 * Живой голос бегущими штрихами: новый вырастает справа, прежние уходят влево и тают. Тишина —
 * ряд точек, поэтому видно, что микрофон открыт. При «Убрать анимацию» штрихи не бегут, а только
 * меняют высоту.
 */
@Composable
fun OmnixVoiceWave(level: () -> Float, listening: Boolean, modifier: Modifier = Modifier) {
    val ink = OmnixTheme.colors.textPrimary
    val still = OmnixTheme.reducedMotion
    val loudness by rememberUpdatedState(level)
    val trail = remember { VoiceTrail() }
    // Меняется каждый кадр и читается только при рисовании: экран не пересобирается.
    var frame by remember { mutableIntStateOf(0) }
    LaunchedEffect(listening) {
        var last = 0L
        while (listening) {
            withInfiniteAnimationFrameMillis { now ->
                if (last != 0L) trail.advance(now - last, loudness())
                last = now
                frame++
            }
        }
    }
    Spacer(
        modifier.drawBehind {
            frame
            val bar = BAR.toPx()
            val pitch = bar + GAP.toPx()
            val drift = if (still) 1f else trail.drift
            var index = 0
            var x = size.width - bar / 2 - (drift - 1f) * pitch
            while (x > 0f) {
                // Самый правый штрих ещё растёт, поэтому не появляется рывком.
                val grown = if (index == 0) drift else 1f
                val height = if (still) trail.now * STILL_SHAPE[index % STILL_SHAPE.size] else trail.at(index) * grown
                val half = (size.height - bar) / 2 * height
                val fade = (x / (size.width * FADE_SHARE)).coerceIn(0f, 1f)
                drawLine(
                    color = ink.copy(alpha = fade * (QUIET_ALPHA + (1f - QUIET_ALPHA) * height)),
                    start = Offset(x, size.height / 2 - half),
                    end = Offset(x, size.height / 2 + half),
                    strokeWidth = bar,
                    cap = StrokeCap.Round
                )
                index++
                x -= pitch
            }
        }
    )
}

/** Последние громкости голоса; [at] (0) — самая новая. */
internal class VoiceTrail {
    private val heights = FloatArray(CAPACITY)
    private var newest = 0
    private var passed = 0L

    /** Громкость сейчас, уже в долях высоты. */
    var now = 0f
        private set

    /** Какая часть шага до следующего штриха прошла. */
    val drift: Float get() = passed / STEP_MS.toFloat()

    fun at(index: Int): Float = if (index >= CAPACITY) 0f else heights[(newest - index + CAPACITY) % CAPACITY]

    fun advance(elapsedMs: Long, level: Float) {
        now = height(level)
        // Телефон задумался или экран был погашен: пропущенное не догоняем.
        passed += elapsedMs.coerceIn(0L, STEP_MS)
        if (passed >= STEP_MS) {
            passed -= STEP_MS
            newest = (newest + 1) % CAPACITY
            heights[newest] = now
        } else {
            heights[newest] = maxOf(heights[newest], now)
        }
    }

    companion object {
        const val STEP_MS = 80L
        private const val CAPACITY = 160
        private const val FLOOR = 0.04f
        private const val LOUD = 0.6f

        /** Тихая речь видна, а шорох остаётся точкой. */
        fun height(level: Float): Float = ((level - FLOOR) / (LOUD - FLOOR)).coerceIn(0f, 1f).pow(0.7f)
    }
}

private val BAR = 3.dp
private val GAP = 3.dp
private const val QUIET_ALPHA = 0.45f
private const val FADE_SHARE = 0.35f
private val STILL_SHAPE = floatArrayOf(0.45f, 0.8f, 0.6f, 1f, 0.7f, 0.9f, 0.5f)
