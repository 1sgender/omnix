package com.omnix.assistant.presentation.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil

private val TABLE_SHAPE = RoundedCornerShape(14.dp)
private val TABLE_SIDE = 14.dp
private val TABLE_COLUMN_GAP = 14.dp
/** Выше этого ячейка превращается в узкий столбик слов — строки удобнее читать карточками. */
private const val TABLE_MAX_LINES = 4

private val NUMBER_CELL =
    Regex("""^[~≈<>≤≥+\-−–±]?\s?[$€₽£¥]?\s?\d[\d\s.,:/\u00A0\u202F]*(?:[%°$€₽£¥]|\p{L}[\p{L}/²³.]{0,6})?$""")
private val NUMBERING_HEADERS = setOf("№", "#", "no", "n", "№ п/п")
private val EMPTY_CELLS = setOf("", "-", "–", "—")

/**
 * Таблица ответа всегда помещается в ширину экрана (23.12: «ещё красивее и чётче», раньше последний
 * столбец уходил за край). Короткие данные — сетка: приглушённый заголовок, названия строк
 * выделены, числа по правому краю. Длинные тексты — каждая строка отдельной карточкой.
 */
@Composable
internal fun MarkdownTable(table: MdBlock.Table, style: TextStyle, color: Color, background: Color) {
    val columns = remember(table) { maxOf(table.header.size, table.rows.maxOfOrNull { it.size } ?: 0) }
    if (columns == 0) return
    val name = remember(table) { nameColumn(table) }
    val numeric = remember(table) { List(columns) { it != name && isNumericColumn(table.rows.map { row -> row.getOrElse(it) { "" } }) } }
    val cellStyle = style.copy(fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")
    val nameStyle = cellStyle.copy(fontWeight = FontWeight.SemiBold)
    val headerStyle = style.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .clip(TABLE_SHAPE)
            .background(background)
            .border(1.dp, color.copy(alpha = 0.1f), TABLE_SHAPE)
    ) {
        val inner = with(density) { constraints.maxWidth - (TABLE_SIDE * 2).roundToPx() }
        val widths = remember(table, inner, density, style) {
            val natural = IntArray(columns)
            val narrowest = IntArray(columns)
            (listOf(table.header) + table.rows).forEachIndexed { index, row ->
                row.forEachIndexed { column, cell ->
                    val cellTextStyle = if (index == 0) headerStyle else if (column == name) nameStyle else cellStyle
                    val measured = measurer.measure(markdownInline(cell, background), cellTextStyle).multiParagraph
                    // Точка запаса: округление не должно переносить слово, которое влезает.
                    natural[column] = maxOf(natural[column], ceil(measured.maxIntrinsicWidth).toInt() + 1)
                    narrowest[column] = maxOf(narrowest[column], ceil(measured.minIntrinsicWidth).toInt() + 1)
                }
            }
            val gaps = with(density) { TABLE_COLUMN_GAP.roundToPx() } * (columns - 1)
            tableColumns(natural.toList(), narrowest.toList(), inner - gaps)
        }
        if (widths != null) {
            Column {
                if (table.header.any { it.isNotBlank() }) {
                    TableRow(table.header, widths, numeric, color.copy(alpha = 0.05f)) { headerStyle to color.copy(alpha = 0.64f) }
                }
                table.rows.forEachIndexed { index, row ->
                    if (index > 0) Hairline(color)
                    TableRow(row, widths, numeric, Color.Transparent) { column ->
                        (if (column == name) nameStyle else cellStyle) to color
                    }
                }
            }
        } else {
            Column {
                table.rows.forEachIndexed { index, row ->
                    if (index > 0) Hairline(color)
                    TableCard(table.header, row, name, inner, nameStyle.copy(fontSize = 16.sp, lineHeight = 22.sp), cellStyle, headerStyle, color)
                }
            }
        }
    }
}

@Composable
private fun TableRow(
    cells: List<String>,
    widths: List<Int>,
    numeric: List<Boolean>,
    background: Color,
    look: (column: Int) -> Pair<TextStyle, Color>
) {
    val density = LocalDensity.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(TABLE_COLUMN_GAP),
        modifier = Modifier
            .fillMaxWidth()
            .background(background)
            .padding(horizontal = TABLE_SIDE, vertical = 10.dp)
            .semantics(mergeDescendants = true) {}
    ) {
        widths.forEachIndexed { column, width ->
            val (style, color) = look(column)
            Text(
                text = markdownInline(cells.getOrElse(column) { "" }, background),
                style = style,
                color = color,
                textAlign = if (numeric[column]) TextAlign.End else TextAlign.Start,
                modifier = Modifier.width(with(density) { width.toDp() })
            )
        }
    }
}

/** Строка таблицы карточкой: название крупно, под ним «столбец — значение». */
@Composable
private fun TableCard(
    header: List<String>,
    row: List<String>,
    name: Int,
    availablePx: Int,
    titleStyle: TextStyle,
    valueStyle: TextStyle,
    labelStyle: TextStyle,
    color: Color
) {
    val measurer = rememberTextMeasurer()
    val gapPx = with(LocalDensity.current) { TABLE_COLUMN_GAP.roundToPx() }
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = TABLE_SIDE, vertical = 12.dp)
            .semantics(mergeDescendants = true) {}
    ) {
        val title = row.getOrElse(name) { "" }
        if (title.isNotBlank()) Text(text = markdownInline(title, Color.Transparent), style = titleStyle, color = color)
        for (column in row.indices) {
            val value = row[column]
            // Номер строки в карточке не нужен, пустые значения тоже.
            if (column <= name || value.trim() in EMPTY_CELLS) continue
            val label = header.getOrElse(column) { "" }
            val labelText = markdownInline(label, Color.Transparent)
            val valueText = markdownInline(value, Color.Transparent)
            val oneLine = remember(label, value, availablePx, valueStyle) {
                label.isNotBlank() && '\n' !in value &&
                    measurer.measure(labelText, labelStyle).size.width + gapPx +
                    measurer.measure(valueText, valueStyle).size.width <= availablePx
            }
            if (oneLine) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(text = labelText, style = labelStyle, color = color.copy(alpha = 0.64f), modifier = Modifier.align(Alignment.CenterVertically))
                    Text(text = valueText, style = valueStyle, color = color)
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (label.isNotBlank()) Text(text = labelText, style = labelStyle, color = color.copy(alpha = 0.64f))
                    Text(text = valueText, style = valueStyle, color = color)
                }
            }
        }
    }
}

@Composable
private fun Hairline(color: Color) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(color.copy(alpha = 0.08f))
    )
}

/** Столбец с названиями строк: первый, а если в нём только номера («№») — второй. */
internal fun nameColumn(table: MdBlock.Table): Int =
    if (table.header.size > 1 && table.header[0].trim().lowercase() in NUMBERING_HEADERS) 1 else 0

/** Все заполненные ячейки — числа (можно с единицей: «149 TMT», «~90 000», «45%»). */
internal fun isNumericColumn(cells: List<String>): Boolean {
    val filled = cells.map { it.replace("**", "").trim() }.filter { it !in EMPTY_CELLS }
    return filled.isNotEmpty() && filled.all { NUMBER_CELL.matches(it) }
}

/**
 * Ширина столбцов сетки во всю ширину [available]; null — сетке тесно (слово не помещается
 * или ячейка вытянулась бы больше чем на [TABLE_MAX_LINES] строк), нужны карточки.
 */
internal fun tableColumns(natural: List<Int>, narrowest: List<Int>, available: Int): List<Int>? {
    if (natural.size == 1) return listOf(available)
    if (narrowest.sum() > available) return null
    val widths = fitTableColumns(natural, narrowest, available)
    if (natural.indices.any { natural[it] > widths[it] * TABLE_MAX_LINES }) return null
    val spare = (available - widths.sum()).coerceAtLeast(0)
    return widths.mapIndexed { index, width -> width + spare / widths.size + if (index < spare % widths.size) 1 else 0 }
}

/**
 * Всё помещается — у каждого столбца своя естественная ширина [natural]. Не помещается — сжимаются
 * самые широкие (текст переносится), но не уже самого длинного слова [narrowest].
 */
internal fun fitTableColumns(natural: List<Int>, narrowest: List<Int>, available: Int): List<Int> {
    if (natural.sum() <= available) return natural
    val floor = natural.indices.map { minOf(natural[it], narrowest[it]) }
    if (floor.sum() >= available) return floor
    // Общий предел ширины: чем он меньше, тем больше столбцов переносят текст.
    var low = 0
    var high = natural.max()
    fun widthsFor(cap: Int) = natural.indices.map { cap.coerceIn(floor[it], natural[it]) }
    while (low < high) {
        val middle = (low + high + 1) / 2
        if (widthsFor(middle).sum() <= available) low = middle else high = middle - 1
    }
    return widthsFor(low)
}
