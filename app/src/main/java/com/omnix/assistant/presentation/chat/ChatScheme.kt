package com.omnix.assistant.presentation.chat

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Что рисовать: шаги, круговорот, части целого, сравнение, лента времени. */
internal enum class SchemeKind { STEPS, CYCLE, PARTS, COMPARE, TIMELINE }

/** Элемент схемы: имя линейной иконки вместо номера, подпись и короткое пояснение. */
internal data class SchemeItem(val icon: String?, val label: String, val note: String?)

private const val MIN_SCHEME_ITEMS = 2
private const val MAX_SCHEME_ITEMS = 8
private val ITEM_MARKER = Regex("""^(?:(?:[-*•]|\d{1,2}[.)])\s+|\d\uFE0F?\u20E3\s*)""")
/** «[rain] Дождь: …» — имя иконки перед подписью. */
private val ICON_NAME = Regex("""^\[([A-Za-z _-]{2,30})]\s*""")
/** Подпись отделяет двоеточие с пробелом: «09:00: Подъём» — это «09:00» и «Подъём». */
private val ITEM_SEPARATOR = Regex(""":\s+|\s+[—–]\s+""")

/**
 * Блок ```scheme: «type: cycle», «title: …» и строки «подпись: пояснение». Иллюстрация к ответу,
 * который трудно объяснить словами (просьба 23.12). Меньше двух строк — не схема.
 */
internal fun parseSchemeBlock(body: String): MdBlock.Scheme? {
    var kind = SchemeKind.STEPS
    var title: String? = null
    val items = ArrayList<SchemeItem>()
    for (raw in body.lines()) {
        val line = raw.trim().replace("**", "")
        if (line.isEmpty()) continue
        val key = line.substringBefore(':').trim().lowercase()
        if (key == "type" && ':' in line) {
            val name = line.substringAfter(':').trim()
            kind = SchemeKind.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: SchemeKind.STEPS
            continue
        }
        if (key == "title" && ':' in line) {
            title = withoutEmoji(line.substringAfter(':')).ifEmpty { null }
            continue
        }
        val text = line.replaceFirst(ITEM_MARKER, "").removeSuffix(":")
        val separator = ITEM_SEPARATOR.find(text)?.takeIf { it.range.first > 0 }
        val head = if (separator == null) text else text.substring(0, separator.range.first)
        val note = separator?.let { withoutEmoji(text.substring(it.range.last + 1)).ifEmpty { null } }
        val (icon, label) = splitIcon(head.trim())
        if (label.isNotEmpty() && items.size < MAX_SCHEME_ITEMS) items += SchemeItem(icon, label, note)
    }
    return if (items.size >= MIN_SCHEME_ITEMS) MdBlock.Scheme(kind, title, items) else null
}

/** «[cloud] Облака» и «☁️ Облака» → имя иконки и подпись без эмодзи. */
private fun splitIcon(head: String): Pair<String?, String> {
    val named = ICON_NAME.find(head)
    val icon = if (named != null) schemeIconByName(named.groupValues[1]) else schemeIconByEmoji(head)
    return icon to withoutEmoji(if (named != null) head.substring(named.range.last + 1) else head)
}

/** Пункты сравнения: «тихая; чистая» → два пункта. */
internal fun comparePoints(note: String?): List<String> =
    note.orEmpty().split(';').map { it.trim() }.filter { it.isNotEmpty() }

private class SchemeLook(style: TextStyle, val color: Color, val accent: Color, val background: Color) {
    val title = style.copy(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
    val label = style.copy(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
    val note = style.copy(fontSize = 14.sp, lineHeight = 20.sp)
    val muted = color.copy(alpha = 0.72f)
    val line = color.copy(alpha = 0.28f)
}

@Composable
internal fun MarkdownScheme(scheme: MdBlock.Scheme, style: TextStyle, color: Color, accent: Color, background: Color) {
    val look = SchemeLook(style, color, accent, background)
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background)
            .border(1.dp, color.copy(alpha = 0.1f), shape)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // У частей целого заголовок — само целое, он рисуется внутри схемы.
        if (scheme.kind != SchemeKind.PARTS) scheme.title?.let { Text(text = it, style = look.title, color = color) }
        when (scheme.kind) {
            SchemeKind.STEPS -> Steps(scheme.items, look)
            SchemeKind.CYCLE -> Cycle(scheme.items, look)
            SchemeKind.PARTS -> Parts(scheme.title, scheme.items, look)
            SchemeKind.COMPARE -> Compare(scheme.items, look)
            SchemeKind.TIMELINE -> Timeline(scheme.items, look)
        }
    }
}

private val NODE = 34.dp

@Composable
private fun SchemeIconView(name: String, tint: Color, size: Dp) {
    schemeIconImage(name)?.let { Icon(imageVector = it, contentDescription = null, tint = tint, modifier = Modifier.size(size)) }
}

/** Кружок с иконкой, а без неё — с номером шага. */
@Composable
private fun Node(index: Int, item: SchemeItem, look: SchemeLook, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(NODE)
            .clip(CircleShape)
            .background(if (item.icon == null) look.accent else look.color.copy(alpha = 0.12f))
    ) {
        if (item.icon != null) {
            SchemeIconView(item.icon, look.color, 19.dp)
        } else {
            Text(text = "${index + 1}", style = look.label.copy(fontSize = 14.sp, lineHeight = 20.sp), color = look.background)
        }
    }
}

@Composable
private fun LabelAndNote(item: SchemeItem, look: SchemeLook, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text = item.label, style = look.label, color = look.color)
        item.note?.let { Text(text = markdownInline(it, Color.Transparent), style = look.note, color = look.muted) }
    }
}

@Composable
private fun Steps(items: List<SchemeItem>, look: SchemeLook) {
    Column {
        items.forEachIndexed { index, item ->
            val last = index == items.lastIndex
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        if (last) return@drawBehind
                        val x = NODE.toPx() / 2
                        val end = Offset(x, size.height - 4.dp.toPx())
                        drawLine(look.line, Offset(x, NODE.toPx() + 4.dp.toPx()), end, 2.dp.toPx(), StrokeCap.Round)
                        arrowHead(end, angle = PI / 2, color = look.line)
                    }
                    .padding(bottom = if (last) 0.dp else 20.dp)
            ) {
                Node(index, item, look)
                LabelAndNote(item, look, Modifier.weight(1f).padding(top = 6.dp))
            }
        }
    }
}

@Composable
private fun Timeline(items: List<SchemeItem>, look: SchemeLook) {
    Column {
        items.forEachIndexed { index, item ->
            val last = index == items.lastIndex
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        val center = Offset(NODE.toPx() / 2, if (item.icon == null) 11.dp.toPx() else NODE.toPx() / 2)
                        val mark = if (item.icon == null) 5.dp.toPx() else NODE.toPx() / 2
                        if (!last) {
                            val start = Offset(center.x, center.y + mark + 4.dp.toPx())
                            drawLine(look.line, start, Offset(center.x, size.height + 2.dp.toPx()), 2.dp.toPx())
                        }
                        if (item.icon == null) drawCircle(look.accent, radius = mark, center = center)
                    }
                    .padding(bottom = if (last) 0.dp else 16.dp)
            ) {
                if (item.icon == null) Box(Modifier.size(NODE, 1.dp)) else Node(index, item, look)
                LabelAndNote(item, look, Modifier.weight(1f).padding(top = if (item.icon == null) 0.dp else 6.dp))
            }
        }
    }
}

private val CYCLE_SIZE = 190.dp

/** Кольцо со стрелками по часовой; подписи под ним, чтобы длинный текст не ломал круг. */
@Composable
private fun Cycle(items: List<SchemeItem>, look: SchemeLook) {
    val radius = (CYCLE_SIZE - NODE) / 2
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(modifier = Modifier.size(CYCLE_SIZE), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val r = radius.toPx()
                val step = 360f / items.size
                // Отступ дуги от кружков: половина кружка и просвет.
                val gap = Math.toDegrees((NODE.toPx() / 2 + 6.dp.toPx()) / r.toDouble()).toFloat()
                val sweep = (step - gap * 2).coerceAtLeast(3f)
                items.indices.forEach { index ->
                    val start = -90f + index * step + gap
                    drawArc(
                        color = look.line,
                        startAngle = start,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = Offset(center.x - r, center.y - r),
                        size = Size(r * 2, r * 2),
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                    )
                    val end = Math.toRadians((start + sweep).toDouble())
                    val tip = Offset(center.x + r * cos(end).toFloat(), center.y + r * sin(end).toFloat())
                    arrowHead(tip, angle = end + PI / 2, color = look.line)
                }
            }
            items.forEachIndexed { index, item ->
                val angle = Math.toRadians(-90.0 + index * 360.0 / items.size)
                Node(index, item, look, Modifier.offset(x = radius * cos(angle).toFloat(), y = radius * sin(angle).toFloat()))
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.forEachIndexed { index, item ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(width = 24.dp, height = 21.dp), contentAlignment = Alignment.CenterStart) {
                    if (item.icon != null) {
                        SchemeIconView(item.icon, look.muted, 19.dp)
                    } else {
                        Text(text = "${index + 1}", style = look.label, color = look.muted)
                    }
                }
                LabelAndNote(item, look, Modifier.weight(1f))
            }
        }
    }
}

/** Целое сверху, от него ветки к частям. */
@Composable
private fun Parts(title: String?, items: List<SchemeItem>, look: SchemeLook) {
    Column {
        if (title != null) {
            Text(
                text = title,
                style = look.title,
                color = look.background,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(look.accent)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
        val shape = RoundedCornerShape(10.dp)
        items.forEachIndexed { index, item ->
            val first = index == 0
            val last = index == items.lastIndex
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        val x = 16.dp.toPx()
                        val branchY = 10.dp.toPx() + 21.dp.toPx()
                        val top = if (first && title == null) branchY else 0f
                        drawLine(look.line, Offset(x, top), Offset(x, if (last) branchY else size.height), 2.dp.toPx())
                        drawLine(look.line, Offset(x, branchY), Offset(32.dp.toPx(), branchY), 2.dp.toPx())
                    }
                    .padding(start = 32.dp, top = 10.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(look.color.copy(alpha = 0.05f))
                        .border(1.dp, look.color.copy(alpha = 0.1f), shape)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    item.icon?.let { SchemeIconView(it, look.color, 21.dp) }
                    LabelAndNote(item, look, Modifier.weight(1f))
                }
            }
        }
    }
}

/** Два варианта — рядом, больше — друг под другом. */
@Composable
private fun Compare(items: List<SchemeItem>, look: SchemeLook) {
    if (items.size == 2) {
        Row(modifier = Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items.forEach { CompareSide(it, look, Modifier.weight(1f).fillMaxHeight()) }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items.forEach { CompareSide(it, look, Modifier.fillMaxWidth()) }
        }
    }
}

@Composable
private fun CompareSide(item: SchemeItem, look: SchemeLook, modifier: Modifier) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .clip(shape)
            .background(look.color.copy(alpha = 0.05f))
            .border(1.dp, look.color.copy(alpha = 0.1f), shape)
            .padding(12.dp)
    ) {
        item.icon?.let { SchemeIconView(it, look.color, 24.dp) }
        Text(text = item.label, style = look.label, color = look.color)
        comparePoints(item.note).forEach { point ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(text = "•", style = look.note, color = look.muted)
                Text(text = markdownInline(point, Color.Transparent), style = look.note, color = look.muted, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** Треугольник стрелки: остриё в [tip], смотрит по [angle] (радианы). */
private fun DrawScope.arrowHead(tip: Offset, angle: Double, color: Color) {
    val length = 8.dp.toPx()
    fun corner(turn: Double) = Offset(
        tip.x - length * cos(angle + turn).toFloat(),
        tip.y - length * sin(angle + turn).toFloat()
    )
    val left = corner(PI / 6)
    val right = corner(-PI / 6)
    drawPath(
        Path().apply {
            moveTo(tip.x, tip.y)
            lineTo(left.x, left.y)
            lineTo(right.x, right.y)
            close()
        },
        color
    )
}
