package com.omnix.assistant.agent.fast

import com.omnix.assistant.domain.chat.SmallTalk

/**
 * То, на что отвечают словами, а не действием: вопрос, приветствие, «расскажи …».
 *
 * К «какая столица Франции» добавить нечего, поэтому ждать после неё, как после обрыва, незачем, и
 * ответ можно готовить, пока ещё идёт пауза (владелец 26.12: отвечать втрое быстрее). Просьбы
 * позвонить, написать или напомнить сюда не попадают: их договаривают долго, а ошибка дороже.
 */
object SpokenRequest {

    enum class Kind {
        /** «Почему небо голубое», «привет». */
        QUESTION,

        /** «Расскажи сказку» … «про дракона»: договаривают чаще, чем вопрос. */
        STORY
    }

    private const val MAX_WORDS = 14
    private val NOT_IN_WORD = Regex("[^\\p{L}\\p{N}'’ʻ‘`-]+")

    /** С чего начинают до самого вопроса: «а сколько…», «скажи, почему…». */
    private val LEAD_IN = setOf(
        "а", "и", "ну", "так", "слушай", "скажи", "подскажи", "пожалуйста", "омни", "омникс",
        "and", "so", "well", "ok", "okay", "please", "omni", "omnix"
    )

    /** В русском и английском вопрос начинается с этих слов; последним такое слово — обрыв. */
    private val FIRST = setOf(
        "что", "чего", "чему", "чем", "кто", "кого", "кому", "кем", "где", "куда", "откуда", "когда", "почему", "зачем", "сколько", "скольки", "как",
        "какой", "какая", "какое", "какие", "какого", "каком", "какую", "каким", "каких", "чей", "чья", "чьё", "чьи",
        "what", "what's", "who", "who's", "where", "where's", "when", "why", "which", "whose", "how", "how's"
    )

    /** «В каком году», «на какой планете», «in what year»: вопрос со второго слова. */
    private val PREPOSITIONS = setOf("в", "во", "на", "с", "со", "до", "из", "о", "об", "от", "у", "к", "по", "за", "для", "in", "at", "on", "for")

    /** В туркменском, турецком, узбекском и казахском вопросительное слово стоит где угодно, часто в конце. */
    private val ANYWHERE = setOf(
        "ли",
        "näme", "nämä", "kim", "nirede", "nirä", "nireden", "haçan", "näçe", "näçinji", "nähili", "haýsy", "nädip",
        "ne", "nerede", "nereye", "nereden", "nasıl", "neden", "niye", "niçin", "hangi", "kaç", "mi", "mı", "mu", "mü",
        "nima", "nimaga", "qayerda", "qayerga", "qachon", "qancha", "nechta", "nega", "qanday", "qaysi",
        "қайда", "қашан", "қанша", "неше", "неге", "кім", "қандай", "қалай", "қайсы", "ма", "ме", "ба", "бе", "па", "пе"
    )

    private val STORY_FIRST = listOf("расскаж", "объясн", "поясни", "посовет", "придума", "опиши", "explain", "describe")
    private val STORY_ANYWHERE = listOf(
        "tell me", "gürrüň ber", "düşündir", "maslahat ber", "anlat", "açıkla", "tushuntir", "aytib ber", "maslahat ber", "түсіндір", "айтып бер"
    )

    /** null — это не вопрос, фраза обрывается на полуслове или слишком длинная, чтобы судить. */
    fun kindOf(text: String): Kind? {
        if (SmallTalk.isOnly(text)) return Kind.QUESTION
        val all = text.lowercase().split(NOT_IN_WORD).filter { it.isNotEmpty() }
        val words = all.dropWhile { it in LEAD_IN }
        if (words.size < 2 || words.size > MAX_WORDS || words.last() in FIRST) return null
        val start = if (words.first() in PREPOSITIONS) words[1] else words.first()
        if (start in FIRST || words.any { it in ANYWHERE }) return Kind.QUESTION
        val phrase = words.joinToString(" ")
        return Kind.STORY.takeIf { STORY_FIRST.any(words.first()::startsWith) || STORY_ANYWHERE.any(phrase::contains) }
    }
}
