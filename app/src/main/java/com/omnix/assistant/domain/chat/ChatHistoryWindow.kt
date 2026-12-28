package com.omnix.assistant.domain.chat

import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole

/**
 * Сколько прошлых реплик видит модель. Чат теперь один длинный, и десяти последних мало: «а
 * второй вариант?» относится к сказанному раньше. Короткие реплики берутся до [MAX_MESSAGES], но
 * не длиннее [CHAR_BUDGET] вместе: с большей историей сервер считает запрос тяжёлым.
 */
object ChatHistoryWindow {

    const val MAX_MESSAGES = 20
    const val ALWAYS = 10
    private const val CHAR_BUDGET = 3_900

    /** Сколько сообщений читать из базы: само окно и только что сохранённый вопрос. */
    const val FETCH = MAX_MESSAGES + 1

    /**
     * [recent] — старые первыми; последняя запись — сам вопрос [prompt], он уходит модели отдельно.
     * Ответы со сведениями телефона (кто звонил, что в календаре) заменяются пометкой ([PhoneOnlyText]).
     */
    fun select(recent: List<Message>, prompt: String): List<Message> {
        val last = recent.lastOrNull()
        val past = if (last != null && last.role == MessageRole.USER && last.text == prompt) recent.dropLast(1) else recent
        var count = minOf(ALWAYS, past.size)
        var chars = past.takeLast(count).sumOf { it.text.length }
        while (count < minOf(MAX_MESSAGES, past.size)) {
            chars += past[past.size - count - 1].text.length
            if (chars > CHAR_BUDGET) break
            count++
        }
        return past.takeLast(count).map { if (PhoneOnlyText.isMarked(it.text)) it.copy(text = PhoneOnlyText.FOR_MODEL) else it }
    }

    /** Что модель видит на месте красной ошибки. */
    const val FAILED_ANSWER = "Не получилось ответить: была ошибка."

    /** Что модель видит на месте карточки напоминания. */
    const val REMINDER_SET = "Напоминание поставлено."

    /**
     * История для модели: только реплики человека и OMNIX. Ошибка становится короткой репликой
     * OMNIX: без неё неудавшийся вопрос выглядел неотвеченным, и на «Реши: 15% от 2400» модель
     * отвечала погодой, о которой спросили до этого (23.12). Повторы одной ошибки не нужны.
     * С карточкой напоминания так же: без ответа просьба казалась невыполненной, и на вопрос о
     * президенте Франции модель ставила напоминание «выпить воды» ещё раз (24.12).
     */
    fun forModel(history: List<Message>): List<Message> {
        val turns = mutableListOf<Message>()
        for (message in history) {
            if (message.text.isBlank()) continue
            when (message.role) {
                MessageRole.USER, MessageRole.ASSISTANT -> turns += message
                MessageRole.ERROR ->
                    if (turns.lastOrNull()?.role == MessageRole.USER) {
                        turns += message.copy(role = MessageRole.ASSISTANT, text = FAILED_ANSWER)
                    }
                MessageRole.REMINDER -> turns += message.copy(role = MessageRole.ASSISTANT, text = REMINDER_SET)
                else -> Unit
            }
        }
        return turns
    }
}
