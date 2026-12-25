package com.omnix.assistant.presentation.components

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import com.omnix.assistant.presentation.design.LocalReducedMotion
import com.omnix.assistant.presentation.design.rememberPressLevel

/**
 * Apple-style press feedback (§29: response, not decor).
 *
 * Content settles to `pressedScale` on touch-down and springs back with a
 * small overshoot on release — the "fluid" iOS button feel. Collapses to a
 * no-op under reduced motion.
 */
fun Modifier.omnixPressScale(
    interactionSource: InteractionSource,
    pressedScale: Float = 0.97f
): Modifier = composed {
    if (LocalReducedMotion.current) return@composed Modifier
    val level = rememberPressLevel(interactionSource)
    graphicsLayer {
        val scale = 1f - (1f - pressedScale) * level.value
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Кнопка со своим фоном: под пальцем сжимается целиком, вместе с фоном и рамкой. Ставится в
 * цепочке до размера, фона и рамки — всё, что после неё, движется вместе с кнопкой.
 */
fun Modifier.omnixTap(
    shape: Shape = CircleShape,
    pressedScale: Float = 0.92f,
    enabled: Boolean = true,
    role: Role? = null,
    onClickLabel: String? = null,
    onClick: () -> Unit
): Modifier = composed {
    val touch = remember { MutableInteractionSource() }
    Modifier
        .omnixPressScale(touch, pressedScale)
        .clip(shape)
        .clickable(touch, LocalIndication.current, enabled, onClickLabel, role, onClick)
}
