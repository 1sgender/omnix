package com.omnix.assistant.presentation.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationInstance
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material.ripple.RippleTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance

/**
 * Насколько элемент нажат: 0 — покой, 1 — палец на нём.
 *
 * Быстрый тап в списке приходит парой «нажал и отпустил» в одном кадре; по одному состоянию
 * «нажато» отклика не было бы видно, поэтому и такой тап сначала доходит до [TAP_PEAK].
 */
@Composable
internal fun rememberPressLevel(source: InteractionSource): Animatable<Float, AnimationVector1D> {
    val level = remember(source) { Animatable(0f) }
    val spring = OmnixTheme.motion.press
    LaunchedEffect(source, spring) {
        source.interactions.filterIsInstance<PressInteraction>().collectLatest { press ->
            if (press is PressInteraction.Press) {
                level.animateTo(1f, spring.spec())
            } else {
                if (press is PressInteraction.Release && level.value < TAP_PEAK) level.animateTo(TAP_PEAK, tween(TAP_MS))
                level.animateTo(0f, spring.spec())
            }
        }
    }
    return level
}

/**
 * Отклик на касание вместо ряби Material: строка подсвечивается сразу и мягко гаснет, как в iOS.
 * Тема подставляет его всем нажимаемым элементам, поэтому отклик одинаков во всём приложении.
 */
internal class OmnixTouchHighlight(private val color: Color) : Indication {

    @Composable
    override fun rememberUpdatedInstance(interactionSource: InteractionSource): IndicationInstance {
        val press = rememberPressLevel(interactionSource)
        val focused = interactionSource.collectIsFocusedAsState()
        return remember(interactionSource, press, color) { Highlight(press, focused, color) }
    }

    private class Highlight(
        private val press: Animatable<Float, AnimationVector1D>,
        private val focused: State<Boolean>,
        private val color: Color
    ) : IndicationInstance {
        override fun ContentDrawScope.drawIndication() {
            drawContent()
            val level = maxOf(press.value.coerceIn(0f, 1f), if (focused.value) 1f else 0f)
            if (level > 0f) drawRect(color, alpha = level * HIGHLIGHT_ALPHA)
        }
    }

    override fun equals(other: Any?): Boolean = other is OmnixTouchHighlight && other.color == color

    override fun hashCode(): Int = color.hashCode()
}

/** Кнопки Material под пальцем сжимаются пружиной; рябь поверх неё лишняя. Фокус и наведение видны как прежде. */
internal object OmnixQuietRipple : RippleTheme {
    @Composable
    override fun defaultColor(): Color = OmnixTheme.colors.textPrimary

    @Composable
    override fun rippleAlpha(): RippleAlpha =
        RippleAlpha(draggedAlpha = 0.08f, focusedAlpha = 0.12f, hoveredAlpha = 0.06f, pressedAlpha = 0f)
}

private const val TAP_PEAK = 0.8f
private const val TAP_MS = 60
private const val HIGHLIGHT_ALPHA = 0.08f
