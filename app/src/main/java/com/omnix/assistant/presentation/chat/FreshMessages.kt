package com.omnix.assistant.presentation.chat

/**
 * Какие сообщения пришли на глазах у человека: только они всплывают в ленте. Открытая переписка,
 * подгруженные ранние сообщения и лента, прокрученная назад, стоят на месте.
 */
internal class FreshMessages {
    private var thread: Long? = null
    private var newest = 0L
    private var note: String? = null
    private var liveShown = false

    /**
     * Вызывается до показа ленты. Первое сообщение нового чата появляется вместе с разговором:
     * [sending] отличает его от открытой старой переписки.
     */
    fun observe(threadId: Long?, lastId: Long, sending: Boolean) {
        if (threadId == thread) return
        thread = threadId
        newest = if (sending) lastId - 1 else lastId
    }

    /**
     * true один раз на каждое новое сообщение: вернувшись в экран при прокрутке, оно уже не всплывает.
     * [answer] после [claimLive] встаёт на место своего начала, которое человек уже читает.
     */
    fun claim(id: Long, answer: Boolean = false): Boolean {
        if (id <= newest) return false
        newest = id
        val continuesLive = liveShown && answer
        liveShown = false
        return !continuesLive
    }

    /** Начало ответа, который ещё пишется: всплывает один раз, новые предложения дописываются к нему. */
    fun claimLive(): Boolean = !liveShown.also { liveShown = true }

    /** То же для ответа, которого нет в истории. */
    fun claimNote(text: String): Boolean = (text != note).also { note = text }
}
