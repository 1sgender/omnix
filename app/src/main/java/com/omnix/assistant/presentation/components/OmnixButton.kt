package com.omnix.assistant.presentation.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.omnix.assistant.presentation.design.OmnixTheme

/**
 * The OMNIX button system (§76).
 *
 * Three roles, no more:
 *  - [OmnixPrimaryButton]   one genuinely important action per screen;
 *  - [OmnixSecondaryButton] the alternative — Cancel, Manage, Later;
 *  - [OmnixTextButton]      quiet links — Learn more, View history.
 *
 * All of them satisfy the 44 dp minimum touch target (§57) even when the
 * visible shape is smaller, and answer touch with the iOS press-scale spring
 * ([omnixPressScale]) rather than a ripple.
 */
@Composable
fun OmnixPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    // Выключенное состояние можно калибровать под конкретный мок, не ломая
    // общий вид (по умолчанию — системные цвета кнопки).
    disabledContainerColor: Color = Color.Unspecified,
    disabledContentColor: Color = Color.Unspecified
) {
    val colors = OmnixTheme.colors
    val spacing = OmnixTheme.spacing
    val interactionSource = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        modifier = modifier
            .omnixPressScale(interactionSource)
            .defaultMinSize(minHeight = spacing.touchTarget),
        shape = RoundedCornerShape(OmnixTheme.radius.pill),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.actionPrimary,
            contentColor = colors.onActionPrimary,
            disabledContainerColor = if (disabledContainerColor == Color.Unspecified) {
                colors.surfaceElevated
            } else {
                disabledContainerColor
            },
            disabledContentColor = if (disabledContentColor == Color.Unspecified) {
                colors.textDisabled
            } else {
                disabledContentColor
            }
        ),
        contentPadding = PaddingValues(horizontal = spacing.xl, vertical = spacing.sm)
    ) {
        Text(text = text, style = OmnixTheme.typography.headline, textAlign = TextAlign.Center)
    }
}

@Composable
fun OmnixSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = OmnixTheme.colors
    val spacing = OmnixTheme.spacing
    val interactionSource = remember { MutableInteractionSource() }
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        modifier = modifier
            .omnixPressScale(interactionSource)
            .defaultMinSize(minHeight = spacing.touchTarget),
        shape = RoundedCornerShape(OmnixTheme.radius.pill),
        border = BorderStroke(OmnixHairline, colors.actionSecondaryBorder),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = colors.textPrimary,
            disabledContentColor = colors.textDisabled
        ),
        contentPadding = PaddingValues(horizontal = spacing.xl, vertical = spacing.sm)
    ) {
        Text(text = text, style = OmnixTheme.typography.headline, textAlign = TextAlign.Center)
    }
}

@Composable
fun OmnixTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = OmnixTheme.colors
    val spacing = OmnixTheme.spacing
    val interactionSource = remember { MutableInteractionSource() }
    TextButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        modifier = modifier
            .omnixPressScale(interactionSource, pressedScale = 0.98f)
            .defaultMinSize(minHeight = spacing.touchTarget),
        colors = ButtonDefaults.textButtonColors(
            contentColor = colors.textSecondary,
            disabledContentColor = colors.textDisabled
        ),
        contentPadding = PaddingValues(horizontal = spacing.md, vertical = spacing.xs)
    ) {
        Text(text = text, style = OmnixTheme.typography.subheadline, textAlign = TextAlign.Center)
    }
}

/** The single hairline width used by every OMNIX border and divider. */
val OmnixHairline: Dp = 1.dp
