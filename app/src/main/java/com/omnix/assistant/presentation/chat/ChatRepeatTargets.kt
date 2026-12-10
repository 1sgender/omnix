package com.omnix.assistant.presentation.chat

import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole

/**
 * Что отправить по «Повторить» / «Ещё раз» под сообщением OMNIX.
 *
 * @param question последний вопрос пользователя перед этим сообщением.
 * @param replaceIds неудачная пара «вопрос + ошибка», которую повтор убирает
 *   из ленты (ошибка сразу после своего вопроса); пусто — ничего не убирать.
 */
data class ChatRepeatTarget(val question: String, val replaceIds: List<Long>)

/** id ответа или ошибки → что отправить при повторе. */
fun chatRepeatTargets(messages: List<Message>): Map<Long, ChatRepeatTarget> {
    val targets = HashMap<Long, ChatRepeatTarget>()
    var lastQuestion: Message? = null
    var previous: Message? = null
    for (m in messages) {
        when (m.role) {
            MessageRole.USER -> lastQuestion = m
            MessageRole.ASSISTANT -> lastQuestion?.let { q ->
                targets[m.id] = ChatRepeatTarget(q.text, emptyList())
            }
            MessageRole.ERROR -> lastQuestion?.let { q ->
                val replaceIds = if (previous?.id == q.id) listOf(q.id, m.id) else emptyList()
                targets[m.id] = ChatRepeatTarget(q.text, replaceIds)
            }
            else -> Unit
        }
        previous = m
    }
    return targets
}
