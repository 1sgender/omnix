package com.omnix.assistant.agent.memory.copy

import com.omnix.assistant.agent.journal.JournalStore
import com.omnix.assistant.agent.memory.v2.BackupPayload
import com.omnix.assistant.agent.memory.v2.ChatCopy
import com.omnix.assistant.agent.memory.v2.CopiedMessage
import com.omnix.assistant.agent.memory.v2.MemoryBackupService
import com.omnix.assistant.agent.memory.v2.embed.E5Small
import com.omnix.assistant.agent.memory.v2.recall.HiddenMemory
import com.omnix.assistant.agent.memory.v2.store.Memory2Runtime
import com.omnix.assistant.agent.memory.v2.store.MemorySettingsStore
import com.omnix.assistant.agent.memory.v2.store.RoomSaidLog
import com.omnix.assistant.data.local.dao.MessageDao
import com.omnix.assistant.data.local.entity.MessageEntity
import javax.inject.Inject

/** Откуда берётся содержимое копии и куда оно возвращается. */
interface CopySource {
    /** null — память или список скрытого сейчас не прочитать: копия вышла бы неполной или раскрыла бы скрытое. */
    suspend fun content(): BackupPayload?

    /** null — память недоступна. */
    suspend fun restore(payload: BackupPayload): MemoryBackupService.ImportReport?

    /** Здесь ещё ничего не говорили и не записывали. */
    suspend fun isNew(): Boolean
}

class OmnixCopySource @Inject constructor(
    private val runtime: Memory2Runtime,
    private val settings: MemorySettingsStore,
    private val journal: JournalStore,
    private val hidden: HiddenMemory,
    private val messages: MessageDao,
    private val chat: RoomChatCopy
) : CopySource {

    override suspend fun content(): BackupPayload? {
        val memory = runtime.memory() ?: return null
        val facts = hidden.factsToCopy() ?: return null
        val talks = hidden.talksToCopy() ?: return null
        return MemoryBackupService(memory.store, chat).snapshot(journal.export(), settings.current(), E5Small.MODEL_ID, facts, talks)
    }

    override suspend fun restore(payload: BackupPayload): MemoryBackupService.ImportReport? {
        val memory = runtime.memory() ?: return null
        val report = MemoryBackupService(memory.store, chat).restore(payload, hidden)
        payload.journal?.let(journal::merge)
        return report
    }

    override suspend fun isNew(): Boolean = messages.getHistoryMark().total == 0 && runtime.factsAsTurns().isEmpty()
}

/** История чата в базе телефона. */
class RoomChatCopy @Inject constructor(private val messages: MessageDao, private val said: RoomSaidLog) : ChatCopy {

    override suspend fun all(): List<CopiedMessage> = rows().map { CopiedMessage(it.id, it.role, it.timestamp, it.conversationId, it.text) }

    override suspend fun add(messages: List<CopiedMessage>): ChatCopy.Added {
        val here = rows().associateTo(HashMap()) { Triple(it.timestamp, it.role, it.text) to it.id }
        val ids = HashMap<Long, Long>()
        val missing = ArrayList<CopiedMessage>()
        for (m in messages.sortedWith(compareBy({ it.atMs }, { it.id }))) {
            here[Triple(m.atMs, m.role, m.text)]?.let { ids[m.id] = it } ?: missing.add(m)
        }
        val inserted = this.messages.insertMessages(
            missing.map { MessageEntity(role = it.role, text = it.text, timestamp = it.atMs, conversationId = it.conversation) }
        )
        missing.forEachIndexed { i, m -> ids[m.id] = inserted[i] }
        said.forgetSeen()
        return ChatCopy.Added(ids, missing.size)
    }

    private suspend fun rows(): List<MessageEntity> {
        val all = ArrayList<MessageEntity>()
        while (true) {
            val page = messages.getPage(all.lastOrNull()?.id ?: Long.MIN_VALUE, PAGE)
            all += page
            if (page.size < PAGE) return all
        }
    }

    private companion object {
        const val PAGE = 500
    }
}
