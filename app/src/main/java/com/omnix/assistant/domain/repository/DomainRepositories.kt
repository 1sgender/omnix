package com.omnix.assistant.domain.repository

import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.domain.models.ConversationSummary
import com.omnix.assistant.domain.models.Message
import kotlinx.coroutines.flow.Flow

interface MessageRepository {
    /** Сообщения текущего разговора; переключается вместе с разговором. */
    fun getMessagesStream(): Flow<List<Message>>

    /** Последние сообщения текущего разговора по порядку — контекст для ИИ. */
    suspend fun getRecentMessages(limit: Int = 10): List<Message>
    suspend fun getLastMessage(): Message?

    /** Сообщение без разговора (conversationId = 0) записывается в текущий. */
    suspend fun insertMessage(message: Message): Long

    /** Все прошлые разговоры, свежие первыми. */
    fun getConversations(): Flow<List<ConversationSummary>>
    suspend fun deleteConversation(conversationId: Long)

    /** Стирает все разговоры. */
    suspend fun clearHistory()
    suspend fun deleteMessageById(id: Long)
}

interface AIRepository {
    suspend fun generateResponse(
        prompt: String,
        systemPrompt: String,
        history: List<Message> = emptyList()
    ): Resource<String>

    /**
     * Облачный запрос с контекстом решения (Этап 3).
     *
     * Контекст нужен серверу: OMNIX API применяет privacy-политику как вторую
     * линию защиты и учитывает источник запроса. Реализация обязательна:
     * default fallback не должен терять privacy metadata.
     *
     * @param history CR-03: последние сообщения диалога, которые сервер
     *                прокинет в провайдера как messages.
     */
    suspend fun generateResponse(
        prompt: String,
        systemPrompt: String,
        source: String,
        privacyLevel: String,
        requiresWeb: Boolean,
        cloudExplicitlyAllowed: Boolean = false,
        history: List<Message> = emptyList(),
        /** OBSERVABILITY: сквозной id (`omx_…`); пусто = реализация сгенерирует свой. */
        requestId: String = ""
    ): Resource<String>

    /** Открывает соединение с сервером заранее, пока человек ещё говорит или печатает. */
    fun warmUp() = Unit
}

interface SettingsRepository {
    val systemPromptFlow: Flow<String>
    val speechRateFlow: Flow<Float>
    val speechPitchFlow: Flow<Float>
    val userNameFlow: Flow<String>
    val selectedModelFlow: Flow<String>
    val isHeadsetOnlyModeFlow: Flow<Boolean>
    val wakeWordSensitivityFlow: Flow<Float>
    
    suspend fun setSystemPrompt(prompt: String)
    suspend fun setSpeechRate(rate: Float)
    suspend fun setSpeechPitch(pitch: Float)
    suspend fun setUserName(name: String)
    suspend fun setSelectedModel(model: String)
    suspend fun setHeadsetOnlyMode(enabled: Boolean)
    suspend fun setWakeWordSensitivity(sensitivity: Float)
    suspend fun resetDefaults()
}
