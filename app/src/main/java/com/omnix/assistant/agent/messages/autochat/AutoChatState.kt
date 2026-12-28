package com.omnix.assistant.agent.messages.autochat

import com.omnix.assistant.agent.messages.IncomingMessage
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.messages.NameMatch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Идущая переписка OMNIX вместо пользователя. */
data class AutoChatSession(
    /** Как человека назвал пользователь: имя или ник. */
    val contact: String,
    val app: MessengerApp,
    val topic: String?,
    /** Разговор в чате OMNIX, где видно ход переписки. */
    val conversationId: Long,
    /** Чат мессенджера, когда он уже известен (по уведомлению). */
    val chatKey: String? = null,
    /** Имя человека в самом мессенджере: ник «zyrokomek» там может быть «Зыро». */
    val chatName: String? = null,
    val introduced: Boolean = false,
    val replies: Int = 0,
    val startedAt: Long
) {
    val label: String get() = chatName ?: contact

    /**
     * Сообщение из этого чата. Чат узнаётся по уведомлению, до того — по имени отправителя;
     * группы не подходят никогда: переписка идёт с одним человеком.
     */
    fun matches(message: IncomingMessage): Boolean {
        if (message.app != app || message.conversation != null) return false
        if (chatKey != null) return message.notificationKey == chatKey || message.sender == chatName
        return NameMatch.matchesExactly(contact.removePrefix("@"), message.sender) || samePhone(contact, message.sender)
    }

    /** Человека нет в контактах: и просьба, и мессенджер знают его по номеру, «865…» и «+993 65 …» — одно и то же. */
    private fun samePhone(ours: String, theirs: String): Boolean {
        if (ours.any { it.isLetter() } || theirs.any { it.isLetter() }) return false
        val digits = ours.filter { it.isDigit() }.takeLast(PHONE_TAIL)
        return digits.length == PHONE_TAIL && theirs.filter { it.isDigit() }.endsWith(digits)
    }

    private companion object {
        /** Номер без кода страны и местной восьмёрки: 8 цифр. */
        const val PHONE_TAIL = 8
    }
}

/** Идёт ли переписка вместо пользователя и вопрос «где переписываться?». Только в памяти. */
@Singleton
class AutoChatState @Inject constructor() {

    private val _session = MutableStateFlow<AutoChatSession?>(null)
    val session: StateFlow<AutoChatSession?> = _session.asStateFlow()
    val active: Boolean get() = _session.value != null

    private var question: Pair<AutoChatRequest, Long>? = null

    internal fun set(session: AutoChatSession?) {
        _session.value = session
    }

    /** Сообщение возьмёт на себя переписка: вслух его читать не нужно. */
    fun handles(message: IncomingMessage): Boolean = _session.value?.matches(message) == true

    fun askWhere(request: AutoChatRequest, nowMs: Long = System.currentTimeMillis()) = synchronized(this) {
        question = request to nowMs + QUESTION_TTL_MS
    }

    /** Спросили, где переписываться, и ждём ответа. */
    fun isAsking(nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(this) { question?.let { it.second > nowMs } == true }

    /** Забирает вопрос: следующая фраза либо отвечает на него, либо он больше не нужен. */
    fun takeQuestion(nowMs: Long = System.currentTimeMillis()): AutoChatRequest? = synchronized(this) {
        val current = question?.takeIf { it.second > nowMs }?.first
        question = null
        current
    }

    private companion object {
        const val QUESTION_TTL_MS = 60_000L
    }
}
