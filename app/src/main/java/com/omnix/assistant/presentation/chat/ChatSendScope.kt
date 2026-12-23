package com.omnix.assistant.presentation.chat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Где живёт отправка сообщения из чата.
 *
 * Раньше запрос шёл в viewModelScope экрана чата, а экран уничтожается при
 * каждом уходе на «Главную» или «Назад»: запрос отменялся, ответ не
 * сохранялся, вопрос оставался без ответа и без «Повторить». Здесь запрос
 * доживает до конца и кладёт ответ в историю, даже если экран уже закрыт;
 * новый экран чата по [sendingConversationId] показывает «думает».
 */
@Singleton
class ChatSendScope @Inject constructor() {

    // Лениво: Dispatchers.Main берётся при первой отправке, а не при создании
    // (в JVM-тестах Main подменяется в @Before).
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    private val _sendingConversationId = MutableStateFlow<Long?>(null)

    /** Разговор, в котором сейчас ждут ответа; null — ничего не отправляется. */
    val sendingConversationId: StateFlow<Long?> = _sendingConversationId.asStateFlow()

    private var current: Job? = null

    fun launch(conversationId: Long, block: suspend CoroutineScope.() -> Unit): Job {
        _sendingConversationId.value = conversationId
        return scope.launch {
            try {
                block()
            } finally {
                _sendingConversationId.value = null
            }
        }.also { current = it }
    }

    /** «Остановить» под вопросом: ответ больше не ждём. */
    fun cancel() {
        current?.cancel()
        current = null
    }
}
