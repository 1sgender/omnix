package com.omnix.assistant.agent.tools.accessibility.screen

import com.omnix.assistant.agent.fast.CommandFuzzy

/** Прямоугольник элемента на экране. */
data class ScreenBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val area: Long get() = width.toLong() * height

    operator fun contains(other: ScreenBox): Boolean =
        other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom
}

/** Элемент экрана без ссылок на Android: выбор кнопки проверяется обычными тестами. */
data class ScreenElement(
    /** Номер в снимке экрана: по нему исполнитель находит сам элемент. */
    val index: Int,
    val text: String = "",
    val description: String = "",
    val hint: String = "",
    /** Имя элемента в приложении, например «search_button»: не зависит от языка. */
    val id: String = "",
    /** Нажимается сам. */
    val clickable: Boolean = false,
    /** Лежит внутри нажимаемого: нажмётся тот. */
    val insideClickable: Boolean = false,
    val editable: Boolean = false,
    val focused: Boolean = false,
    val password: Boolean = false,
    /** Номер списка, в котором лежит; -1 — не в списке. */
    val list: Int = -1,
    val box: ScreenBox = ScreenBox(0, 0, 0, 0)
) {
    val tappable: Boolean get() = clickable || insideClickable || editable
    val label: String get() = text.ifEmpty { description }.ifEmpty { hint }
}

/** Поиск нужного элемента по словам человека или ИИ. */
object ScreenMatcher {

    /** Кнопка с одной из надписей [labels]; первая надпись важнее следующих. */
    fun find(elements: List<ScreenElement>, labels: List<String>): ScreenElement? =
        elements.mapNotNull { element ->
            val score = labels.withIndex().maxOfOrNull { (i, label) -> score(element, label) - i } ?: 0
            if (score < MIN_SCORE) null else element to score
        }.sortedWith(
            compareByDescending<Pair<ScreenElement, Int>> { it.second }
                .thenBy { it.first.box.top }
                .thenBy { it.first.box.left }
        ).firstOrNull()?.first

    /** Поле ввода: то, где стоит курсор, иначе самое верхнее. */
    fun field(elements: List<ScreenElement>): ScreenElement? {
        val fields = elements.filter { it.editable }
        return fields.firstOrNull { it.focused } ?: fields.minByOrNull { it.box.top }
    }

    /** Что лежит внутри [container], сверху вниз. */
    fun inside(elements: List<ScreenElement>, container: ScreenElement): List<ScreenElement> =
        elements.filter { it !== container && it.box.area > 0 && it.box in container.box }
            .sortedWith(compareBy<ScreenElement> { it.box.top }.thenBy { it.box.left })

    /** Пункты самого большого списка по порядку; мелкие кнопки внутри пунктов, ярлыки-фильтры и реклама не считаются. */
    fun items(elements: List<ScreenElement>): List<ScreenElement> {
        val candidates = elements.filter {
            it.clickable && !it.insideClickable && it.list >= 0 && it.box.area > 0 && !isAd(elements, it)
        }
        val main = candidates.groupBy { it.list }.maxByOrNull { (_, items) -> items.sumOf { it.box.area } }?.value ?: return emptyList()
        val widest = main.maxOf { it.box.width }
        return main.filter { it.box.width >= widest * MIN_ITEM_WIDTH_SHARE }
            .sortedWith(compareBy<ScreenElement> { it.box.top }.thenBy { it.box.left })
    }

    private fun isAd(elements: List<ScreenElement>, item: ScreenElement): Boolean =
        (inside(elements, item) + item).any { part ->
            listOf(part.text, part.description).any { ScreenRisk.words(it).firstOrNull() in AD_MARKS && ScreenRisk.words(it).size <= AD_WORDS }
        }

    private fun score(element: ScreenElement, wanted: String): Int {
        val words = ScreenRisk.words(wanted)
        if (words.isEmpty()) return 0
        val phrase = words.joinToString(" ")
        val best = listOf(element.text, element.description, element.hint).maxOf { textScore(it, words, phrase) }
        val byId = if (idWords(element.id).containsAll(words)) ID_SCORE else 0
        val score = maxOf(best, byId)
        return if (score == 0 || element.tappable) score else score - NOT_TAPPABLE_PENALTY
    }

    private fun textScore(text: String, words: List<String>, phrase: String): Int {
        val own = ScreenRisk.words(text)
        if (own.isEmpty()) return 0
        val said = own.joinToString(" ")
        val extra = own.size - words.size
        return when {
            said == phrase -> EXACT
            // Абзац, в котором встретилось слово, — не кнопка.
            extra > MAX_EXTRA_WORDS -> 0
            said.startsWith("$phrase ") -> STARTS - extra
            " $said ".contains(" $phrase ") -> CONTAINS - extra
            isTypo(said, phrase) -> TYPO
            // «Комментарии» по просьбе «комментарий», «Настройки приложения» — «настройка приложения».
            extra >= 0 && words.all { word -> own.any { sameStem(it, word) } } -> STEM - extra
            else -> 0
        }
    }

    private fun isTypo(said: String, phrase: String): Boolean {
        val limit = when {
            phrase.length >= LONG_WORD -> 2
            phrase.length >= SHORT_WORD -> 1
            else -> return false
        }
        return kotlin.math.abs(said.length - phrase.length) <= limit && CommandFuzzy.distance(said, phrase, limit) <= limit
    }

    private fun sameStem(a: String, b: String): Boolean {
        val shorter = minOf(a.length, b.length)
        if (shorter < SHORT_WORD) return a == b
        val common = a.commonPrefixWith(b).length
        return common >= SHORT_WORD && common >= shorter - MAX_ENDING
    }

    private fun idWords(id: String): List<String> =
        id.replace(CAMEL, "$1 $2").lowercase().split('_', ' ', '-', '.').filter { it.isNotEmpty() }

    private val AD_MARKS = setOf("реклама", "sponsored", "спонсируемое", "спонсировано", "reklam", "reklama", "жарнама")
    private const val AD_WORDS = 3

    private val CAMEL = Regex("([a-z])([A-Z])")
    private const val EXACT = 100
    private const val STARTS = 80
    private const val CONTAINS = 65
    private const val TYPO = 60
    private const val STEM = 55
    private const val ID_SCORE = 50
    private const val NOT_TAPPABLE_PENALTY = 15
    private const val MIN_SCORE = 40
    private const val MAX_EXTRA_WORDS = 7
    private const val SHORT_WORD = 4
    private const val LONG_WORD = 8
    private const val MAX_ENDING = 3
    private const val MIN_ITEM_WIDTH_SHARE = 0.45
}
