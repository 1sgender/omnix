package com.omnix.assistant.presentation.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixChatBubbleLineIcon
import com.omnix.assistant.presentation.components.OmnixPersonLineIcon
import com.omnix.assistant.presentation.components.omnixPressScale
import com.omnix.assistant.presentation.design.OmnixSans
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.firstrun.OmnixRingMark

/**
 * The OMNIX tab bar: `Home | Chat | Me` (owner decision 2026-10-21; the
 * headphones moved to a Me row).
 *
 * Full width on the screen ground with a hairline on top; three equal tabs,
 * each an icon over a label. The active tab is lit; the stencil indicator (two
 * offset bars) glides to it, the leading bar first, the trailing one after it.
 * The rest are dimmed. Secondary screens keep their parent tab lit via
 * [tabForRoute]: OMNIX's modes keep Home, everything reached from Me keeps Me.
 */
@Composable
fun OmnixNavigationBar(
    currentTab: OmnixDestination?,
    onNavigate: (OmnixDestination) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = OmnixTheme.colors

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.background)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(colors.textPrimary.copy(alpha = 0.06f))
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, top = 4.dp, end = 8.dp)
                .navigationBarsPadding()
                .padding(bottom = 8.dp)
        ) {
            StencilIndicator(tab = OmnixDestination.primary.indexOf(currentTab), color = colors.textPrimary)
            Row(Modifier.fillMaxWidth()) {
                NavigationItem(
                    label = stringResource(R.string.omnix_nav_home),
                    selected = currentTab == OmnixDestination.Home,
                    onClick = { onNavigate(OmnixDestination.Home) },
                    modifier = Modifier.weight(1f)
                ) { tint ->
                    OmnixRingMark(
                        color = tint,
                        width = 22.dp,
                        height = 16.dp,
                        modifier = Modifier.clearAndSetSemantics {}
                    )
                }

                NavigationItem(
                    label = stringResource(R.string.omnix_nav_chat),
                    contentDescription = stringResource(R.string.omnix_a11y_open_chat),
                    selected = currentTab == OmnixDestination.Chat,
                    onClick = { onNavigate(OmnixDestination.Chat) },
                    modifier = Modifier.weight(1f)
                ) { tint -> TabIcon(OmnixChatBubbleLineIcon, tint) }

                NavigationItem(
                    label = stringResource(R.string.omnix_nav_me),
                    contentDescription = stringResource(R.string.omnix_a11y_open_settings),
                    selected = currentTab == OmnixDestination.Me,
                    onClick = { onNavigate(OmnixDestination.Me) },
                    modifier = Modifier.weight(1f)
                ) { tint -> TabIcon(OmnixPersonLineIcon, tint) }
            }
        }
    }
}

@Composable
private fun TabIcon(icon: ImageVector, tint: Color) {
    Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
}

@Composable
private fun NavigationItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    icon: @Composable (Color) -> Unit
) {
    val colors = OmnixTheme.colors
    val motion = OmnixTheme.motion
    val touch = remember { MutableInteractionSource() }
    val tint by animateColorAsState(
        if (selected) colors.textPrimary else colors.textTertiary,
        tween(motion.contentFadeMs),
        label = "omnixTabTint"
    )
    // Выбранный значок коротко «вдыхает»: видно, что нажатие принято, ещё до смены экрана.
    val pop = remember { Animatable(1f) }
    var shown by remember { mutableStateOf(selected) }
    LaunchedEffect(selected) {
        if (selected && !shown && !motion.bouncy.still) {
            pop.snapTo(TAB_POP)
            pop.animateTo(1f, motion.bouncy.spec())
        }
        shown = selected
    }
    Column(
        modifier = modifier
            .selectable(selected, touch, indication = null, role = Role.Tab, onClick = onClick)
            .semantics {
                if (contentDescription != null) {
                    this.contentDescription = contentDescription
                }
            }
            .omnixPressScale(touch, TAB_PRESSED)
            .padding(top = INDICATOR_HEIGHT, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .padding(top = 4.dp)
                .height(22.dp)
                .graphicsLayer {
                    scaleX = pop.value
                    scaleY = pop.value
                },
            contentAlignment = Alignment.Center
        ) {
            icon(tint)
        }
        Text(
            text = label,
            style = TextStyle(
                fontFamily = OmnixSans,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                fontSize = 12.sp,
                lineHeight = 16.sp
            ),
            color = tint,
            maxLines = 1
        )
    }
}

/**
 * The active-tab mark of design «Трафарет»: two short bars offset like the
 * halves of the logo. One mark for the whole bar: on a tab change the bar in
 * front leaves first and the other catches up, so the mark stretches on the way.
 */
@Composable
private fun StencilIndicator(tab: Int, color: Color) {
    if (tab < 0) return
    val motion = OmnixTheme.motion
    val change = updateTransition(tab, label = "omnixTabMark")
    val left = change.animateFloat({ if (targetState < initialState) motion.snappy.spec() else motion.smooth.spec() }, label = "left") { it.toFloat() }
    val right = change.animateFloat({ if (targetState > initialState) motion.snappy.spec() else motion.smooth.spec() }, label = "right") { it.toFloat() }
    Box(
        Modifier
            .fillMaxWidth()
            .height(INDICATOR_HEIGHT)
            .drawBehind {
                val step = size.width / OmnixDestination.primary.size
                val bar = Size(BAR_WIDTH.toPx(), BAR_HEIGHT.toPx())
                val gap = BAR_GAP.toPx()
                val top = (size.height - bar.height) / 2
                val shift = 1.dp.toPx()
                val round = CornerRadius(2.dp.toPx())
                drawRoundRect(color, Offset(step * (left.value + HALF) - gap / 2 - bar.width, top - shift), bar, round)
                drawRoundRect(color, Offset(step * (right.value + HALF) + gap / 2, top + shift), bar, round)
            }
    )
}

private const val HALF = 0.5f
private const val TAB_POP = 0.82f
private const val TAB_PRESSED = 0.92f
private val BAR_WIDTH = 9.dp
private val BAR_HEIGHT = 3.dp
private val BAR_GAP = 2.dp
private val INDICATOR_HEIGHT = 8.dp
