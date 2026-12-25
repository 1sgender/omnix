package com.omnix.assistant.agent.memory

import com.omnix.assistant.agent.memory.context.ContextSlot
import com.omnix.assistant.agent.memory.context.ConversationContext
import com.omnix.assistant.agent.memory.context.ReferenceResolver
import java.util.LinkedHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Слой 1: Working Memory (оперативная память текущего диалога).
 *
 * v0.2: вместо одной строки lastEntity хранится структурированный
 * [ConversationContext] со слотами (приложение, контакт, место, файл). В них попадает только то,
 * что OMNIX сделал сам; о ком и о чём разговор, решает ИИ по истории (см. [ReferenceResolver]).
 *
 * [contextStore] — вспомогательный кэш observation-данных (battery_percent,
 * current_time, wifi_enabled, ...). Пункт аудита #10: ограничен LRU-емкостью
 * ([MAX_CONTEXT_ENTRIES]) и TTL ([TTL_MS]) — в долгих сессиях не растёт
 * бесконечно.
 */
@Singleton
class WorkingMemory @Inject constructor(
    private val referenceResolver: ReferenceResolver
) {
    companion object {
        /** Предел записей contextStore: старейшие по использованию вытесняются (LRU). */
        const val MAX_CONTEXT_ENTRIES = 128

        /** Время жизни записи contextStore: 30 минут без обращения. */
        const val TTL_MS = 30L * 60 * 1000L

        /** Записи contextStore о самом разговоре (last_app, last_contact, …), а не о телефоне. */
        private const val DIALOGUE_KEY_PREFIX = "last_"

        /** «Ему» — это тот, кому звонили или писали в прошлой реплике: дальше разговор мог уйти к другому. */
        private const val REFERENCE_TURNS = 1
    }

    /** Запись кэша с моментом последнего обращения (для TTL). */
    private data class TimedEntry(val value: Any, var lastAccess: Long)

    /**
     * LRU-кэш: LinkedHashMap с accessOrder=true — при переполнении
     * вытесняется запись, к которой дольше всех не обращались.
     * Все обращения к mutable map и compound-обновления [context]
     * сериализованы монитором экземпляра: observation работает на Dispatchers.IO,
     * одновременно с голосовым и UI-конвейерами.
     */
    private val contextStore = object : LinkedHashMap<String, TimedEntry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TimedEntry>?): Boolean =
            size > MAX_CONTEXT_ENTRIES
    }

    @Volatile
    var context: ConversationContext = ConversationContext()
        private set

    private var conversationId: Long? = null

    /** Номер реплики человека и реплики, в которых OMNIX звонил/писал и показывал погоду. */
    private var turn = 0
    private var contactTurn = 0
    private var locationTurn = 0

    // ------------------------------------------------------------- слоты

    @Synchronized
    fun setLastApp(app: String) {
        context = context.with(ContextSlot.APP, app)
        contextStore["last_app"] = TimedEntry(app, System.currentTimeMillis())
    }

    @Synchronized
    fun getLastApp(): String? = context.lastApp

    @Synchronized
    fun setLastContact(contact: String) {
        context = context.with(ContextSlot.CONTACT, contact)
        contactTurn = turn
        contextStore["last_contact"] = TimedEntry(contact, System.currentTimeMillis())
    }

    @Synchronized
    fun getLastContact(): String? = context.lastContact

    @Synchronized
    fun setLastLocation(location: String) {
        context = context.with(ContextSlot.LOCATION, location)
        locationTurn = turn
        contextStore["last_location"] = TimedEntry(location, System.currentTimeMillis())
    }

    @Synchronized
    fun setLastAction(action: String) {
        context = context.copy(lastAction = action)
        contextStore["last_action"] = TimedEntry(action, System.currentTimeMillis())
    }

    @Synchronized
    fun getLastAction(): String? = context.lastAction

    @Synchronized
    fun setLastMessage(message: String) {
        val clean = message.trim()
        if (clean.isBlank()) return
        turn++
        context = context.copy(lastMessage = clean)
        contextStore["last_message"] = TimedEntry(clean, System.currentTimeMillis())
    }

    @Synchronized
    fun getLastMessage(): String? = context.lastMessage

    @Synchronized
    fun setLastConversation(conversation: String) {
        val clean = conversation.trim()
        if (clean.isBlank()) return
        context = context.with(ContextSlot.CONVERSATION, clean)
        contextStore["last_conversation"] = TimedEntry(clean, System.currentTimeMillis())
    }

    @Synchronized
    fun getLastConversation(): String? = context.lastConversation

    // ------------------------------------------------------- contextStore (LRU + TTL)

    /**
     * Пункт аудита #10: запись в ограниченный кэш с TTL.
     * Перед записью вытесняются истёкшие записи.
     */
    @Synchronized
    fun put(key: String, value: Any) {
        evictExpired()
        contextStore[key] = TimedEntry(value, System.currentTimeMillis())
    }

    /**
     * Пункт аудита #10: чтение с обновлением времени обращения (LRU).
     * Истёкшие записи при чтении удаляются и возвращают null.
     */
    @Synchronized
    fun get(key: String): Any? {
        val now = System.currentTimeMillis()
        val entry = contextStore[key] ?: return null
        if (now - entry.lastAccess > TTL_MS) {
            contextStore.remove(key)
            return null
        }
        entry.lastAccess = now
        return entry.value
    }

    /**
     * Удаляет записи, к которым не обращались дольше [TTL_MS].
     * Вызывается при каждом put; публичен для диагностики и тестов.
     */
    @Synchronized
    fun evictExpired(now: Long = System.currentTimeMillis()) {
        val expired = contextStore.entries
            .filter { now - it.value.lastAccess > TTL_MS }
            .map { it.key }
        expired.forEach { contextStore.remove(it) }
    }

    /** Текущее число записей contextStore (диагностика). */
    @Synchronized
    fun contextStoreSize(): Int = contextStore.size

    /**
     * Другой чат — другой разговор: тема, «он» и «это» из прежнего чата туда не переходят.
     * Иначе в новом чате на «Как тебе?» про план кофейни ИИ отвечал с телефоном из прошлого вопроса.
     */
    @Synchronized
    fun enterConversation(id: Long) {
        val previous = conversationId
        conversationId = id
        if (previous == null || previous == id) return
        context = ConversationContext()
        contextStore.keys.removeAll { it.startsWith(DIALOGUE_KEY_PREFIX) }
    }

    @Synchronized
    fun clearContext() {
        context = ConversationContext()
        contextStore.clear()
    }

    // ------------------------------------------------------- разрешение ссылок

    /** «Напиши ей» сразу после звонка маме → «напиши маме»; остальное — без изменений. */
    @Synchronized
    fun resolveContextualQuery(rawQuery: String): String = referenceResolver.rewrite(
        rawQuery,
        context.copy(
            lastContact = context.lastContact.takeIf { turn - contactTurn <= REFERENCE_TURNS },
            lastLocation = context.lastLocation.takeIf { turn - locationTurn <= REFERENCE_TURNS }
        )
    )

    @Synchronized
    fun getWorkingContextSummary(): String = context.summary()
}
