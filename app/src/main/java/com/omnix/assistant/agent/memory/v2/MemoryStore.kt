package com.omnix.assistant.agent.memory.v2

/**
 * Хранилище Memory 2.0. Работает с открытыми фактами: шифрование — забота
 * реализации ([RoomMemoryStore] шифрует значения и тексты на диске).
 */
interface MemoryStore {
    suspend fun insert(fact: MemoryFact): Long
    suspend fun update(fact: MemoryFact)
    suspend fun get(id: Long): MemoryFact?

    /** Факты субъекта/предиката в данных статусах (null — любой). */
    suspend fun find(subject: String?, predicate: String?, statuses: Set<FactStatus>): List<MemoryFact>

    /** Страница фактов по возрастанию id: поиск идёт страницами, вся база в память не грузится. */
    suspend fun page(statuses: Set<FactStatus>, afterId: Long, limit: Int): List<MemoryFact>

    suspend fun count(statuses: Set<FactStatus>): Int
    suspend fun byLegacyId(legacyId: Long): MemoryFact?

    suspend fun addRelation(relation: MemoryRelation): Long
    suspend fun relationsOf(factId: Long): List<MemoryRelation>
    suspend fun allRelations(): List<MemoryRelation>

    suspend fun recordAccess(ids: Collection<Long>, nowMs: Long)

    /** Физическое удаление факта вместе с его связями и вектором. */
    suspend fun delete(id: Long)

    /** Полная очистка памяти 2.0: факты, связи, векторы. */
    suspend fun clear()

    companion object {
        val ALL_STATUSES: Set<FactStatus> = FactStatus.entries.toSet()
        val CURRENT: Set<FactStatus> = setOf(FactStatus.ACTIVE)
        val CURRENT_AND_DISPUTED: Set<FactStatus> = setOf(FactStatus.ACTIVE, FactStatus.DISPUTED)
        val PAST: Set<FactStatus> = setOf(FactStatus.HISTORICAL, FactStatus.SUPERSEDED)
    }
}

/** Хранилище в памяти процесса: тесты и бенчмарк. */
class InMemoryMemoryStore : MemoryStore {
    private val lock = Any()
    private val facts = java.util.TreeMap<Long, MemoryFact>()
    private val relations = ArrayList<MemoryRelation>()
    private var nextId = 1L
    private var nextRelationId = 1L

    override suspend fun insert(fact: MemoryFact): Long = synchronized(lock) {
        val id = nextId++
        facts[id] = fact.copy(id = id)
        id
    }

    override suspend fun update(fact: MemoryFact) = synchronized(lock) {
        if (facts.containsKey(fact.id)) facts[fact.id] = fact
    }

    override suspend fun get(id: Long): MemoryFact? = synchronized(lock) { facts[id] }

    override suspend fun find(subject: String?, predicate: String?, statuses: Set<FactStatus>): List<MemoryFact> =
        synchronized(lock) {
            facts.values.filter {
                (subject == null || it.subject == subject) && (predicate == null || it.predicate == predicate) && it.status in statuses
            }
        }

    override suspend fun page(statuses: Set<FactStatus>, afterId: Long, limit: Int): List<MemoryFact> = synchronized(lock) {
        facts.tailMap(afterId, false).values.asSequence().filter { it.status in statuses }.take(limit).toList()
    }

    override suspend fun count(statuses: Set<FactStatus>): Int = synchronized(lock) { facts.values.count { it.status in statuses } }

    override suspend fun byLegacyId(legacyId: Long): MemoryFact? = synchronized(lock) { facts.values.firstOrNull { it.legacyId == legacyId } }

    override suspend fun addRelation(relation: MemoryRelation): Long = synchronized(lock) {
        relations.firstOrNull { it.fromId == relation.fromId && it.toId == relation.toId && it.type == relation.type }
            ?.let { return@synchronized it.id }
        val id = nextRelationId++
        relations += relation.copy(id = id)
        id
    }

    override suspend fun relationsOf(factId: Long): List<MemoryRelation> = synchronized(lock) {
        relations.filter { it.fromId == factId || it.toId == factId }
    }

    override suspend fun allRelations(): List<MemoryRelation> = synchronized(lock) { relations.toList() }

    override suspend fun recordAccess(ids: Collection<Long>, nowMs: Long) = synchronized(lock) {
        for (id in ids) facts[id]?.let { facts[id] = it.copy(accessCount = it.accessCount + 1, lastAccessedAt = nowMs) }
    }

    override suspend fun delete(id: Long) = synchronized(lock) {
        facts.remove(id)
        relations.removeAll { it.fromId == id || it.toId == id }
        Unit
    }

    override suspend fun clear() = synchronized(lock) {
        facts.clear()
        relations.clear()
    }
}
