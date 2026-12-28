package com.omnix.assistant.domain.chat

/**
 * Ответ, взятый из самого телефона: кто звонил, что в календаре, какие уведомления. Человек видит
 * его в чате и слышит, а облаку вместо него уходит [FOR_MODEL].
 *
 * Метка — невидимый знак в самом тексте: ответ проходит через план из нескольких шагов, вопрос
 * «Подтвердить?» и историю чата, и пометка идёт вместе с ним, что бы к нему ни приклеили.
 */
object PhoneOnlyText {

    private const val MARK = '\u2063'

    /** Модель должна понимать, что ответ был, и как сослаться на человека, которого она не видит. */
    const val FOR_MODEL =
        "[Ответил сведениями с телефона: звонки, контакты, календарь или уведомления. Они не покидают телефон. " +
            "Если речь о человеке из них, передай инструменту «последний звонивший» или имя, которое назвал пользователь.]"

    fun mark(text: String): String = if (text.isEmpty() || isMarked(text)) text else "$MARK$text"

    fun isMarked(text: String): Boolean = MARK in text

    fun forModel(text: String): String = if (isMarked(text)) FOR_MODEL else text

    fun plain(text: String): String = text.replace(MARK.toString(), "")
}
