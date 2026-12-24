package com.omnix.assistant.agent.journal

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** Одна запись дневника дня. */
@Serializable
data class JournalEntry(val id: Long, val at: Long, val text: String)

/** Где лежит дневник: файл приложения на телефоне или память (тесты). */
interface JournalStorage {
    fun load(): String?
    fun save(json: String)

    class InMemory(private var content: String? = null) : JournalStorage {
        override fun load(): String? = content
        override fun save(json: String) {
            content = json
        }
    }
}

/** Файл в личной папке приложения: другие приложения его не видят, в облако он не уходит. */
@Singleton
class FileJournalStorage @Inject constructor(@ApplicationContext context: Context) : JournalStorage {
    private val file = File(File(context.filesDir, "journal"), "entries.json")

    override fun load(): String? = runCatching { if (file.exists()) file.readText() else null }.getOrNull()

    override fun save(json: String) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "entries.json.tmp")
            tmp.writeText(json)
            if (!tmp.renameTo(file)) {
                file.writeText(json)
                tmp.delete()
            }
        }.onFailure { Log.w("JournalStorage", "save failed: ${it.javaClass.simpleName}") }
    }
}

/**
 * Дневник дня: короткие записи голосом («запиши в дневник: встретился с Ахмедом»),
 * итог за день и обещания, которые можно превратить в напоминания.
 *
 * Хранится [MAX_DAYS] дней, только на телефоне.
 */
@Singleton
class JournalStore @Inject constructor(private val storage: JournalStorage) {

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private var entries: MutableList<JournalEntry>? = null
    private var pendingPromise: Pair<PendingPromise, Long>? = null
    private var awaitingEntryUntil = 0L

    /** Обещание из последней записи, для которого OMNIX предложил напоминание. */
    data class PendingPromise(val text: String, val triggerAt: Long)

    fun add(text: String, nowMs: Long = System.currentTimeMillis()): JournalEntry = synchronized(lock) {
        val list = loaded()
        val entry = JournalEntry(id = (list.maxOfOrNull { it.id } ?: 0L) + 1, at = nowMs, text = text.trim())
        list.add(entry)
        val cutoff = nowMs - MAX_DAYS * DAY_MS
        list.removeAll { it.at < cutoff }
        persist(list)
        entry
    }

    /** Записи за день, старые первыми. */
    fun forDay(day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<JournalEntry> = synchronized(lock) {
        loaded().filter { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() == day }.sortedBy { it.at }
    }

    /** Удаляет последнюю запись. @return удалённая запись или null, если дневник пуст. */
    fun removeLast(): JournalEntry? = synchronized(lock) {
        val list = loaded()
        val last = list.maxByOrNull { it.at } ?: return@synchronized null
        list.remove(last)
        persist(list)
        last
    }

    fun count(): Int = synchronized(lock) { loaded().size }

    fun lastEntryText(): String? = synchronized(lock) { loaded().maxByOrNull { it.at }?.text }

    fun offerPromise(promise: PendingPromise, nowMs: Long = System.currentTimeMillis()) =
        synchronized(lock) { pendingPromise = promise to nowMs + PROMISE_TTL_MS }

    fun peekPromise(nowMs: Long = System.currentTimeMillis()): PendingPromise? =
        synchronized(lock) { pendingPromise?.takeIf { it.second > nowMs }?.first }

    fun clearPromise() = synchronized(lock) { pendingPromise = null }

    /** «Запиши в дневник» без текста: следующая фраза — сама запись. */
    fun awaitEntry(nowMs: Long = System.currentTimeMillis()) = synchronized(lock) { awaitingEntryUntil = nowMs + PROMISE_TTL_MS }

    fun isAwaitingEntry(nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) { awaitingEntryUntil > nowMs }

    fun clearAwaitingEntry() = synchronized(lock) { awaitingEntryUntil = 0L }

    /** Дневник как есть — для копии памяти. */
    fun export(): String? = synchronized(lock) { loaded().takeIf { it.isNotEmpty() }?.let { json.encodeToString(it.toList()) } }

    /** Записи из копии: повторы (то же время и текст) пропускаются, свои остаются. */
    fun merge(raw: String) = synchronized(lock) {
        val copied = runCatching { json.decodeFromString<List<JournalEntry>>(raw) }.getOrNull().orEmpty()
        val list = loaded()
        val known = list.mapTo(HashSet()) { it.at to it.text }
        var id = list.maxOfOrNull { it.id } ?: 0L
        copied.filter { known.add(it.at to it.text) }.forEach { list.add(it.copy(id = ++id)) }
        list.sortBy { it.at }
        persist(list)
    }

    /** Стереть весь дневник: и файл, и прочитанное — иначе следующая запись вернула бы стёртое на диск. */
    fun clear() = synchronized(lock) {
        entries = mutableListOf()
        pendingPromise = null
        storage.save("[]")
    }

    private fun loaded(): MutableList<JournalEntry> {
        entries?.let { return it }
        val parsed = storage.load()?.let { raw ->
            runCatching { json.decodeFromString<List<JournalEntry>>(raw) }.getOrNull()
        } ?: emptyList()
        return parsed.toMutableList().also { entries = it }
    }

    private fun persist(list: List<JournalEntry>) {
        storage.save(json.encodeToString(list))
    }

    companion object {
        const val MAX_DAYS = 90L
        const val DAY_MS = 24 * 60 * 60 * 1000L
        const val PROMISE_TTL_MS = 45_000L
    }
}
