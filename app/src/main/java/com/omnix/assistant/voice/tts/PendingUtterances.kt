package com.omnix.assistant.voice.tts

import java.util.concurrent.ConcurrentHashMap

/**
 * Фразы системного голоса, поставленные в очередь и ещё не договорённые (id → текст).
 *
 * Ответ голосом идёт по предложению (QUEUE_ADD), а Android сообщает onDone после каждого.
 * Конец ответа — когда договорена последняя фраза очереди: только тогда оркестратор может
 * открыть микрофон. Раньше «Done» уходил после первого же предложения, и OMNIX начинал
 * слушать, пока ещё говорил, — и отвечал сам себе.
 */
internal class PendingUtterances {

    private val texts = ConcurrentHashMap<String, String>()

    fun add(id: String, text: String) {
        texts[id] = text
    }

    /** Текст фразы (субтитры по onRangeStart); null — фраза уже не в очереди. */
    fun textOf(id: String): String? = texts[id]

    /**
     * Фраза [id] закончилась (договорена или сорвалась).
     * @return true — в очереди больше ничего нет, ответ договорён целиком.
     */
    fun finish(id: String?): Boolean {
        id?.let { texts.remove(it) }
        return texts.isEmpty()
    }

    /** Очередь сброшена (stop/shutdown): у снятых с очереди фраз callback не придёт. */
    fun clear() {
        texts.clear()
    }
}
