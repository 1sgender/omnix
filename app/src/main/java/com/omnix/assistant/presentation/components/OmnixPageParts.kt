package com.omnix.assistant.presentation.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.voice.audio.Haptics

/** Карточка подвкладки: одно скругление и одна тонкая рамка на всех экранах. */
val OmnixCardShape = RoundedCornerShape(20.dp)

@Composable
fun Modifier.omnixCard(): Modifier = this
    .fillMaxWidth()
    .clip(OmnixCardShape)
    .background(OmnixTheme.colors.surface)
    .border(BorderStroke(OmnixHairline, OmnixTheme.colors.border), OmnixCardShape)

/** Плитка с иконкой слева от строки: по ней раздел узнаётся быстрее, чем по тексту. */
@Composable
fun OmnixIconTile(icon: ImageVector, modifier: Modifier = Modifier, tint: Color = OmnixTheme.colors.textPrimary) {
    Box(
        modifier = modifier
            .size(34.dp)
            .background(OmnixTheme.colors.surfaceElevated, RoundedCornerShape(11.dp)),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
    }
}

/** Короткое действие внутри строки: «Скачать», «Убрать». Видно, что это кнопка, а не подпись. */
@Composable
fun OmnixPill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false) {
    Box(
        modifier = modifier
            .omnixTap(RoundedCornerShape(OmnixTheme.radius.pill), enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp),
        contentAlignment = Alignment.Center
    ) {
        OmnixPillLabel(text, enabled = enabled, danger = danger)
    }
}

/** Только вид [OmnixPill]: когда нажимается вся строка, а не сама таблетка. */
@Composable
fun OmnixPillLabel(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false) {
    val colors = OmnixTheme.colors
    Text(
        text = text,
        style = OmnixTheme.typography.status,
        color = when {
            !enabled -> colors.textDisabled
            danger -> colors.stateError
            else -> colors.textPrimary
        },
        maxLines = 1,
        modifier = modifier
            .background(colors.surfaceFilled, RoundedCornerShape(OmnixTheme.radius.pill))
            .padding(horizontal = 14.dp, vertical = 8.dp)
    )
}

/** Доля от целого тонкой полосой: загрузка, остаток лимита, сколько записано. */
@Composable
fun OmnixProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    val colors = OmnixTheme.colors
    val shown = animateFloatAsState(fraction.coerceIn(0f, 1f), OmnixTheme.motion.smooth.spec(), label = "omnixProgress")
    Box(
        modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(CircleShape)
            .background(colors.surfaceFilled)
            .drawBehind {
                val width = size.width * shown.value
                if (width > 0f) drawRoundRect(colors.actionPrimary, size = Size(width, size.height), cornerRadius = CornerRadius(size.height / 2))
            }
    )
}

/** Выбор одного из двух-трёх коротких вариантов: заливка переезжает к выбранному, остальные видны рядом. */
@Composable
fun <T> OmnixSegments(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    val colors = OmnixTheme.colors
    val context = LocalContext.current
    val index = options.indexOfFirst { it.first == selected }
    val place = animateFloatAsState(index.coerceAtLeast(0).toFloat(), OmnixTheme.motion.snappy.spec(), label = "omnixSegmentPlace")
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.surfaceElevated, RoundedCornerShape(14.dp))
            .padding(4.dp)
            .drawBehind {
                if (index < 0) return@drawBehind
                val gap = SEGMENT_GAP.toPx()
                val width = (size.width - gap * (options.size - 1)) / options.size
                drawRoundRect(
                    color = colors.actionPrimary,
                    topLeft = Offset(place.value * (width + gap), 0f),
                    size = Size(width, size.height),
                    cornerRadius = CornerRadius(SEGMENT_CORNER.toPx())
                )
            }
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(SEGMENT_GAP)
    ) {
        options.forEach { (value, label) ->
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
                    .heightIn(min = 44.dp)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = OmnixTheme.typography.subheadline.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal),
                    color = ink,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private val SEGMENT_GAP = 4.dp
private val SEGMENT_CORNER = 11.dp

/** Как дела у раздела: всё готово, нужно действие или что-то сломалось. */
enum class OmnixTone { READY, WAITING, PROBLEM }

/**
 * Карточка состояния вверху подвкладки: одним взглядом видно, работает ли раздел и что нажать.
 * Готовое состояние — залитый круг, ожидание — пустой, сбой — красная иконка.
 */
@Composable
fun OmnixStatusCard(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    tone: OmnixTone = OmnixTone.WAITING,
    progress: Float? = null,
    actions: (@Composable ColumnScope.() -> Unit)? = null
) {
    val colors = OmnixTheme.colors
    val motion = OmnixTheme.motion
    val change = tween<Color>(motion.colorTransitionMs)
    val disc by animateColorAsState(if (tone == OmnixTone.READY) colors.actionPrimary else colors.surfaceElevated, change, label = "omnixStatusDisc")
    val ink by animateColorAsState(
        when (tone) {
            OmnixTone.READY -> colors.onActionPrimary
            OmnixTone.WAITING -> colors.textPrimary
            OmnixTone.PROBLEM -> colors.stateError
        },
        change,
        label = "omnixStatusInk"
    )
    Column(modifier.omnixCard().padding(OmnixTheme.spacing.md)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OmnixTheme.spacing.sm)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .drawBehind { drawCircle(disc) },
                contentAlignment = Alignment.Center
            ) {
                OmnixSwapIcon(icon, tint = ink, size = 24.dp)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                AnimatedContent(
                    targetState = title,
                    transitionSpec = { fadeIn(tween(motion.contentFadeMs)) togetherWith fadeOut(tween(motion.contentFadeMs)) },
                    // Проценты в заголовке меняются на месте, а новый смысл проступает.
                    contentKey = { it.filterNot(Char::isDigit) },
                    label = "omnixStatusTitle"
                ) { Text(it, style = OmnixTheme.typography.headline, color = colors.textPrimary) }
                body?.let { Text(it, style = OmnixTheme.typography.caption, color = colors.textSecondary) }
            }
        }
        OmnixPresence(progress) { OmnixProgressBar(it, Modifier.padding(top = OmnixTheme.spacing.md)) }
        actions?.let {
            Column(
                modifier = Modifier.padding(top = OmnixTheme.spacing.md),
                verticalArrangement = Arrangement.spacedBy(OmnixTheme.spacing.xs),
                content = it
            )
        }
    }
}

/** Подробности, которые нужны не всем: заголовок виден всегда, текст открывается нажатием. */
@Composable
fun OmnixDetails(title: String, modifier: Modifier = Modifier, icon: ImageVector? = null, content: @Composable ColumnScope.() -> Unit) {
    val colors = OmnixTheme.colors
    var open by rememberSaveable { mutableStateOf(false) }
    val motion = OmnixTheme.motion
    val turn = animateFloatAsState(if (open) HALF_TURN else 0f, motion.snappy.spec(), label = "omnixDetails")
    Column(modifier.omnixCard()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { open = !open }
                .semantics {
                    if (open) {
                        collapse { open = false; true }
                    } else {
                        expand { open = true; true }
                    }
                }
                .heightIn(min = 56.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            icon?.let { OmnixIconTile(it) }
            Text(title, style = OmnixTheme.typography.callout, color = colors.textPrimary, modifier = Modifier.weight(1f))
            Icon(
                OmnixChevronDownLineIcon,
                null,
                tint = colors.textTertiary,
                modifier = Modifier.size(16.dp).graphicsLayer { rotationZ = turn.value }
            )
        }
        AnimatedVisibility(open, enter = motion.reveal(), exit = motion.conceal()) {
            Column(
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(OmnixTheme.spacing.xs),
                content = content
            )
        }
    }
}

private const val HALF_TURN = 180f

/** Шаг инструкции: номер в круге (у сделанного — галочка), заголовок, пояснение и своя кнопка. */
@Composable
fun OmnixStep(
    number: Int,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    done: Boolean = false,
    action: (@Composable ColumnScope.() -> Unit)? = null
) {
    val colors = OmnixTheme.colors
    val motion = OmnixTheme.motion
    val disc by animateColorAsState(if (done) colors.actionPrimary else colors.surfaceElevated, tween(motion.colorTransitionMs), label = "omnixStep")
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        AnimatedContent(
            targetState = done,
            modifier = Modifier
                .size(30.dp)
                .drawBehind { drawCircle(disc) },
            transitionSpec = { motion.pop() togetherWith motion.unpop() },
            contentAlignment = Alignment.Center,
            label = "omnixStepMark"
        ) { checked ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (checked) {
                    Icon(OmnixCheckLineIcon, null, tint = colors.onActionPrimary, modifier = Modifier.size(16.dp))
                } else {
                    Text(number.toString(), style = OmnixTheme.typography.status, color = colors.textPrimary)
                }
            }
        }
        Column(Modifier.weight(1f).padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = OmnixTheme.typography.callout.copy(fontWeight = FontWeight.Medium), color = colors.textPrimary)
            body?.let { Text(it, style = OmnixTheme.typography.caption, color = colors.textSecondary) }
            action?.invoke(this)
        }
    }
}

/** Короткая подсказка с иконкой: шаг подключения, правило переводчика, пример команды. */
@Composable
fun OmnixHintRow(icon: ImageVector, text: String, modifier: Modifier = Modifier) {
    val colors = OmnixTheme.colors
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OmnixTheme.spacing.sm)
    ) {
        Icon(icon, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(20.dp))
        Text(text = text, style = OmnixTheme.typography.subheadline, color = colors.textSecondary)
    }
}

/** Пояснение под карточкой или заголовком. */
@Composable
fun OmnixHint(text: String, modifier: Modifier = Modifier, color: Color = OmnixTheme.colors.textSecondary) {
    Text(text, style = OmnixTheme.typography.caption, color = color, modifier = modifier.padding(horizontal = 4.dp, vertical = 6.dp))
}

/** Содержимое по центру; не помещается (низкий экран, крупный шрифт) — прокручивается. */
@Composable
fun OmnixCenteredScroll(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content
        )
    }
}
