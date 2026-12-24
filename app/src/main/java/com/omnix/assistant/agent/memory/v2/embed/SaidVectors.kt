package com.omnix.assistant.agent.memory.v2.embed

import android.content.Context
import android.util.Log
import com.omnix.assistant.agent.memory.v2.MemoryCryptoException
import com.omnix.assistant.agent.memory.v2.recall.SaidMeaning
import com.omnix.assistant.agent.memory.v2.recall.SaidSegment
import com.omnix.assistant.agent.memory.v2.store.MemoryKeyManager
import com.omnix.assistant.agent.memory.v2.store.MemoryKeyUnavailableException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Смысл сказанного в чате: «сколько стоит жильё» находит «плачу за квартиру 800». Векторы считает
 * модель e5 на телефоне, в фоне и с паузами. Хранятся зашифрованными, без текста: ключ — отпечаток слов.
 */
@Singleton
class SaidVectors @Inject constructor(
    @ApplicationContext private val context: Context,
    private val models: EmbeddingModelManager,
    private val questions: OnnxEmbeddingSearchProvider,
    private val keys: MemoryKeyManager
) : SaidMeaning {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private var known: HashMap<String, SmallVector>? = null
    private var indexing: Job? = null
    private val file: File get() = File(File(context.noBackupFilesDir, DIR), NAME)

    override suspend fun closeness(question: String, segments: List<SaidSegment>): ((SaidSegment) -> Float?)? {
        if (!models.isReady()) return null
        val ready = load()
        schedule(segments)
        val asked = questions.queryVector(question) ?: return null
        val vectors = synchronized(lock) { HashMap(ready) }
        return { segment -> if (segment.turn.byUser) vectors[keyOf(segment.text)]?.cosine(asked) else null }
    }

    /** История стёрта — её отпечатков на диске тоже не остаётся. */
    fun clear() {
        synchronized(lock) {
            indexing?.cancel()
            known = HashMap()
            keyCache.clear()
            file.delete()
        }
    }

    private fun schedule(segments: List<SaidSegment>) {
        synchronized(lock) {
            if (indexing?.isActive == true) return
            val wanted = segments.filter { it.turn.byUser }.map { it.text }.distinct()
            val have = known.orEmpty()
            val missing = wanted.filter { keyOf(it) !in have }
            val stale = have.size - (wanted.size - missing.size)
            if (missing.isEmpty() && stale <= 0) return
            indexing = scope.launch {
                try {
                    index(wanted.mapTo(HashSet()) { keyOf(it) }, missing)
                } catch (e: IOException) {
                    Log.w(TAG, "not indexed: ${e.javaClass.simpleName}")
                } catch (e: MemoryKeyUnavailableException) {
                    Log.w(TAG, "not indexed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private suspend fun index(wanted: Set<String>, missing: List<String>) {
        forgetStale(wanted)
        if (missing.isEmpty()) return
        delay(QUIET_MS)
        val embedder = models.embedder() ?: return
        // Новое нужнее: свежий разговор вспоминают чаще давнего.
        for (batch in missing.asReversed().chunked(BATCH)) {
            val fresh = batch.associate { keyOf(it) to SmallVector.of(embedder.embed("passage: $it")) }
            synchronized(lock) {
                known?.putAll(fresh)
                append(fresh)
            }
            delay(PAUSE_MS)
        }
        Log.i(TAG, "indexed ${missing.size} phrases")
    }

    /** Слова, которых в истории больше нет: удалённый разговор или скрытое по просьбе. */
    private fun forgetStale(wanted: Set<String>) {
        synchronized(lock) {
            val all = known ?: return
            if (!all.keys.retainAll(wanted)) return
            val tmp = File(file.parentFile, "$NAME.tmp")
            tmp.delete()
            all.entries.chunked(BLOCK).forEach { part -> append(part.associate { it.key to it.value }, tmp) }
            file.delete()
            if (tmp.exists() && !tmp.renameTo(file)) tmp.delete()
        }
    }

    private fun load(): Map<String, SmallVector> = synchronized(lock) {
        known ?: HashMap<String, SmallVector>().also { all ->
            known = all
            try {
                if (file.exists()) read(all)
            } catch (e: IOException) {
                damaged(e)
            } catch (e: MemoryCryptoException) {
                damaged(e)
            } catch (e: MemoryKeyUnavailableException) {
                Log.w(TAG, "not read: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Векторы — производное от истории: повреждённый файл проще посчитать заново. */
    private fun damaged(e: Exception) {
        Log.w(TAG, "damaged, will be rebuilt: ${e.javaClass.simpleName}")
        known?.clear()
        file.delete()
    }

    private fun read(into: MutableMap<String, SmallVector>) {
        val cipher = keys.cipher()
        DataInputStream(file.inputStream().buffered()).use { input ->
            while (true) {
                val size = try {
                    input.readInt()
                } catch (_: EOFException) {
                    return
                }
                if (size !in 1..MAX_BLOCK_BYTES) throw IOException("block size")
                val block = ByteArray(size).also { input.readFully(it) }
                into += VectorBlock.decode(cipher.decryptBytes(block, FIELD))
            }
        }
    }

    private fun append(vectors: Map<String, SmallVector>, to: File = file) {
        if (vectors.isEmpty()) return
        to.parentFile?.mkdirs()
        val block = keys.cipher().encryptBytes(VectorBlock.encode(vectors), FIELD)
        DataOutputStream(FileOutputStream(to, true)).use {
            it.writeInt(block.size)
            it.write(block)
        }
    }

    private fun keyOf(text: String): String = keyCache.getOrPut(text) { VectorCodec.textHash(text, E5Small.MODEL_ID).take(SmallVector.KEY_CHARS) }

    private val keyCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    private companion object {
        const val TAG = "OmnixSaidVectors"
        const val DIR = "memory"
        const val NAME = "said.vec"
        const val FIELD = "said_vector"
        const val BATCH = 16
        const val BLOCK = 256
        const val PAUSE_MS = 400L
        const val QUIET_MS = 4_000L
        const val MAX_BLOCK_BYTES = 1 shl 20
    }
}
