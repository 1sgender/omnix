package com.omnix.assistant.presentation.firstrun

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.presentation.design.OmnixTheme

/**
 * Точки прогресса онбординга (мок 2026-09-24): три вехи, активная — брендовый
 * синий и растянута в капсулу, пройденные и будущие — нейтральные. Несёт
 * смысл «шаг 1 из 3» вместо прежнего подчёркивания под логотипом.
 *
 * Для скринридера весь ряд — одна метка «Шаг N из M»: отдельные точки —
 * декорация, озвучивать их по одной — шум.
 */
@Composable
internal fun OnboardingProgressDots(
    total: Int,
    active: Int,
    modifier: Modifier = Modifier
) {
    val colors = OmnixTheme.colors
    val spacing = OmnixTheme.spacing
    val a11y = stringResource(R.string.omnix_onboarding_step_a11y, active + 1, total)

    Row(
        modifier = modifier.clearAndSetSemantics { contentDescription = a11y },
        horizontalArrangement = Arrangement.spacedBy(spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(total) { index ->
            // Калибровка по моку: активная точка — светлая капсула (синий
            // живёт на кольце), пройденные и будущие — нейтральные.
            val color by animateColorAsState(
                when {
                    index == active -> colors.textPrimary
                    index < active -> colors.textTertiary
                    else -> colors.actionSecondaryBorder
                },
                tween(OmnixTheme.motion.contentFadeMs),
                label = "onboardingDot"
            )
            // Капсула перетекает к следующей точке: прошлая сжимается, новая вытягивается.
            val width by animateDpAsState(
                if (index == active) ACTIVE_WIDTH else DOT_HEIGHT,
                OmnixTheme.motion.snappy.spec(Dp.VisibilityThreshold),
                label = "onboardingDotWidth"
            )
            Box(Modifier.size(width, DOT_HEIGHT).background(color, CircleShape))
        }
    }
}

private val DOT_HEIGHT = 6.dp
private val ACTIVE_WIDTH = 20.dp
