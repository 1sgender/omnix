package com.omnix.assistant.agent.memory.v2.store

import com.omnix.assistant.agent.memory.dao.FactDao
import com.omnix.assistant.agent.memory.dao.MemoryDao
import com.omnix.assistant.agent.memory.dao.PreferenceDao
import com.omnix.assistant.agent.memory.entity.FactEntity
import com.omnix.assistant.agent.memory.entity.MemoryEntity
import com.omnix.assistant.agent.memory.entity.PreferenceEntity
import com.omnix.assistant.agent.memory.v2.FactSource
import com.omnix.assistant.agent.memory.v2.InMemoryMemoryStore
import com.omnix.assistant.agent.memory.v2.MemoryFact
import com.omnix.assistant.agent.memory.v2.MemoryStore
import com.omnix.assistant.agent.memory.v2.Predicates
import com.omnix.assistant.agent.memory.v2.Subjects
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Перенос старой памяти на копии реальных структур: записи такие, какие писал
 * прежний OmniMemoryManager (ключи user.*, family.*, «Предпочтение пользователя: …»,
 * заметки без ключа, «ключ: значение» из инструмента).
 */
class LegacyMemoryMigratorTest {

    private class Memories(val rows: MutableList<MemoryEntity>) : MemoryDao {
        override fun getAllMemoriesStream(): Flow<List<MemoryEntity>> = flowOf(rows)
        override suspend fun getAllMemoriesForVectorSearch(): List<MemoryEntity> = rows.toList()
        override suspend fun insertMemory(memory: MemoryEntity): Long = memory.id.also { rows += memory }
        override suspend fun recordAccess(id: Long, timestamp: Long) = Unit
        override suspend fun deleteMemoryById(id: Long) { rows.removeAll { it.id == id } }
        override suspend fun deleteMemoryByKey(key: String) { rows.removeAll { it.keyName == key } }
    }

    private class Facts(val rows: MutableList<FactEntity>) : FactDao {
        override fun getAllFactsStream(): Flow<List<FactEntity>> = flowOf(rows)
        override suspend fun getAllFacts(): List<FactEntity> = rows.toList()
        override suspend fun insertFact(fact: FactEntity): Long = fact.id.also { rows += fact }
        override suspend fun deleteFact(key: String) { rows.removeAll { it.factKey == key } }
    }

    private class Prefs(val rows: MutableList<PreferenceEntity>) : PreferenceDao {
        override suspend fun getAllPreferences(): List<PreferenceEntity> = rows.toList()
        override suspend fun insertPreference(pref: PreferenceEntity): Long = pref.id.also { rows += pref }
        override suspend fun deletePreference(key: String) { rows.removeAll { it.prefKey == key } }
    }

    private val t0 = 1_760_000_000_000L
    private fun legacy() = mutableListOf(
        MemoryEntity(1, "FACT", "user.name", "Имя пользователя: Аман", 1f, 1f, 3, "", t0, t0, t0),
        MemoryEntity(2, "FACT", "user.city", "Город проживания пользователя: Мары", 0.9f, 0.95f, 1, "", t0 + 1, t0 + 1, t0 + 1),
        MemoryEntity(3, "FACT", "family.mother", "Маму пользователя зовут Айна", 0.95f, 1f, 1, "", t0 + 2, t0 + 2, t0 + 2),
        MemoryEntity(4, "PREFERENCE", "user.preference", "Предпочтение пользователя: мне нравится плов", 0.7f, 0.85f, 1, "", t0 + 3, t0 + 3, t0 + 3),
        MemoryEntity(5, "FACT", "user.occupation", "Профессия/компания пользователя: я работаю программистом", 0.85f, 0.9f, 1, "", t0 + 4, t0 + 4, t0 + 4),
        MemoryEntity(6, "PREFERENCE", "sleep.time", "Пользователь ложится спать в 23", 0.8f, 0.95f, 1, "", t0 + 5, t0 + 5, t0 + 5),
        MemoryEntity(7, "FACT", null, "Ключи от гаража в верхнем ящике", 0.8f, 1f, 1, "", t0 + 6, t0 + 6, t0 + 6),
        MemoryEntity(8, "FACT", "user.car", "user.car: BMW X5", 0.9f, 1f, 1, "", t0 + 7, t0 + 7, t0 + 7)
    )

    private fun facts(store: MemoryStore, predicate: String, subject: String = Subjects.USER): List<MemoryFact> =
        runBlocking { store.find(subject, predicate, MemoryStore.ALL_STATUSES) }

    @Test
    fun `old memory moves without loss and keeps ids and dates`() = runBlocking {
        val store = InMemoryMemoryStore()
        val memories = Memories(legacy())
        val factRows = mutableListOf(FactEntity(10, "user.name", "Аман", 1f, t0), FactEntity(11, "user.email", "aman@example.com", 1f, t0))
        val report = LegacyMemoryMigrator(memories, Facts(factRows), Prefs(mutableListOf()), store).migrate()

        assertEquals(9, report.migrated) // 8 записей memories + факт без близнеца (user.email)
        assertEquals("Аман", facts(store, Predicates.NAME).single().obj)
        assertEquals("Мары", facts(store, Predicates.LIVES_IN).single().obj)
        assertEquals("Айна", facts(store, Predicates.NAME, Subjects.person("mother")).single().obj)
        assertTrue(facts(store, Predicates.LIKES).single().obj.contains("плов"))
        assertEquals("программист", facts(store, Predicates.WORKS_AS).single().obj)
        assertEquals("23:00", facts(store, Predicates.SLEEP_TIME).single().obj)
        assertEquals("BMW X5", facts(store, Predicates.OWNS).single().obj)
        assertTrue(facts(store, Predicates.NOTE).any { it.obj.contains("гаража") })
        val city = facts(store, Predicates.LIVES_IN).single()
        assertEquals(2L, city.legacyId)
        assertEquals(t0 + 1, city.createdAt)
        assertEquals(FactSource.LEGACY, city.source)
        // Старые таблицы не тронуты: откат возможен.
        assertEquals(8, memories.rows.size)
        assertEquals(2, factRows.size)
    }

    @Test
    fun `repeated and interrupted migration does not duplicate`() = runBlocking {
        val store = InMemoryMemoryStore()
        val rows = legacy()
        // «Прервалось» после трёх записей.
        LegacyMemoryMigrator(Memories(rows.take(3).toMutableList()), Facts(mutableListOf()), Prefs(mutableListOf()), store).migrate()
        val second = LegacyMemoryMigrator(Memories(rows), Facts(mutableListOf()), Prefs(mutableListOf()), store).migrate()
        assertEquals(5, second.migrated)
        assertEquals(3, second.skipped)
        val third = LegacyMemoryMigrator(Memories(rows), Facts(mutableListOf()), Prefs(mutableListOf()), store).migrate()
        assertEquals(0, third.migrated)
        assertEquals(8, store.count(MemoryStore.ALL_STATUSES))
    }
}
