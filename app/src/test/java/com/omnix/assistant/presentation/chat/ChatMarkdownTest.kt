package com.omnix.assistant.presentation.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class ChatMarkdownTest {

    @Test
    fun `headings lists and paragraphs become separate blocks`() {
        val blocks = parseMarkdownBlocks(
            """
            ## План
            Первая строка
            вторая строка

            - молоко
            * хлеб
            1. утро
            2) вечер
            """.trimIndent()
        )
        assertEquals(
            listOf(
                MdBlock.Heading(2, "План"),
                MdBlock.Paragraph("Первая строка\nвторая строка"),
                MdBlock.Bullet("молоко"),
                MdBlock.Bullet("хлеб"),
                MdBlock.Numbered("1", "утро"),
                MdBlock.Numbered("2", "вечер")
            ),
            blocks
        )
    }

    @Test
    fun `code fences keep their lines untouched`() {
        val blocks = parseMarkdownBlocks("До\n```kotlin\nval x = 1\n# не заголовок\n```\nПосле")
        assertEquals(
            listOf(
                MdBlock.Paragraph("До"),
                MdBlock.Code("val x = 1\n# не заголовок"),
                MdBlock.Paragraph("После")
            ),
            blocks
        )
    }

    @Test
    fun `an unclosed code fence is still shown`() {
        assertEquals(listOf(MdBlock.Code("a\nb")), parseMarkdownBlocks("```\na\nb"))
    }

    @Test
    fun `plain text answers stay one paragraph`() {
        assertEquals(listOf(MdBlock.Paragraph("Готово, будильник на 07:00.")), parseMarkdownBlocks("Готово, будильник на 07:00."))
    }

    @Test
    fun `pipe table becomes a table block`() {
        val blocks = parseMarkdownBlocks(
            """
            Сравнение:
            | Тариф | Цена |
            |---|---|
            | Pro | 149 |
            | Max | 299 |
            """.trimIndent()
        )
        assertEquals(
            listOf(
                MdBlock.Paragraph("Сравнение:"),
                MdBlock.Table(listOf("Тариф", "Цена"), listOf(listOf("Pro", "149"), listOf("Max", "299")))
            ),
            blocks
        )
    }

    @Test
    fun `a table without outer pipes and with line breaks in cells is still a table`() {
        val blocks = parseMarkdownBlocks("Тариф | Что внутри\n--- | ---\nPro | чат<br>голос\nMax | a \\| b")
        assertEquals(
            listOf(MdBlock.Table(listOf("Тариф", "Что внутри"), listOf(listOf("Pro", "чат\nголос"), listOf("Max", "a | b")))),
            blocks
        )
    }

    @Test
    fun `table columns fill the whole width`() {
        assertEquals(listOf(150, 250), tableColumns(listOf(100, 200), listOf(50, 80), available = 400))
        assertEquals(listOf(400), tableColumns(listOf(900), listOf(500), available = 400))
    }

    @Test
    fun `a table that would not fit or would wrap too much becomes cards`() {
        // Самые длинные слова вместе шире экрана — раньше таблица уходила за край.
        assertEquals(null, tableColumns(listOf(400, 900), listOf(250, 250), available = 400))
        // Влезает, но ячейка вытянулась бы в узкий столбик слов.
        assertEquals(null, tableColumns(listOf(150, 150, 1200), listOf(100, 100, 90), available = 400))
        assertEquals(listOf(100, 300), tableColumns(listOf(100, 900), listOf(60, 120), available = 400))
    }

    @Test
    fun `numbers are recognised with units`() {
        assertEquals(true, isNumericColumn(listOf("149", "~90 000", "45%", "3,5 кг", "**299 TMT**", "—", "$20", "")))
        assertEquals(false, isNumericColumn(listOf("149", "по запросу")))
        assertEquals(false, isNumericColumn(listOf("2 комнаты и кухня")))
        assertEquals(false, isNumericColumn(listOf("—", "")))
    }

    @Test
    fun `a numbering column is not the name of the row`() {
        assertEquals(1, nameColumn(MdBlock.Table(listOf("№", "Город"), listOf(listOf("1", "Мары")))))
        assertEquals(0, nameColumn(MdBlock.Table(listOf("Город", "Население"), emptyList())))
    }

    @Test
    fun `scheme block becomes a drawing`() {
        val scheme = parseMarkdownBlocks(
            "Так это работает:\n```scheme\ntype: cycle\ntitle: Круговорот воды\n☀️ Испарение: вода поднимается паром\n" +
                "2. **Облака** — пар остывает\nДождь\n```"
        )[1] as MdBlock.Scheme
        assertEquals(SchemeKind.CYCLE, scheme.kind)
        assertEquals("Круговорот воды", scheme.title)
        assertEquals(
            listOf(
                SchemeItem("sun", "Испарение", "вода поднимается паром"),
                SchemeItem(null, "Облака", "пар остывает"),
                SchemeItem(null, "Дождь", null)
            ),
            scheme.items
        )
    }

    /** Владелец, 23.12: «в иллюстрациях не использовать эмодзи, вместо них иконки». */
    @Test
    fun `illustrations use line icons and never emoji`() {
        val items = parseSchemeBlock(
            "type: steps\ntitle: 🌍 Вода\n[rain] Дождь 🌧️: капли 💧 падают\n[heavy rain] Ливень: сильный\n" +
                "[unknown thing] Туман: стелется\n🦄 Чудо: ✅ бывает"
        )!!.also { assertEquals("Вода", it.title) }.items
        assertEquals(
            listOf(
                SchemeItem("rain", "Дождь", "капли падают"),
                SchemeItem("rain", "Ливень", "сильный"),
                SchemeItem(null, "Туман", "стелется"),
                SchemeItem(null, "Чудо", "✓ бывает")
            ),
            items
        )
        val chart = parseChartBlock("title: 📊 Продажи\n🍎 Яблоки: 5\nГруши: 3")!!
        assertEquals("Продажи", chart.title)
        assertEquals("Яблоки", chart.items[0].label)
    }

    @Test
    fun `a copied answer has plain lines instead of drawing marks`() {
        assertEquals(
            "Так:\nВода\n• Дождь: капли\n• Река\nИтог\n```kotlin\nval a = 1\n```",
            copyableAnswer("Так:\n```scheme\ntype: cycle\ntitle: Вода\n[rain] Дождь: капли\n[river] Река\n```\nИтог\n```kotlin\nval a = 1\n```")
        )
        assertEquals("• Яблоки: 5 кг\n• Груши: 3", copyableAnswer("```chart\nЯблоки: 5 кг\nГруши: 3"))
    }

    @Test
    fun `every icon name draws an icon`() {
        listOf("sun", "rain", "book", "heart", "home", "sound", "run", "send", "art").forEach {
            assertNotNull(it, schemeIconImage(it))
        }
    }

    @Test
    fun `time and dates stay whole in a timeline`() {
        val scheme = parseSchemeBlock("type: timeline\n09:30: Подъём\n1991: Независимость")!!
        assertEquals(SchemeKind.TIMELINE, scheme.kind)
        assertEquals(listOf("09:30", "1991"), scheme.items.map { it.label })
        assertEquals("Подъём", scheme.items[0].note)
    }

    @Test
    fun `an unknown scheme type is drawn as steps and one line is not a scheme`() {
        assertEquals(SchemeKind.STEPS, parseSchemeBlock("type: flowchart\nА: 1\nБ: 2")!!.kind)
        assertEquals(listOf(MdBlock.Code("type: steps\nодин")), parseMarkdownBlocks("```scheme\ntype: steps\nодин\n```"))
    }

    @Test
    fun `an unfinished scheme is still drawn`() {
        val blocks = parseMarkdownBlocks("```scheme\ntype: parts\ntitle: Сердце\nПредсердия: принимают кровь\nЖелудочки: выталкивают")
        assertEquals(SchemeKind.PARTS, (blocks.single() as MdBlock.Scheme).kind)
    }

    @Test
    fun `compare notes split into points`() {
        assertEquals(listOf("тихая", "чистая"), comparePoints("тихая; чистая;"))
        assertEquals(emptyList<String>(), comparePoints(null))
    }

    @Test
    fun `columns that fit keep their natural width`() {
        assertEquals(listOf(100, 200), fitTableColumns(listOf(100, 200), listOf(50, 80), available = 400))
    }

    @Test
    fun `only the widest column wraps when the table does not fit`() {
        assertEquals(listOf(100, 300), fitTableColumns(listOf(100, 900), listOf(60, 120), available = 400))
    }

    @Test
    fun `a column never gets narrower than its longest word`() {
        assertEquals(listOf(150, 250), fitTableColumns(listOf(400, 900), listOf(150, 250), available = 300))
    }

    @Test
    fun `a line with a pipe but no separator is plain text`() {
        assertEquals(listOf(MdBlock.Paragraph("| просто | текст")), parseMarkdownBlocks("| просто | текст"))
    }

    @Test
    fun `chart block becomes bars`() {
        val blocks = parseMarkdownBlocks(
            "```chart\ntitle: Продажи\nЯнварь: 120\nФевраль: 1 500\nМарт: 45%\n```"
        )
        val chart = blocks.single() as MdBlock.Chart
        assertEquals("Продажи", chart.title)
        assertEquals(listOf("Январь", "Февраль", "Март"), chart.items.map { it.label })
        assertEquals(listOf(120.0, 1500.0, 45.0), chart.items.map { it.value })
        assertEquals("1 500", chart.items[1].valueText)
    }

    @Test
    fun `chart with fewer than two numbers falls back to code`() {
        val blocks = parseMarkdownBlocks("```chart\nтолько: 5\n```")
        assertEquals(listOf(MdBlock.Code("только: 5")), blocks)
    }

    @Test
    fun `other code blocks stay code`() {
        assertEquals(listOf(MdBlock.Code("a: 1\nb: 2")), parseMarkdownBlocks("```\na: 1\nb: 2\n```"))
    }

    @Test
    fun `chart numbers accept comma decimals and symbols`() {
        assertEquals(3.5, parseChartNumber("3,5 кг")!!, 0.0)
        assertEquals(null, parseChartNumber("много"))
    }

    @Test
    fun `the screen reader gets the answer without markup`() {
        val answer = "## Чай\n**Кратко:** заварить `5` минут\n| Сорт | Вода |\n|---|---|\n| Зелёный | 80° |\n" +
            "```scheme\ntype: steps\ntitle: Порядок\n[cup] Чашка: ополоснуть\n[clock] Ждать\n```"

        assertEquals(
            "Чай\nКратко: заварить 5 минут\nСорт, Вода\nЗелёный, 80°\nПорядок\n• Чашка: ополоснуть\n• Ждать",
            spokenAnswer(answer)
        )
    }
}
