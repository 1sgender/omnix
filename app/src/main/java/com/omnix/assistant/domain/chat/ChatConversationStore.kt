package com.omnix.assistant.domain.chat

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Какой разговор сейчас открыт в чате.
 *
 * Чат — один большой разговор (решение владельца 2026-12-22: «сделать 1 большой
 * чат как в Claude Code»; до этого, с 2026-10-21, каждый запуск начинал новый).
 * Приложение открывается там, где остановились: id разговора переживает
 * перезапуск процесса ([Memory]). Новый разговор начинается только кнопкой
 * «Новый чат» или после удаления открытого; из истории можно открыть любой.
 *
 * id разговора — момент его начала (мс). Сообщения, сохранённые до появления
 * разговоров, лежат в разговоре [LEGACY_CONVERSATION_ID].
 */
@Singleton
class ChatConversationStore(private val memory: Memory) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(PreferencesMemory(context))

    /** Только в памяти процесса — для тестов. */
    constructor() : this(ProcessMemory())

    /** Где хранится id открытого разговора между запусками. */
    interface Memory {
        fun load(): Long?
        fun save(conversationId: Long)
    }

    private val remembered: Long? = memory.load()

    private val _currentId = MutableStateFlow(remembered ?: System.currentTimeMillis())

    /** Разговор, в который пишутся новые сообщения и из которого берётся контекст для ИИ. */
    val currentId: StateFlow<Long> = _currentId.asStateFlow()

    /** Самый поздний id, выданный новому разговору: открытый из истории может быть старше. */
    private var lastStartedId = _currentId.value

    /** Разговор ещё не выбран: первый запуск этой версии, запомненного id нет. */
    @Volatile
    private var undecided = remembered == null

    private val _visibleMessages = MutableStateFlow(PAGE_MESSAGES)

    /** Сколько последних сообщений показывает лента: длинный чат грузится страницами. */
    val visibleMessages: StateFlow<Int> = _visibleMessages.asStateFlow()

    /** «Показать более ранние»: ещё одна страница открытого разговора. */
    fun showEarlier() {
        _visibleMessages.value += PAGE_MESSAGES
    }

    /**
     * Новый пустой разговор; id больше всех выданных, даже в ту же миллисекунду.
     * Сравнение только с текущим не годится: после «открыть прошлый чат» текущий
     * старше, и новый id мог совпасть с уже выданным — новый чат показал бы чужие сообщения.
     */
    @Synchronized
    fun startNew() {
        lastStartedId = maxOf(System.currentTimeMillis(), lastStartedId + 1, _currentId.value + 1)
        select(lastStartedId)
    }

    /** Продолжить разговор из истории. */
    @Synchronized
    fun open(conversationId: Long) = select(conversationId)

    /**
     * Первый запуск без запомненного разговора: продолжаем последний из базы
     * ([latest]), а не открываем пустой чат поверх существующей переписки.
     */
    suspend fun resumeLatest(latest: suspend () -> Long?) {
        if (!undecided) return
        val found = latest()
        synchronized(this) {
            if (undecided && found != null) select(found)
        }
    }

    private fun select(conversationId: Long) {
        undecided = false
        if (_currentId.value != conversationId) _visibleMessages.value = PAGE_MESSAGES
        _currentId.value = conversationId
        memory.save(conversationId)
    }

    private class ProcessMemory : Memory {
        override fun load(): Long? = null
        override fun save(conversationId: Long) = Unit
    }

    private class PreferencesMemory(context: Context) : Memory {
        private val preferences = context.getSharedPreferences("omnix_chat", Context.MODE_PRIVATE)

        override fun load(): Long? =
            if (preferences.contains(KEY_CURRENT)) preferences.getLong(KEY_CURRENT, LEGACY_CONVERSATION_ID) else null

        override fun save(conversationId: Long) {
            preferences.edit().putLong(KEY_CURRENT, conversationId).apply()
        }
    }

    companion object {
        /** Сообщения, сохранённые до разделения чата на разговоры (миграция 5 → 6). */
        const val LEGACY_CONVERSATION_ID = 0L

        /** Страница ленты: столько сообщений видно сразу и добавляет «Показать более ранние». */
        const val PAGE_MESSAGES = 200

        private const val KEY_CURRENT = "current_conversation"
    }
}
