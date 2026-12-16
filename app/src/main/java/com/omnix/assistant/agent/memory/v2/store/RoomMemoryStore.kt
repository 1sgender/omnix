package com.omnix.assistant.agent.memory.v2.store

import android.util.Log
import com.omnix.assistant.agent.memory.v2.FactCategory
import com.omnix.assistant.agent.memory.v2.FactSource
import com.omnix.assistant.agent.memory.v2.FactStatus
import com.omnix.assistant.agent.memory.v2.MemoryCipher
import com.omnix.assistant.agent.memory.v2.MemoryCryptoException
import com.omnix.assistant.agent.memory.v2.MemoryFact
import com.omnix.assistant.agent.memory.v2.MemoryRelation
import com.omnix.assistant.agent.memory.v2.MemoryStore
import com.omnix.assistant.agent.memory.v2.ObjectKeys
import com.omnix.assistant.agent.memory.v2.RelationType
import com.omnix.assistant.agent.memory.v2.Sensitivity

/**
 * Memory Store на Room: значения, тексты и субъекты на диске зашифрованы
 * ([MemoryCipher]), поиск по субъекту — по слепому ключу. Запись, которую не
 * удалось расшифровать, пропускается и не роняет приложение (в лог — только
 * id и тип ошибки, никакого текста).
 *
 * @param cipher ключ берётся лениво: при недоступном Keystore бросается
 *        [MemoryKeyUnavailableException], и вызывающий слой работает без памяти.
 * @param onDeleted удаление перенесённой записи стирает и её копию в старой памяти.
 */
class RoomMemoryStore(
    private val dao: MemoryV2Dao,
    private val cipher: () -> MemoryCipher,
    private val onDeleted: suspend (MemoryFact) -> Unit = {}
) : MemoryStore {

    override suspend fun insert(fact: MemoryFact): Long = dao.insertFact(toEntity(fact.copy(id = 0L)))

    override suspend fun update(fact: MemoryFact) {
        if (fact.id <= 0L) return
        dao.updateFact(toEntity(fact))
    }

    override suspend fun get(id: Long): MemoryFact? = dao.fact(id)?.let { decode(it) }

    override suspend fun find(subject: String?, predicate: String?, statuses: Set<FactStatus>): List<MemoryFact> {
        val names = statuses.map { it.name }
        val rows = when {
            subject != null && predicate != null -> dao.bySubjectPredicate(subjectKey(subject), predicate, names)
            subject != null -> dao.bySubject(subjectKey(subject), names)
            predicate != null -> dao.byPredicate(predicate, names)
            else -> allPages(names)
        }
        return rows.mapNotNull { decode(it) }
    }

    private suspend fun allPages(statuses: List<String>): List<MemoryFactEntity> {
        val result = ArrayList<MemoryFactEntity>()
        var after = 0L
        while (true) {
            val page = dao.page(statuses, after, PAGE)
            if (page.isEmpty()) break
            result += page
            after = page.last().id
            if (page.size < PAGE) break
        }
        return result
    }

    override suspend fun page(statuses: Set<FactStatus>, afterId: Long, limit: Int): List<MemoryFact> {
        val rows = dao.page(statuses.map { it.name }, afterId, limit)
        // Нерасшифрованная строка не должна оборвать постраничный обход: id последней строки сохраняется.
        val decoded = rows.mapNotNull { decode(it) }
        if (decoded.size == rows.size || rows.isEmpty()) return decoded
        val lastId = rows.last().id
        return if (decoded.isEmpty() || decoded.last().id != lastId) decoded + placeholder(lastId) else decoded
    }

    /** Заглушка вместо битой строки в конце страницы: только чтобы обход продолжился (статус DELETED не ищется). */
    private fun placeholder(id: Long) = MemoryFact(
        id = id, subject = "", predicate = "", obj = "", text = "", category = FactCategory.NOTE,
        confidence = 0f, importance = 0f, source = FactSource.LEGACY, language = "", sensitivity = Sensitivity.SENSITIVE,
        status = FactStatus.DELETED, createdAt = 0L
    )

    override suspend fun count(statuses: Set<FactStatus>): Int = dao.count(statuses.map { it.name })

    override suspend fun byLegacyId(legacyId: Long): MemoryFact? = dao.byLegacyId(legacyId)?.let { decode(it) }

    override suspend fun addRelation(relation: MemoryRelation): Long {
        val id = dao.insertRelation(
            MemoryRelationEntity(fromId = relation.fromId, toId = relation.toId, type = relation.type.name, createdAt = relation.createdAt)
        )
        return if (id > 0) id else dao.relationId(relation.fromId, relation.toId, relation.type.name) ?: -1L
    }

    override suspend fun relationsOf(factId: Long): List<MemoryRelation> = dao.relationsOf(factId).mapNotNull { toRelation(it) }

    override suspend fun allRelations(): List<MemoryRelation> = dao.allRelations().mapNotNull { toRelation(it) }

    override suspend fun recordAccess(ids: Collection<Long>, nowMs: Long) {
        if (ids.isNotEmpty()) dao.recordAccess(ids.toList(), nowMs)
    }

    override suspend fun delete(id: Long) {
        val fact = get(id)
        dao.deleteFact(id)
        if (fact != null) onDeleted(fact)
    }

    override suspend fun clear() = dao.clearAll()

    /**
     * Перешифровка записей старой версией ключа (после [MemoryKeyManager.rotate]).
     * @return сколько записей переписано.
     */
    suspend fun reencryptOldRows(batch: Int = PAGE): Int {
        val c = cipher()
        var total = 0
        while (true) {
            val rows = dao.withOtherKeyVersion(c.keyVersion, batch)
            if (rows.isEmpty()) return total
            for (row in rows) {
                val fact = decode(row)
                if (fact == null) {
                    // Нечитаемая строка не перешифруется — удаляем, иначе цикл не закончится.
                    dao.deleteFact(row.id)
                } else {
                    dao.updateFact(toEntity(fact))
                }
                total++
            }
        }
    }

    // ------------------------------------------------------------- кодирование

    private fun subjectKey(subject: String): String = cipher().blindIndex(subject, FIELD_SUBJECT)

    private fun toEntity(f: MemoryFact): MemoryFactEntity {
        val c = cipher()
        return MemoryFactEntity(
            id = f.id,
            subjectKey = c.blindIndex(f.subject, FIELD_SUBJECT),
            subjectEnc = c.encrypt(f.subject, FIELD_SUBJECT),
            predicate = f.predicate,
            objectKey = c.blindIndex(ObjectKeys.of(f.predicate, f.obj), FIELD_OBJECT),
            objectEnc = c.encrypt(f.obj, FIELD_OBJECT),
            textEnc = c.encrypt(f.text, FIELD_TEXT),
            category = f.category.name,
            confidence = f.confidence,
            importance = f.importance,
            source = f.source.name,
            language = f.language,
            sensitivity = f.sensitivity.name,
            status = f.status.name,
            createdAt = f.createdAt,
            updatedAt = f.updatedAt,
            validFrom = f.validFrom,
            validUntil = f.validUntil,
            legacyId = f.legacyId,
            accessCount = f.accessCount,
            lastAccessedAt = f.lastAccessedAt,
            keyVersion = c.keyVersion
        )
    }

    private fun decode(e: MemoryFactEntity): MemoryFact? = try {
        val c = cipher()
        MemoryFact(
            id = e.id,
            subject = c.decrypt(e.subjectEnc, FIELD_SUBJECT),
            predicate = e.predicate,
            obj = c.decrypt(e.objectEnc, FIELD_OBJECT),
            text = c.decrypt(e.textEnc, FIELD_TEXT),
            category = enumOr(e.category, FactCategory.NOTE),
            confidence = e.confidence,
            importance = e.importance,
            source = enumOr(e.source, FactSource.USER_STATEMENT),
            language = e.language,
            sensitivity = enumOr(e.sensitivity, Sensitivity.SENSITIVE),
            status = enumOr(e.status, FactStatus.ACTIVE),
            createdAt = e.createdAt,
            updatedAt = e.updatedAt,
            validFrom = e.validFrom,
            validUntil = e.validUntil,
            legacyId = e.legacyId,
            accessCount = e.accessCount,
            lastAccessedAt = e.lastAccessedAt
        )
    } catch (ex: MemoryCryptoException) {
        Log.w(TAG, "fact ${e.id} unreadable: ${ex.message}")
        null
    }

    private fun toRelation(e: MemoryRelationEntity): MemoryRelation? {
        val type = RelationType.entries.firstOrNull { it.name == e.type } ?: return null
        return MemoryRelation(e.id, e.fromId, e.toId, type, e.createdAt)
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback

    companion object {
        private const val TAG = "OmnixMemoryStore"
        private const val PAGE = 200
        const val FIELD_SUBJECT = "subject"
        const val FIELD_OBJECT = "object"
        const val FIELD_TEXT = "text"
        const val FIELD_VECTOR = "vector"
    }
}
