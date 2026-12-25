package com.omnix.assistant.domain.chat

import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole

/**
 * «А где он жил раньше?» — без прошлого вопроса неясно, о ком речь, и поиск по памяти ничего не
 * найдёт. Для поиска берутся оба вопроса; сам вопрос уходит к ИИ дословно, вместе с историей.
 */
object FollowUp {

    private const val PREVIOUS_CHARS = 300

    private val WORDS = Regex("[^\\p{L}]+")

    private val REFERENCES = setOf(
        "он", "она", "оно", "они", "его", "её", "ее", "их", "ему", "ей", "им", "ним", "ней", "нему", "нём", "нем",
        "него", "неё", "нее", "них", "там", "туда", "оттуда", "это", "этот", "эта", "эти", "этого", "этом", "этой",
        "ol", "ony", "onuň", "oňa", "onda", "olar", "olary", "olaryň", "şol",
        "he", "she", "it", "they", "him", "her", "his", "them", "their", "there", "that"
    )

    /** Текст для поиска по памяти: вопрос, а если он ссылается на сказанное — вместе с прошлым вопросом. */
    fun searchText(prompt: String, history: List<Message>): String {
        if (prompt.lowercase().split(WORDS).none { it in REFERENCES }) return prompt
        val previous = history.lastOrNull { it.role == MessageRole.USER }?.text?.take(PREVIOUS_CHARS)
        return if (previous.isNullOrBlank()) prompt else "$previous\n$prompt"
    }
}
