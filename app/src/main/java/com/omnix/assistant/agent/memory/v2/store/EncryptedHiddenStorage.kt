package com.omnix.assistant.agent.memory.v2.store

import android.content.Context
import android.util.Log
import com.omnix.assistant.agent.memory.v2.MemoryCryptoException
import com.omnix.assistant.agent.memory.v2.recall.HiddenSpan
import com.omnix.assistant.agent.memory.v2.recall.HiddenStorage
import com.omnix.assistant.agent.memory.v2.recall.RequestKind
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Что человек попросил не вспоминать — зашифровано ключом памяти. В копию Android файл не входит:
 * на другом телефоне ключа нет, и он был бы нечитаем.
 */
@Singleton
class EncryptedHiddenStorage @Inject constructor(
    @ApplicationContext private val context: Context,
    private val keys: MemoryKeyManager
) : HiddenStorage {

    private val file: File get() = File(File(context.noBackupFilesDir, DIR), NAME)

    override fun load(): List<HiddenSpan>? {
        if (!file.exists()) return emptyList()
        return try {
            Json.decodeFromString(ROWS, keys.cipher().decrypt(file.readText(), FIELD)).mapNotNull { it.toSpan() }
        } catch (e: MemoryKeyUnavailableException) {
            unreadable(e)
        } catch (e: MemoryCryptoException) {
            unreadable(e)
        } catch (e: SerializationException) {
            unreadable(e)
        } catch (e: IOException) {
            unreadable(e)
        }
    }

    private fun unreadable(e: Exception): List<HiddenSpan>? {
        Log.w(TAG, "hidden list unreadable: ${e.javaClass.simpleName}")
        return null
    }

    override fun save(spans: List<HiddenSpan>) {
        try {
            val text = keys.cipher().encrypt(Json.encodeToString(ROWS, spans.map { Row.of(it) }), FIELD)
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "$NAME.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        } catch (e: MemoryKeyUnavailableException) {
            Log.w(TAG, "hidden list not saved: ${e.message}")
        } catch (e: IOException) {
            Log.w(TAG, "hidden list not saved: ${e.javaClass.simpleName}")
        }
    }

    @Serializable
    private data class Row(
        val id: Long,
        val kind: String,
        val turn: Long,
        val quote: String,
        val topic: String,
        val at: Long,
        val released: Long? = null,
        val request: Long = turn,
        val rough: Boolean = false
    ) {
        fun toSpan(): HiddenSpan? =
            RequestKind.entries.firstOrNull { it.name == kind }?.let { HiddenSpan(id, it, turn, quote, topic, at, released, request, rough) }

        companion object {
            fun of(s: HiddenSpan) = Row(s.id, s.kind.name, s.turnId, s.quote, s.topic, s.createdAt, s.releasedAt, s.requestTurnId, s.rough)
        }
    }

    private companion object {
        const val TAG = "OmnixHidden"
        const val DIR = "memory"
        const val NAME = "hidden.enc"
        const val FIELD = "hidden"
        val ROWS = ListSerializer(Row.serializer())
    }
}
