package com.omnix.assistant.agent.memory.manager

import com.omnix.assistant.agent.memory.dao.FactDao
import com.omnix.assistant.agent.memory.dao.MemoryDao
import com.omnix.assistant.agent.memory.dao.PreferenceDao
import com.omnix.assistant.agent.memory.entity.MemoryEntity
import com.omnix.assistant.agent.memory.extractor.AutonomousMemoryExtractor
import com.omnix.assistant.agent.memory.model.MemoryType
import com.omnix.assistant.agent.memory.semantic.SemanticTextMatcher
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Владелец, 23.12: память не удаляется ни сама, ни по просьбе — только вручную на экране. */
class OmniMemoryManagerForgetTest {

    private val memoryDao = mockk<MemoryDao>(relaxed = true).also { dao ->
        coEvery { dao.getAllMemoriesForVectorSearch() } returns listOf(
            MemoryEntity(id = 1L, type = "FACT", content = "Пользователь живёт в городе Мары", keyName = "user.city"),
            MemoryEntity(id = 2L, type = "EPISODIC", content = "хотел купить BMW")
        )
    }
    private val factDao = mockk<FactDao>(relaxed = true)
    private val preferenceDao = mockk<PreferenceDao>(relaxed = true)

    private val manager = OmniMemoryManager(
        workingMemory = mockk(relaxed = true),
        memoryDao = memoryDao,
        factDao = factDao,
        preferenceDao = preferenceDao,
        featureEngine = SemanticTextMatcher(),
        memoryExtractor = AutonomousMemoryExtractor(),
        // Прежний путь: Memory 2.0 недоступна (ключ шифрования не открылся).
        memory2 = Memory2Access { null }
    )

    @Test
    fun `no phrase deletes memory`() = runTest {
        listOf("Забудь, что я хотел BMW", "удали из памяти BMW", "не помни про BMW", "забудь всё", "Забудь.")
            .forEach { manager.processTurnGovernance(it) }

        coVerify(exactly = 0) { memoryDao.deleteMemoryById(any()) }
        coVerify(exactly = 0) { factDao.deleteFact(any()) }
        coVerify(exactly = 0) { preferenceDao.deletePreference(any()) }
    }

    @Test
    fun `a similar record does not push out the old one`() = runTest {
        manager.remember(type = MemoryType.FACT, content = "Пользователь живёт в городе Ашхабад")

        coVerify(exactly = 0) { memoryDao.deleteMemoryById(any()) }
        coVerify(exactly = 1) { memoryDao.insertMemory(any()) }
    }

    @Test
    fun `the same phrase again replaces only its own row`() = runTest {
        manager.remember(type = MemoryType.EPISODIC, content = "Хотел купить BMW")

        coVerify(exactly = 1) { memoryDao.deleteMemoryById(2L) }
        coVerify(exactly = 0) { memoryDao.deleteMemoryById(1L) }
    }
}
