package com.omnix.assistant.presentation.gate

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.firstrun.OmnixRingMark
import kotlin.math.PI
import kotlin.math.sin

/**
 * Знак OMNIX как пара наушников: пока их нет, половинки разведены и ищут друг друга, а от них
 * расходятся круги; наушники найдены — половинки сходятся в целый знак.
 */
@Composable
internal fun EarbudsGateMark(step: EarbudsGateStep, modifier: Modifier = Modifier) {
    val colors = OmnixTheme.colors
    val searching = step == EarbudsGateStep.CONNECT || step == EarbudsGateStep.CHECKING
    val wave = if (searching && !OmnixTheme.reducedMotion) searchWave() else 0f
    val apart by animateFloatAsState(
        targetValue = when (step) {
            EarbudsGateStep.BIND, EarbudsGateStep.OPEN -> 0f
            EarbudsGateStep.CHECKING -> CLOSE_APART
            else -> FAR_APART
        },
        animationSpec = tween(OmnixTheme.motion.stateTransitionMs, easing = OmnixTheme.motion.standard),
        label = "gateApart"
    )

    Box(modifier = modifier.size(MARK_AREA), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = Stroke(width = RING_STROKE.toPx())
            val outer = size.minDimension / 2f - stroke.width
            drawCircle(colors.textPrimary.copy(alpha = GROUND_ALPHA), radius = outer * INNER_RING, style = stroke)
            if (wave > 0f) {
                repeat(WAVES) { i ->
                    val p = (wave + i.toFloat() / WAVES) % 1f
                    drawCircle(
                        color = colors.textPrimary.copy(alpha = WAVE_ALPHA * (1f - p)),
                        radius = outer * (INNER_RING + (1f - INNER_RING) * p),
                        style = stroke
                    )
                }
            }
        }
        OmnixRingMark(
            width = 72.dp,
            height = 80.dp,
            spread = apart + if (searching) DRIFT * sin(wave * 2f * PI.toFloat()) else 0f
        )
    }
}

@Composable
private fun searchWave(): Float {
    val phase by rememberInfiniteTransition(label = "gateSearch").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(OmnixTheme.motion.breathingCycleMs, easing = LinearEasing)),
        label = "gateWave"
    )
    return phase
}

private val MARK_AREA = 220.dp
private val RING_STROKE = 1.5.dp
private const val INNER_RING = 0.62f
private const val WAVES = 2
private const val GROUND_ALPHA = 0.14f
private const val WAVE_ALPHA = 0.22f
private const val FAR_APART = 0.55f
private const val CLOSE_APART = 0.2f
private const val DRIFT = 0.12f
