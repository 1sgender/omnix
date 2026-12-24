package com.omnix.assistant.agent.memory.v2.store

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update

/**
 * Факт Memory 2.0 на диске. Значение, текст и субъект зашифрованы
 * (AES-256-GCM, [MemoryCipher]); для поиска по равенству хранятся «слепые»
 * ключи HMAC-SHA256 ([MemoryCipher.blindIndex]) — по ним не восстановить текст.
 * Предикат, статус и даты открыты: это словарь схемы, а не слова пользователя.
 */
@Entity(
    tableName = "memory_facts",
    indices = [
        Index(value = ["subject_key", "predicate", "status"]),
        Index(value = ["status"]),
        Index(value = ["object_key"]),
        Index(value = ["legacy_id"], unique = true)
    ]
)
data class MemoryFactEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0L,
    @ColumnInfo(name = "subject_key") val subjectKey: String,
    @ColumnInfo(name = "subject_enc") val subjectEnc: String,
    @ColumnInfo(name = "predicate") val predicate: String,
    @ColumnInfo(name = "object_key") val objectKey: String,
    @ColumnInfo(name = "object_enc") val objectEnc: String,
    @ColumnInfo(name = "text_enc") val textEnc: String,
    @ColumnInfo(name = "category") val category: String,
    @ColumnInfo(name = "confidence") val confidence: Float,
    @ColumnInfo(name = "importance") val importance: Float,
    @ColumnInfo(name = "source") val source: String,
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "sensitivity") val sensitivity: String,
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "valid_from") val validFrom: Long?,
    @ColumnInfo(name = "valid_until") val validUntil: Long?,
    @ColumnInfo(name = "legacy_id") val legacyId: Long?,
    @ColumnInfo(name = "access_count") val accessCount: Int,
    @ColumnInfo(name = "last_accessed_at") val lastAccessedAt: Long,
    /** Версия ключа шифрования: ротация перешифровывает записи со старой версией. */
    @ColumnInfo(name = "key_version") val keyVersion: Int
)

@Entity(
    tableName = "memory_relations",
    indices = [
        Index(value = ["from_id"]),
        Index(value = ["to_id"]),
        Index(value = ["from_id", "to_id", "type"], unique = true)
    ]
)
data class MemoryRelationEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0L,
    @ColumnInfo(name = "from_id") val fromId: Long,
    @ColumnInfo(name = "to_id") val toId: Long,
    @ColumnInfo(name = "type") val type: String,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

/** Вектор смыслового поиска факта (зашифрован). [textHash] — пересчитывать только изменённое. */
@Entity(tableName = "memory_embeddings")
data class MemoryEmbeddingEntity(
    @PrimaryKey @ColumnInfo(name = "fact_id") val factId: Long,
    @ColumnInfo(name = "model_id") val modelId: String,
    @ColumnInfo(name = "dim") val dim: Int,
    @ColumnInfo(name = "vector_enc") val vectorEnc: ByteArray,
    @ColumnInfo(name = "text_hash") val textHash: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
) {
    override fun equals(other: Any?): Boolean = other is MemoryEmbeddingEntity && other.factId == factId && other.textHash == textHash
    override fun hashCode(): Int = factId.hashCode() * 31 + textHash.hashCode()
}

@Dao
interface MemoryV2Dao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertFact(fact: MemoryFactEntity): Long

    @Update
    suspend fun updateFact(fact: MemoryFactEntity)

    @Query("SELECT * FROM memory_facts WHERE id = :id")
    suspend fun fact(id: Long): MemoryFactEntity?

    @Query("SELECT * FROM memory_facts WHERE subject_key = :subjectKey AND predicate = :predicate AND status IN (:statuses)")
    suspend fun bySubjectPredicate(subjectKey: String, predicate: String, statuses: List<String>): List<MemoryFactEntity>

    @Query("SELECT * FROM memory_facts WHERE subject_key = :subjectKey AND status IN (:statuses)")
    suspend fun bySubject(subjectKey: String, statuses: List<String>): List<MemoryFactEntity>

    @Query("SELECT * FROM memory_facts WHERE predicate = :predicate AND status IN (:statuses)")
    suspend fun byPredicate(predicate: String, statuses: List<String>): List<MemoryFactEntity>

    @Query("SELECT * FROM memory_facts WHERE status IN (:statuses) AND id > :afterId ORDER BY id LIMIT :limit")
    suspend fun page(statuses: List<String>, afterId: Long, limit: Int): List<MemoryFactEntity>

    @Query("SELECT COUNT(*) FROM memory_facts WHERE status IN (:statuses)")
    suspend fun count(statuses: List<String>): Int

    @Query("SELECT * FROM memory_facts WHERE legacy_id = :legacyId LIMIT 1")
    suspend fun byLegacyId(legacyId: Long): MemoryFactEntity?

    @Query("SELECT * FROM memory_facts WHERE key_version != :version AND id > :afterId ORDER BY id LIMIT :limit")
    suspend fun withOtherKeyVersion(version: Int, afterId: Long, limit: Int): List<MemoryFactEntity>

    @Query("UPDATE memory_facts SET access_count = access_count + 1, last_accessed_at = :now WHERE id IN (:ids)")
    suspend fun recordAccess(ids: List<Long>, now: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRelation(relation: MemoryRelationEntity): Long

    @Query("SELECT id FROM memory_relations WHERE from_id = :fromId AND to_id = :toId AND type = :type")
    suspend fun relationId(fromId: Long, toId: Long, type: String): Long?

    @Query("SELECT * FROM memory_relations WHERE from_id = :factId OR to_id = :factId")
    suspend fun relationsOf(factId: Long): List<MemoryRelationEntity>

    @Query("SELECT * FROM memory_relations")
    suspend fun allRelations(): List<MemoryRelationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEmbedding(embedding: MemoryEmbeddingEntity)

    @Query("SELECT * FROM memory_embeddings WHERE fact_id IN (:ids)")
    suspend fun embeddings(ids: List<Long>): List<MemoryEmbeddingEntity>

    @Query("SELECT fact_id FROM memory_embeddings WHERE model_id = :modelId")
    suspend fun embeddedIds(modelId: String): List<Long>

    @Query("DELETE FROM memory_embeddings WHERE model_id != :modelId")
    suspend fun deleteEmbeddingsOfOtherModels(modelId: String)

    @Query("DELETE FROM memory_facts WHERE id = :id")
    suspend fun deleteFactRow(id: Long)

    @Query("DELETE FROM memory_relations WHERE from_id = :id OR to_id = :id")
    suspend fun deleteRelationsOf(id: Long)

    @Query("DELETE FROM memory_embeddings WHERE fact_id = :id")
    suspend fun deleteEmbedding(id: Long)

    /** Удаление факта со связями и вектором — одной транзакцией. */
    @Transaction
    suspend fun deleteFact(id: Long) {
        deleteRelationsOf(id)
        deleteEmbedding(id)
        deleteFactRow(id)
    }

    @Query("DELETE FROM memory_facts")
    suspend fun deleteAllFacts()

    @Query("DELETE FROM memory_relations")
    suspend fun deleteAllRelations()

    @Query("DELETE FROM memory_embeddings")
    suspend fun deleteAllEmbeddings()

    @Transaction
    suspend fun clearAll() {
        deleteAllRelations()
        deleteAllEmbeddings()
        deleteAllFacts()
    }
}
