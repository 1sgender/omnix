package com.omnix.assistant.agent.memory.v2.recall

import com.omnix.assistant.agent.memory.v2.City
import com.omnix.assistant.agent.memory.v2.MemoryIntentDetector
import com.omnix.assistant.agent.memory.v2.MemoryText
import com.omnix.assistant.agent.memory.v2.TimeExpressions
import com.omnix.assistant.domain.chat.FollowUp

/**
 * Вопрос, на который телефон отвечает сам, пока облако молчит.
 *
 * Модели, которая отсеяла бы лишнее, здесь нет, поэтому общей темы мало: «как приготовить плов» и
 * «люблю зелёный чай» — оба про еду, но одно другому не ответ (аудит 25.12). Слова вопроса должны
 * найтись в самой записи.
 *
 * @param about вопрос вместе с прошлым, если этот на него ссылается («а где он жил раньше?»).
 */
class DirectQuestion(question: String, about: String = question) {

    /** Слово вопроса; одно и то же действие разными словами («живёт», «жил») — одно слово. */
    private class Word(val stems: Set<String>, val themes: Set<String>)

    /** «Он», «там», «это»: о чём речь, видно только из прошлого вопроса. */
    val refersBack: Boolean = FollowUp.refersBack(question)

    /** О чём спросили, без слов самого вопроса. */
    val topic: String = about.lines().joinToString(" ") { RecallQuestion.of(it).topic }

    val asksAboutPast: Boolean = TimeExpressions.asksAboutPast(question)

    /** Вопрос о своей жизни: «где живёт мой брат», а не «где живёт президент». */
    val isPersonal: Boolean = MemoryIntentDetector.isPersonal(about)

    /** Записью вообще можно ответить: это вопрос, понятно о ком, и просят не совет «как сделать». */
    val isAnswerable: Boolean = RecallQuestion.isQuestion(question) && !HOW_TO.containsMatchIn(question) && !(refersBack && about == question)

    private val howMany = HOW_MANY.containsMatchIn(question)
    private val where = WHERE.containsMatchIn(question)

    private val words: List<Word> = wordsOf(topic)

    /** Слова самого вопроса без прошлого: на «а где он живёт?» имя из прошлого вопроса — не ответ. */
    private val ownWords: List<Word> = if (refersBack) wordsOf(RecallQuestion.of(question).topic) else emptyList()

    /** Имена обязательны: город друга Мергена — не ответ про друга Амана. */
    private val names: List<String> = NAME.findAll(about).map { MemoryText.stem(it.value) }.toList()

    private fun wordsOf(text: String): List<Word> {
        val language = MemoryText.language(text)
        val (actions, others) = MemoryText.words(text).distinct()
            .filter { it.length >= 2 && it !in MemoryText.STOP_WORDS && it !in WHEN_WORDS && !FollowUp.isReference(it) }
            .map { Word(setOf(MemoryText.stem(it, language)), MemoryText.concepts(it) intersect SAME_ACTION) }
            .partition { it.themes.isNotEmpty() }
        return others + actions.groupBy { it.themes }.map { (themes, same) -> Word(same.flatMapTo(HashSet()) { it.stems }, themes) }
    }

    /** В записи есть почти все слова вопроса, а на «сколько» — и число. */
    fun isAnsweredBy(record: String): Boolean = covers(record, themes = emptySet())

    /** То же для фразы из разговора: «живёт» и «переехал» — об одном, а на «где» нужно место. */
    fun isAnsweredByWords(said: String): Boolean =
        covers(said, themes = MemoryText.concepts(said)) && (!where || PLACE.containsMatchIn(said) || City.find(said) != null)

    private fun covers(text: String, themes: Set<String>): Boolean {
        if (words.isEmpty() || (howMany && !NUMBER.containsMatchIn(text))) return false
        val stems = MemoryText.stems(text)
        fun said(stem: String) = stems.any { MemoryText.sameStem(stem, it) }
        fun found(word: Word) = word.stems.any(::said) || word.themes.any { it in themes }
        return names.all(::said) && words.any { it.stems.any(::said) } &&
            listOf(words, ownWords).all { asked -> asked.count(::found) >= asked.size * CLEAR_SHARE }
    }

    private companion object {
        /** Не меньше двух третей слов вопроса. */
        const val CLEAR_SHARE = 0.66f

        /** Понятия-действия. «Семья» сюда не входит: мама, которая живёт в Мары, — не ответ про брата. */
        val SAME_ACTION = setOf("home", "work", "study")

        val WHEN_WORDS = setOf("раньше", "прежде", "сейчас", "теперь", "before", "previously", "now", "öň", "ozal", "indi", "häzir")

        const val B = "(?<![\\p{L}\\p{N}])"
        const val E = "(?![\\p{L}\\p{N}])"

        /** «Как приготовить плов», «как мне наладить сон»; «как зовут мою мать» — не про это. */
        val HOW_TO = Regex(
            "${B}как (?:\\p{L}+ ){0,2}(?!мать$E|дочь$E)\\p{L}{2,}(?:ть|ться|ти|чь)$E|${B}how (?:to|do i|can i|should i)$E|${B}(?:nädip|nasıl|qanday qilib)$E",
            RegexOption.IGNORE_CASE
        )
        val HOW_MANY = Regex("$B(?:сколько|how (?:much|many|old)|näçe|kaç|qancha|nechta|қанша|неше)$E", RegexOption.IGNORE_CASE)
        val WHERE = Regex("$B(?:где|куда|откуда|where|nire\\p{L}*|nere\\p{L}*|qayer\\p{L}*|қайда\\p{L}*|(?:в|из) как(?:ом|ого) город\\p{L}*)$E", RegexOption.IGNORE_CASE)
        /** Слово с большой буквы не в начале вопроса. */
        val NAME = Regex("(?<=[\\p{L}\\p{N},] )\\p{Lu}\\p{L}+")
        val PLACE = Regex("$B(?:в|во|на|из|под|за|около|возле|рядом|in|at|on|near|from|to)\\s+\\p{L}{2,}", RegexOption.IGNORE_CASE)
        val NUMBER = Regex(
            "\\p{N}|$B(?:од(?:ин|на|но)|дв[ае]|три|четыре|пять|шесть|семь|восемь|девять|\\p{L}+дцать|сорок|\\p{L}+десят|девяносто|сто|двести|\\p{L}+ста|" +
                "\\p{L}+сот|тысяч\\p{L}*|миллион\\p{L}*|полтор\\p{L}*|one|two|three|four|five|six|seven|eight|nine|ten|hundred|thousand|" +
                "bir|iki|üç|dört|bäş|alty|ýedi|sekiz|dokuz|on|ýigrimi|otuz|kyrk|elli|ýüz|müň)$E",
            RegexOption.IGNORE_CASE
        )
    }
}
