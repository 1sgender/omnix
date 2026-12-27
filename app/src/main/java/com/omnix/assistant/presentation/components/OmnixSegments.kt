package com.omnix.assistant.presentation.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.voice.audio.Haptics

/** Выбор одного из двух-трёх коротких вариантов: заливка переезжает к выбранному, остальные видны рядом. */
@Composable
fun <T> OmnixSegments(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    SegmentTrack(options, selected, onSelect, modifier.fillMaxWidth()) { label, active, ink ->
        Text(
            text = label,
            style = OmnixTheme.typography.subheadline.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal),
            color = ink,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

/** Вариант значком: [label] читает вслух TalkBack, на экране его пишет подпись рядом с переключателем. */
class OmnixIconOption(val label: String, vararg val icons: ImageVector)

/** То же значками — когда выбранный вариант словами написан рядом. */
@Composable
fun <T> OmnixIconSegments(options: List<Pair<T, OmnixIconOption>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    SegmentTrack(options, selected, onSelect, modifier.width((ICON_SEGMENT * options.size))) { option, _, ink ->
        Row(
            modifier = Modifier.semantics { contentDescription = option.label },
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val size = if (option.icons.size > 1) PAIR_ICON else SINGLE_ICON
            option.icons.forEach { Icon(it, contentDescription = null, tint = ink, modifier = Modifier.size(size)) }
        }
    }
}

@Composable
private fun <T, V> SegmentTrack(
    options: List<Pair<T, V>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier,
    content: @Composable (V, active: Boolean, ink: Color) -> Unit
) {
    val colors = OmnixTheme.colors
    val context = LocalContext.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val index = options.indexOfFirst { it.first == selected }
    val place = animateFloatAsState(index.coerceAtLeast(0).toFloat(), OmnixTheme.motion.snappy.spec(), label = "omnixSegmentPlace")
    Row(
        modifier = modifier
            .background(colors.surfaceElevated, RoundedCornerShape(14.dp))
            .padding(4.dp)
            .drawBehind {
                if (index < 0) return@drawBehind
                val gap = SEGMENT_GAP.toPx()
                val width = (size.width - gap * (options.size - 1)) / options.size
                val start = place.value * (width + gap)
                drawRoundRect(
                    color = colors.actionPrimary,
                    topLeft = Offset(if (rtl) size.width - width - start else start, 0f),
                    size = Size(width, size.height),
                    cornerRadius = CornerRadius(SEGMENT_CORNER.toPx())
                )
            }
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(SEGMENT_GAP)
    ) {
        options.forEach { (value, option) ->
            val active = value == selected
            val ink by animateColorAsState(
                if (active) colors.onActionPrimary else colors.textSecondary,
                tween(OmnixTheme.motion.contentFadeMs),
                label = "omnixSegment"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(SEGMENT_CORNER))
                    .selectable(selected = active, role = Role.RadioButton) {
                        if (!active) Haptics.select(context)
                        onSelect(value)
                    }
                    .heightIn(min = 44.dp),
                contentAlignment = Alignment.Center
            ) { content(option, active, ink) }
        }
    }
}

private val SEGMENT_GAP = 4.dp
private val SEGMENT_CORNER = 11.dp
private val ICON_SEGMENT = 54.dp
private val SINGLE_ICON = 20.dp
private val PAIR_ICON = 16.dp
