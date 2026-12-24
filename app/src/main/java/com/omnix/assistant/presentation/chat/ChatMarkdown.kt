package com.omnix.assistant.presentation.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Ответы OMNIX в чате приходят с простой разметкой (сервер просит модель
 * писать списками и выделять главное). Полный Markdown не нужен: заголовки,
 * списки, жирный/курсив, `код` и блоки кода покрывают то, что пишет модель.
 * Всё остальное показывается как есть.
 */
internal sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Bullet(val text: String) : MdBlock
    data class Numbered(val number: String, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Code(val text: String) : MdBlock
    data class Table(val header: List<String>, val rows: List<List<String>>) : MdBlock
    data class Chart(val title: String?, val items: List<ChartItem>) : MdBlock
    data class Scheme(val kind: SchemeKind, val title: String?, val items: List<SchemeItem>) : MdBlock
}

/** Строка столбчатой диаграммы: подпись, число для длины столбца и исходный текст числа. */
internal data class ChartItem(val label: String, val value: Double, val valueText: String)

private val HEADING = Regex("""^(#{1,6})\s+(.*)$""")
private val BULLET = Regex("""^\s*[-*•]\s+(.*)$""")
private val NUMBERED = Regex("""^\s*(\d{1,3})[.)]\s+(.*)$""")
private val TABLE_SEPARATOR = Regex("""^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?$""")
private val CELL_SEPARATOR = Regex("""(?<!\\)\|""")
private val LINE_BREAK_TAG = Regex("""\s*<br\s*/?>\s*""", RegexOption.IGNORE_CASE)
private const val MAX_CHART_ITEMS = 12

/** Ячейки строки таблицы; `\|` внутри ячейки — обычная черта, `<br>` — перенос. */
private fun splitTableRow(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|")
        .split(CELL_SEPARATOR)
        .map { it.replace("\\|", "|").replace(LINE_BREAK_TAG, "\n").trim() }

/** Число из «1 200», «45%», «3,5»; null, если цифр нет. */
internal fun parseChartNumber(text: String): Double? {
    val cleaned = text.replace(Regex("[^0-9.,-]"), "").replace(',', '.')
    return cleaned.toDoubleOrNull()
}

/** Блок ```chart: «title: …» и строки «подпись: число». Меньше двух строк — не диаграмма. */
internal fun parseChartBlock(body: String): MdBlock.Chart? {
    var title: String? = null
    val items = ArrayList<ChartItem>()
    for (line in body.lines()) {
        val sep = line.lastIndexOf(':')
        if (sep <= 0) continue
        val label = withoutEmoji(line.substring(0, sep))
        val valueText = line.substring(sep + 1).trim()
        if (label.equals("title", ignoreCase = true)) {
            title = withoutEmoji(valueText).ifEmpty { null }
            continue
        }
        val number = parseChartNumber(valueText) ?: continue
        if (label.isNotEmpty() && items.size < MAX_CHART_ITEMS) items += ChartItem(label, number, valueText)
    }
    return if (items.size >= 2) MdBlock.Chart(title, items) else null
}

private fun isTableSeparator(line: String): Boolean = line.contains('|') && TABLE_SEPARATOR.matches(line.trim())

/** Блок в ``` ```: диаграмма и схема рисуются, остальное — код. */
private fun fencedBlock(language: String, body: String): MdBlock = when (language) {
    "chart" -> parseChartBlock(body)
    "scheme" -> parseSchemeBlock(body)
    else -> null
} ?: MdBlock.Code(body)

private val DRAWN_BLOCK = Regex("(?m)^[ \\t]*```(chart|scheme)[ \\t]*\\n([\\s\\S]*?)(?:\\n[ \\t]*```[ \\t]*$|\\z)")

/** Ответ для копирования и пересылки: вместо служебных строк графика и схемы — обычный список. */
internal fun copyableAnswer(source: String): String =
    source.replace("\r\n", "\n").replace(DRAWN_BLOCK) { match ->
        when (val block = fencedBlock(match.groupValues[1], match.groupValues[2])) {
            is MdBlock.Scheme -> (listOfNotNull(block.title) + block.items.map { item -> "• " + listOfNotNull(item.label, item.note).joinToString(": ") })
                .joinToString("\n")
            is MdBlock.Chart -> (listOfNotNull(block.title) + block.items.map { "• ${it.label}: ${it.valueText}" }).joinToString("\n")
            else -> match.value
        }
    }

private val LINE_MARKS = Regex("^\\s*(?:#{1,6}|>)\\s+")

/** Ответ для экранного диктора: то, что человек видит, без звёздочек, решёток и черт таблицы. */
internal fun spokenAnswer(source: String): String =
    copyableAnswer(source).lines()
        .filterNot { it.trim().startsWith("```") || isTableSeparator(it) }
        .joinToString("\n") { line ->
            val cells = if (line.trim().startsWith("|")) splitTableRow(line).joinToString(", ") else line
            markdownInline(cells.replace(LINE_MARKS, ""), Color.Unspecified).text
        }

/** Строки ответа → блоки. Соседние строки обычного текста склеиваются в абзац. */
internal fun parseMarkdownBlocks(source: String): List<MdBlock> {
    val blocks = ArrayList<MdBlock>()
    val paragraph = StringBuilder()
    val code = StringBuilder()
    var inCode = false
    var codeLang = ""

    fun flushParagraph() {
        if (paragraph.isNotEmpty()) {
            blocks += MdBlock.Paragraph(paragraph.toString())
            paragraph.setLength(0)
        }
    }

    val lines = source.replace("\r\n", "\n").split('\n')
    var index = 0
    while (index < lines.size) {
        val raw = lines[index]
        index++
        if (raw.trimStart().startsWith("```")) {
            if (inCode) {
                val body = code.toString().trimEnd('\n')
                blocks += fencedBlock(codeLang, body)
                code.setLength(0)
                inCode = false
            } else {
                flushParagraph()
                inCode = true
                codeLang = raw.trim().removePrefix("```").trim().lowercase()
            }
            continue
        }
        if (inCode) {
            code.append(raw).append('\n')
            continue
        }
        val line = raw.trimEnd()
        if (line.isBlank()) {
            flushParagraph()
            continue
        }
        // Таблица: строка с «|» и следом разделитель |---|---|. Крайние черты
        // модель иногда не ставит: «a | b» и «---|---» — тоже таблица.
        if (line.contains('|') && index < lines.size && isTableSeparator(lines[index])) {
            flushParagraph()
            val header = splitTableRow(line)
            index++
            val rows = ArrayList<List<String>>()
            while (index < lines.size && lines[index].contains('|')) {
                rows += splitTableRow(lines[index])
                index++
            }
            blocks += MdBlock.Table(header, rows)
            continue
        }
        val heading = HEADING.matchEntire(line)
        val bullet = BULLET.matchEntire(line)
        val numbered = NUMBERED.matchEntire(line)
        when {
            heading != null -> {
                flushParagraph()
                blocks += MdBlock.Heading(heading.groupValues[1].length, heading.groupValues[2].trim())
            }
            bullet != null -> {
                flushParagraph()
                blocks += MdBlock.Bullet(bullet.groupValues[1].trim())
            }
            numbered != null -> {
                flushParagraph()
                blocks += MdBlock.Numbered(numbered.groupValues[1], numbered.groupValues[2].trim())
            }
            else -> {
                if (paragraph.isNotEmpty()) paragraph.append('\n')
                paragraph.append(line.trim())
            }
        }
    }
    // Незакрытый блок (ответ оборвался) всё равно показываем.
    if (inCode && code.isNotEmpty()) blocks += fencedBlock(codeLang, code.toString().trimEnd('\n'))
    flushParagraph()
    return blocks
}

/** `**жирный**`, `__жирный__`, `*курсив*`, `_курсив_` и `` `код` `` внутри строки. */
internal fun markdownInline(text: String, codeBackground: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        val rest = text.substring(i)
        val bold = when {
            rest.startsWith("**") -> "**"
            rest.startsWith("__") -> "__"
            else -> null
        }
        if (bold != null) {
            val end = text.indexOf(bold, i + 2)
            if (end > i + 2) {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text.substring(i + 2, end)) }
                i = end + 2
                continue
            }
        }
        val c = text[i]
        if (c == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i + 1) {
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBackground)) {
                    append(text.substring(i + 1, end))
                }
                i = end + 1
                continue
            }
        }
        if ((c == '*' || c == '_') && i + 1 < text.length && !text[i + 1].isWhitespace()) {
            val end = text.indexOf(c, i + 1)
            // `_` внутри слов (snake_case, имена файлов) — не курсив.
            val wordInside = c == '_' && i > 0 && text[i - 1].isLetterOrDigit()
            if (end > i + 1 && !text[end - 1].isWhitespace() && !wordInside) {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(text.substring(i + 1, end)) }
                i = end + 1
                continue
            }
        }
        append(c)
        i++
    }
}

@Composable
internal fun ChatMarkdown(
    text: String,
    style: TextStyle,
    color: Color,
    codeBackground: Color,
    modifier: Modifier = Modifier,
    accent: Color = color
) {
    val blocks = remember(text) { parseMarkdownBlocks(text) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> Text(
                    text = markdownInline(block.text, codeBackground),
                    style = style.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = if (block.level <= 2) 18.sp else 16.sp,
                        lineHeight = if (block.level <= 2) 25.sp else 23.sp
                    ),
                    color = color,
                    modifier = Modifier.padding(top = 4.dp)
                )
                is MdBlock.Bullet -> ListItem(marker = "•", text = block.text, style = style, color = color, codeBackground = codeBackground)
                is MdBlock.Numbered -> ListItem(marker = "${block.number}.", text = block.text, style = style, color = color, codeBackground = codeBackground)
                is MdBlock.Paragraph -> Text(text = markdownInline(block.text, codeBackground), style = style, color = color)
                is MdBlock.Table -> MarkdownTable(block, style, color, codeBackground)
                is MdBlock.Chart -> MarkdownChart(block, style, color, accent, codeBackground)
                is MdBlock.Scheme -> MarkdownScheme(block, style, color, accent, codeBackground)
                is MdBlock.Code -> CodeBlock(block.text, style, color, codeBackground)
            }
        }
    }
}

/** Блок кода: листается вбок, справа сверху — «Скопировать» только этот блок. */
@Composable
private fun CodeBlock(code: String, style: TextStyle, color: Color, background: Color) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(background)
    ) {
        // Кнопка не должна попадать в выделение текста ответа.
        DisableSelection {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                CopyButton(text = code)
            }
        }
        Text(
            text = code,
            style = style.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp),
            color = color,
            softWrap = false,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 14.dp, end = 14.dp, bottom = 12.dp)
        )
    }
}

@Composable
private fun MarkdownChart(chart: MdBlock.Chart, style: TextStyle, color: Color, accent: Color, background: Color) {
    val small = style.copy(fontSize = 14.sp, lineHeight = 20.sp)
    val max = chart.items.maxOf { it.value }.takeIf { it > 0.0 } ?: 1.0
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        chart.title?.let { Text(text = it, style = small.copy(fontWeight = FontWeight.SemiBold), color = color) }
        chart.items.forEach { item ->
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(text = item.label, style = small, color = color, modifier = Modifier.weight(1f, fill = false))
                    Text(text = item.valueText, style = small.copy(fontWeight = FontWeight.SemiBold), color = color)
                }
                val fraction = (item.value / max).coerceIn(0.02, 1.0).toFloat()
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction)
                        .height(10.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(accent)
                )
            }
        }
    }
}

@Composable
private fun ListItem(marker: String, text: String, style: TextStyle, color: Color, codeBackground: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = marker, style = style, color = color, modifier = Modifier.widthIn(min = 14.dp))
        Text(text = markdownInline(text, codeBackground), style = style, color = color)
    }
}
