package com.omnix.assistant.agent.memory.v2.embed

import android.util.Log
import com.omnix.assistant.agent.memory.v2.EmbeddingSearch
import com.omnix.assistant.agent.memory.v2.MemoryStore
import com.omnix.assistant.agent.memory.v2.store.EmbeddingSearchProvider
import com.omnix.assistant.agent.memory.v2.store.MemoryEmbeddingEntity
import com.omnix.assistant.agent.memory.v2.store.MemoryKeyManager
import com.omnix.assistant.agent.memory.v2.store.MemoryV2Dao
import com.omnix.assistant.agent.memory.v2.store.RoomMemoryStore
import com.omnix.assistant.agent.memory.v2.MemoryCryptoException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Векторы в BLOB и обратно (float32, little-endian). */
object VectorCodec {
    fun encode(v: FloatArray): ByteArray {
        val buf = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { buf.putFloat(it) }
        return buf.array()
    }

    fun decode(bytes: ByteArray): FloatArray {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { buf.getFloat() }
    }

    /** Отпечаток текста факта: вектор пересчитывается, только если текст изменился. */
    fun textHash(text: String, modelId: String): String =
        MessageDigest.getInstance("SHA-256").digest("$modelId\u0000$text".toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
}

/**
 * Смысловой поиск Memory 2.0 на телефоне: вектор вопроса считается моделью
 * (с префиксом «query:»), векторы фактов — заранее фоновым индексатором
 * (с префиксом «passage:») и хранятся зашифрованными. Нет модели — пусто,
 * поиск идёт по словам и понятиям.
 */
@Singleton
class OnnxEmbeddingSearchProvider @Inject constructor(
    private val models: EmbeddingModelManager,
    private val dao: MemoryV2Dao,
    private val keys: MemoryKeyManager
) : EmbeddingSearchProvider, EmbeddingSearch {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var indexJob: Job? = null
    private val queryCache = object : LinkedHashMap<String, FloatArray>(QUERY_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?): Boolean = size > QUERY_CACHE
    }

    override fun get(): EmbeddingSearch = this

    override suspend fun queryVector(text: String): FloatArray? {
        if (!models.isReady()) return null
        synchronized(queryCache) { queryCache[text] }?.let { return it }
        val embedder = models.embedder() ?: return null
        val v = try {
            embedder.embed("query: $text")
        } catch (e: Exception) {
            Log.w(TAG, "query embed failed: ${e.javaClass.simpleName}")
            return null
        }
        synchronized(queryCache) { queryCache[text] = v }
        return v
    }

    override suspend fun vectors(ids: Collection<Long>): Map<Long, FloatArray> {
        if (!models.isReady() || ids.isEmpty()) return emptyMap()
        val cipher = keys.cipher()
        return dao.embeddings(ids.toList())
            .filter { it.modelId == E5Small.MODEL_ID }
            .mapNotNull { row ->
                try {
                    row.factId to VectorCodec.decode(cipher.decryptBytes(row.vectorEnc, RoomMemoryStore.FIELD_VECTOR))
                } catch (e: MemoryCryptoException) {
                    null
                }
            }.toMap()
    }

    /**
     * Фоновая индексация: векторы для новых и изменённых фактов, пачками, с паузой
     * (не греет телефон). Вызывается после реплик и когда модель стала готова.
     */
    override fun scheduleIndexing(store: MemoryStore) {
        if (!models.isReady()) return
        indexJob?.cancel()
        indexJob = scope.launch {
            delay(DEBOUNCE_MS)
            runCatching { index(store) }.onFailure { Log.w(TAG, "indexing failed: ${it.javaClass.simpleName}") }
        }
    }

    private suspend fun index(store: MemoryStore) {
        dao.deleteEmbeddingsOfOtherModels(E5Small.MODEL_ID)
        val embedder = models.embedder() ?: return
        val cipher = keys.cipher()
        var after = 0L
        var done = 0
        while (true) {
            val page = store.page(MemoryStore.ALL_STATUSES, after, PAGE)
            if (page.isEmpty()) break
            after = page.last().id
            val existing = dao.embeddings(page.map { it.id }).associateBy { it.factId }
            for (fact in page) {
                if (fact.text.isBlank()) continue
                val hash = VectorCodec.textHash(fact.text, E5Small.MODEL_ID)
                if (existing[fact.id]?.textHash == hash) continue
                val v = embedder.embed("passage: ${fact.text}")
                dao.upsertEmbedding(
                    MemoryEmbeddingEntity(
                        factId = fact.id,
                        modelId = E5Small.MODEL_ID,
                        dim = v.size,
                        vectorEnc = cipher.encryptBytes(VectorCodec.encode(v), RoomMemoryStore.FIELD_VECTOR),
                        textHash = hash,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                if (++done % BATCH == 0) delay(BATCH_PAUSE_MS)
            }
            if (page.size < PAGE) break
        }
        if (done > 0) Log.i(TAG, "indexed $done facts")
    }

    private companion object {
        const val TAG = "OmnixEmbeddings"
        const val QUERY_CACHE = 64
        const val DEBOUNCE_MS = 5_000L
        const val PAGE = 100
        const val BATCH = 20
        const val BATCH_PAUSE_MS = 500L
    }
}
