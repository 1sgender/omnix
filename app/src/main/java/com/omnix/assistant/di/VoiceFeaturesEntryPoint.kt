package com.omnix.assistant.di

import com.omnix.assistant.agent.decision.ExecutionDecisionEngine
import com.omnix.assistant.agent.journal.JournalStore
import com.omnix.assistant.agent.messages.IncomingMessageStore
import com.omnix.assistant.agent.tools.communication.MessengerReadTool
import com.omnix.assistant.agent.tools.communication.MessengerReplyTool
import com.omnix.assistant.agent.tools.productivity.JournalTool
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Доступ к голосовым функциям вне Hilt-классов: инструментальные тесты на эмуляторе
 * проверяют настоящий граф приложения (те же синглтоны, что у слушателя уведомлений).
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface VoiceFeaturesEntryPoint {
    fun incomingMessageStore(): IncomingMessageStore
    fun messengerReadTool(): MessengerReadTool
    fun messengerReplyTool(): MessengerReplyTool
    fun journalStore(): JournalStore
    fun journalTool(): JournalTool
    fun executionDecisionEngine(): ExecutionDecisionEngine
}
