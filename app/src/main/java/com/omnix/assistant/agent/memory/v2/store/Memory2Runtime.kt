package com.omnix.assistant.agent.memory.v2.store

import android.content.Context
import android.util.Log
import com.omnix.assistant.agent.memory.dao.FactDao
import com.omnix.assistant.agent.memory.dao.MemoryDao
import com.omnix.assistant.agent.memory.dao.PreferenceDao
import com.omnix.assistant.agent.memory.v2.EmbeddingSearch
import com.omnix.assistant.agent.memory.v2.FactStatus
import com.omnix.assistant.agent.memory.v2.LocalFactExtractor
import com.omnix.assistant.agent.memory.v2.MemoryFact
import com.omnix.assistant.agent.memory.v2.MemoryPreferences
import com.omnix.assistant.agent.memory.v2.MemoryStore
import com.omnix.assistant.agent.memory.v2.OmniMemory2
import com.omnix.assistant.agent.memory.v2.recall.HiddenMemory
import com.omnix.assistant.agent.memory.v2.recall.SaidTurn
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** Настройки памяти: включена ли и можно ли личное (не чувствительное) отдавать облачной модели. */
@Singleton
class MemorySettingsStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<MemoryPreferences> = _state.asStateFlow()

    fun current(): MemoryPreferences = _state.value

    fun setEnabled(enabled: Boolean) = write(current().copy(enabled = enabled))
    fun setCloudPersonal(allowed: Boolean) = write(current().copy(cloudPersonal = allowed))

    /** Отметки о переносе старой памяти и о последней резервной копии. */
    var legacyMigrated: Boolean
        get() = prefs.getBoolean(KEY_LEGACY, false)
        set(value) { prefs.edit().putBoolean(KEY_LEGACY, value).apply() }

    var lastBackupAt: Long
        get() = prefs.getLong(KEY_BACKUP_AT, 0L)
        set(value) { prefs.edit().putLong(KEY_BACKUP_AT, value).apply() }

    private fun read() = MemoryPreferences(
        enabled = prefs.getBoolean(KEY_ENABLED, true),
        cloudPersonal = prefs.getBoolean(KEY_CLOUD, true)
    )

    private fun write(p: MemoryPreferences) {
        prefs.edit().putBoolean(KEY_ENABLED, p.enabled).putBoolean(KEY_CLOUD, p.cloudPersonal).apply()
        _state.value = p
    }

    private companion object {
        const val PREFS = "omnix_memory_v2"
        const val KEY_ENABLED = "enabled"
        const val KEY_CLOUD = "cloud_personal"
        const val KEY_LEGACY = "legacy_migrated_v1"
        const val KEY_BACKUP_AT = "last_backup_at"
    }
}

/** Состояние памяти для экрана: готова, переносится старая или ключ недоступен. */
sealed interface MemoryState {
    data object Ready : MemoryState
    data object Migrating : MemoryState
    data class Unavailable(val reason: String) : MemoryState
}

/**
 * Сборка Memory 2.0 на телефоне: Room + шифрование + перенос старой памяти.
 * Создаётся лениво при первом обращении (не на холодном старте приложения).
 */
@Singleton
class Memory2Runtime @Inject constructor(
    private val dao: MemoryV2Dao,
    private val keys: MemoryKeyManager,
    private val settings: MemorySettingsStore,
    private val memoryDao: MemoryDao,
    private val factDao: FactDao,
    private val preferenceDao: PreferenceDao,
    private val embeddings: EmbeddingSearchProvider,
    private val localExtractor: LocalFactExtractorProvider,
    private val hidden: HiddenMemory
) {
    private val mutex = Mutex()
    @Volatile private var instance: OmniMemory2? = null
    private val _state = MutableStateFlow<MemoryState>(MemoryState.Ready)
    val state: StateFlow<MemoryState> = _state.asStateFlow()

    /** Память или null, если ключ шифрования недоступен (приложение работает без долгосрочной памяти). */
    suspend fun memory(): OmniMemory2? {
        instance?.let { return it }
        return mutex.withLock {
            instance?.let { return@withLock it }
            try {
                keys.cipher()
                val store = RoomMemoryStore(dao, { keys.cipher() }, ::cleanupLegacy)
                val memory = OmniMemory2(
                    store = store,
                    preferences = { settings.current() },
                    embeddings = embeddings.get(),
                    localExtractor = localExtractor.get(),
                    onChanged = { embeddings.scheduleIndexing(store) },
                    hiddenFacts = hidden::facts,
                    onTold = hidden::retoldFacts
                )
                embeddings.scheduleIndexing(store)
                migrateLegacyOnce(store, memory)
                instance = memory
                _state.value = MemoryState.Ready
                memory
            } catch (e: MemoryKeyUnavailableException) {
                Log.w(TAG, "memory key unavailable: ${e.message}")
                _state.value = MemoryState.Unavailable(e.message ?: "key")
                null
            }
        }
    }

    private suspend fun migrateLegacyOnce(store: RoomMemoryStore, memory: OmniMemory2) {
        if (settings.legacyMigrated) return
        _state.value = MemoryState.Migrating
        val report = LegacyMemoryMigrator(memoryDao, factDao, preferenceDao, store, memory.extraction).migrate()
        Log.i(TAG, "legacy memory migrated: ${report.migrated} new, ${report.skipped} already, ${report.total} total")
        settings.legacyMigrated = true
    }

    /**
     * Удалили перенесённую запись — удаляем и её копию в старых таблицах:
     * иначе стёртое пользователем продолжало бы лежать на диске.
     */
    private suspend fun cleanupLegacy(fact: MemoryFact) {
        val legacyId = fact.legacyId ?: return
        when {
            legacyId > 0 -> {
                val legacy = memoryDao.getAllMemoriesForVectorSearch().firstOrNull { it.id == legacyId }
                memoryDao.deleteMemoryById(legacyId)
                legacy?.keyName?.let { key ->
                    factDao.deleteFact(key)
                    preferenceDao.deletePreference(key)
                }
            }
            legacyId > LegacyMemoryMigrator.PREFERENCES_ID_OFFSET -> {
                val factId = LegacyMemoryMigrator.FACTS_ID_OFFSET - legacyId
                factDao.getAllFacts().firstOrNull { it.id == factId }?.let { factDao.deleteFact(it.factKey) }
            }
            else -> {
                val prefId = LegacyMemoryMigrator.PREFERENCES_ID_OFFSET - legacyId
                preferenceDao.getAllPreferences().firstOrNull { it.id == prefId }?.let { preferenceDao.deletePreference(it.prefKey) }
            }
        }
    }

    /** «Очистить память» на экране: и новые таблицы, и старые, и ключ (по явному подтверждению). */
    suspend fun wipeEverything() {
        memory()?.store?.clear()
        memoryDao.getAllMemoriesForVectorSearch().forEach { memoryDao.deleteMemoryById(it.id) }
        factDao.getAllFacts().forEach { factDao.deleteFact(it.factKey) }
        preferenceDao.getAllPreferences().forEach { preferenceDao.deletePreference(it.prefKey) }
        settings.legacyMigrated = true
        hidden.forgetFacts()
    }

    /** Действующие записи памяти как реплики с отрицательным номером: их тоже закрывает «забудь …». */
    suspend fun factsAsTurns(): List<SaidTurn> = memory()?.store?.find(null, null, MemoryStore.ALL_STATUSES - FactStatus.DELETED)
        ?.filter { it.text.isNotBlank() }
        ?.map { SaidTurn(-it.id, 0, it.updatedAt, it.text) }
        .orEmpty()

    private companion object {
        const val TAG = "OmnixMemory2"
    }
}

/** Источник векторов смыслового поиска (подключается, когда модель скачана). */
fun interface EmbeddingSearchProvider {
    fun get(): EmbeddingSearch?

    /** Пересчитать векторы изменённых фактов в фоне (если модель есть). */
    fun scheduleIndexing(store: com.omnix.assistant.agent.memory.v2.MemoryStore) {}
}

/** Уровень 3 извлечения — локальная модель, если она уже загружена. */
fun interface LocalFactExtractorProvider {
    fun get(): LocalFactExtractor?
}
