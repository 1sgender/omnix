package com.omnix.assistant.core.privacy

import com.omnix.assistant.agent.journal.JournalStore
import com.omnix.assistant.agent.memory.copy.MemoryCopies
import com.omnix.assistant.agent.memory.dao.ProcedureDao
import com.omnix.assistant.agent.memory.v2.embed.SaidVectors
import com.omnix.assistant.agent.memory.v2.recall.HiddenMemory
import com.omnix.assistant.agent.memory.v2.store.Memory2Runtime
import com.omnix.assistant.data.files.ChatDocumentStore
import com.omnix.assistant.data.files.ChatImageStore
import com.omnix.assistant.domain.usecases.ClearChatHistoryUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Стирает данные на самом телефоне. Решает не он, а человек с админом (см. [DeletionApprovals]). */
interface DataEraser {
    suspend fun erase(kind: DeletionKind)
}

class PhoneDataEraser @Inject constructor(
    private val memory: Memory2Runtime,
    private val procedures: ProcedureDao,
    private val journal: JournalStore,
    private val clearChatHistory: ClearChatHistoryUseCase,
    private val images: ChatImageStore,
    private val documents: ChatDocumentStore,
    private val hidden: HiddenMemory,
    private val vectors: SaidVectors,
    private val copies: MemoryCopies
) : DataEraser {
    override suspend fun erase(kind: DeletionKind) {
        withContext(Dispatchers.IO) {
            eraseNow(kind)
            // Стёртое не должно вернуться из копии.
            copies.eraseOld()
        }
    }

    private suspend fun eraseNow(kind: DeletionKind) {
        when (kind) {
            DeletionKind.MEMORY -> {
                memory.wipeEverything()
                procedures.getAllProcedures().forEach { procedures.deleteProcedure(it.triggerPhrase) }
                journal.clear()
            }
            DeletionKind.CHAT_HISTORY -> {
                clearChatHistory()
                // Вместе с историей — сжатые фото и документы из чата.
                images.deleteAll()
                documents.deleteAll()
                hidden.forgetTalks()
                vectors.clear()
            }
        }
    }
}
