package com.omnix.assistant.domain.chat

import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole

/**
 * «А где он жил раньше?» — без прошлого вопроса неясно, о ком речь, и поиск по памяти ничего не
 * найдёт. Для поиска берутся оба вопроса; сам вопрос уходит к ИИ дословно, вместе с историей.
 */
object FollowUp {

    private const val PREVIOUS_CHARS = 300

    private const val SHORT_WORDS = 6

    private val WORDS = Regex("[^\\p{L}]+")

    private val REFERENCES = setOf(
        "он", "она", "оно", "они", "его", "её", "ее", "их", "ему", "ей", "им", "ним", "ней", "нему", "нём", "нем",
        "него", "неё", "нее", "них", "там", "туда", "оттуда", "это", "этот", "эта", "эти", "этого", "этом", "этой",
        "ol", "ony", "onuň", "oňa", "onda", "olar", "olary", "olaryň", "şol",
        "he", "she", "it", "they", "him", "her", "his", "them", "their", "there", "that"
    )

    private val OPENERS = setOf(
        "а", "и", "но", "почему", "зачем", "подробнее", "ещё", "еще", "продолжай", "например",
        "ýene", "dowam", "and", "but", "why", "more", "continue"
    )

    /** Прошлый вопрос человека и ответ на него. */
    data class Exchange(val question: String, val answer: String)

    /** «А подробнее?», «почему?»: ссылки нет, но без прошлой реплики вопрос не понять. */
    fun continues(prompt: String): Boolean = refersBack(prompt) ||
        prompt.lowercase().split(WORDS).filter { it.isNotEmpty() }.let { it.size <= SHORT_WORDS && it.firstOrNull() in OPENERS }

    /** [history] — без текущего вопроса; null — ответа на прошлый вопрос ещё не было. */
    fun lastExchange(history: List<Message>): Exchange? {
        val asked = history.indexOfLast { it.role == MessageRole.USER }
        val answer = history.drop(asked + 1).lastOrNull { it.role == MessageRole.ASSISTANT }
        return if (asked < 0 || answer == null) null else Exchange(history[asked].text.trim(), answer.text.trim())
    }

    /** «Он», «там», «это»: вопрос ссылается на сказанное раньше. */
    fun refersBack(prompt: String): Boolean = prompt.lowercase().split(WORDS).any(::isReference)

    fun isReference(word: String): Boolean = word in REFERENCES

    /** Текст для поиска по памяти: вопрос, а если он ссылается на сказанное — вместе с прошлым вопросом. */
    fun searchText(prompt: String, history: List<Message>): String {
        if (!refersBack(prompt)) return prompt
        val previous = history.lastOrNull { it.role == MessageRole.USER }?.text?.take(PREVIOUS_CHARS)
        return if (previous.isNullOrBlank()) prompt else "$previous\n$prompt"
    }
}
