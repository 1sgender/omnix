package com.omnix.assistant.presentation.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.agent.journal.JournalStorage
import com.omnix.assistant.agent.memory.dao.ProcedureDao
import com.omnix.assistant.agent.memory.v2.FactCategory
import com.omnix.assistant.agent.memory.v2.FactStatus
import com.omnix.assistant.agent.memory.v2.MemoryBackupCodec
import com.omnix.assistant.agent.memory.v2.MemoryBackupException
import com.omnix.assistant.agent.memory.v2.MemoryBackupService
import com.omnix.assistant.agent.memory.v2.MemoryFact
import com.omnix.assistant.agent.memory.v2.MemoryStore
import com.omnix.assistant.agent.memory.v2.OmniMemory2
import com.omnix.assistant.agent.memory.v2.RelationType
import com.omnix.assistant.agent.memory.v2.Sensitivity
import com.omnix.assistant.agent.memory.v2.embed.E5Small
import com.omnix.assistant.agent.memory.v2.embed.EmbeddingModelManager
import com.omnix.assistant.agent.memory.v2.embed.EmbeddingModelState
import com.omnix.assistant.agent.memory.v2.recall.HiddenMemory
import com.omnix.assistant.agent.memory.v2.recall.HiddenRequest
import com.omnix.assistant.agent.memory.v2.store.Memory2Runtime
import com.omnix.assistant.agent.memory.v2.store.MemorySettingsStore
import com.omnix.assistant.agent.memory.v2.store.MemoryState
import com.omnix.assistant.core.privacy.DataEraser
import com.omnix.assistant.core.privacy.DeletionKind
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Строка памяти на экране. */
data class MemoryFactUi(
    val id: Long,
    val text: String,
    val category: FactCategory,
    val status: FactStatus,
    val onPhoneOnly: Boolean,
    val updatedAt: Long
)

/** Подробности записи: история значений и связанные факты. */
data class MemoryDetailUi(val fact: MemoryFactUi, val history: List<MemoryFactUi>, val related: List<MemoryFactUi>)

/** Итог операции с копией — экран показывает его строкой. */
sealed interface BackupMessage {
    data class Saved(val facts: Int) : BackupMessage
    data class Imported(val added: Int, val skipped: Int) : BackupMessage
    data class Failed(val kind: MemoryBackupException.Kind?) : BackupMessage
}

data class MemoryUiState(
    val state: MemoryState = MemoryState.Ready,
    val enabled: Boolean = true,
    val cloudPersonal: Boolean = true,
    val activeCount: Int = 0,
    val historyCount: Int = 0,
    val categories: Map<FactCategory, Int> = emptyMap(),
    val lastUpdatedAt: Long = 0L,
    val approxBytes: Long = 0L,
    val lastBackupAt: Long = 0L,
    val facts: List<MemoryFactUi> = emptyList(),
    val query: String = "",
    val filter: FactCategory? = null,
    val showHistory: Boolean = false,
    val detail: MemoryDetailUi? = null,
    val semantic: EmbeddingModelState = EmbeddingModelState.NotInstalled,
    val busy: Boolean = false,
    val message: BackupMessage? = null,
    val procedures: List<ProcedureEntryUi> = emptyList(),
    /** Что человек попросил не вспоминать: запись цела, её можно вернуть. */
    val hidden: List<HiddenRequest> = emptyList()
)

/**
 * «Память» (Memory 2.0): обзор, просмотр с поиском и фильтрами, история
 * изменений и связи, управление (включить, облако, смысловой поиск, очистить),
 * экспорт и импорт зашифрованной копии через Storage Access Framework.
 */
@HiltViewModel
class MemoryViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val runtime: Memory2Runtime,
    private val settings: MemorySettingsStore,
    private val models: EmbeddingModelManager,
    private val journal: JournalStorage,
    private val procedureDao: ProcedureDao,
    private val eraser: DataEraser,
    private val hiddenMemory: HiddenMemory
) : ViewModel() {

    private val _ui = MutableStateFlow(MemoryUiState())
    val ui: StateFlow<MemoryUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch { settings.state.collect { p -> _ui.update { it.copy(enabled = p.enabled, cloudPersonal = p.cloudPersonal) } } }
        viewModelScope.launch { runtime.state.collect { s -> _ui.update { it.copy(state = s) } } }
        viewModelScope.launch(Dispatchers.IO) { hiddenMemory.load().spans.collect { _ui.update { it.copy(hidden = hiddenMemory.requests()) } } }
        viewModelScope.launch { models.state.collect { s -> _ui.update { it.copy(semantic = s) } } }
        viewModelScope.launch {
            procedureDao.getAllProceduresStream().collect { list ->
                _ui.update { state -> state.copy(procedures = list.map { ProcedureEntryUi(it.triggerPhrase, it.executionCount) }) }
            }
        }
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val memory = runtime.memory() ?: return@launch
            val all = withContext(Dispatchers.IO) { allFacts(memory) }
            val active = all.filter { it.status == FactStatus.ACTIVE || it.status == FactStatus.DISPUTED }
            _ui.update { s ->
                s.copy(
                    activeCount = active.size,
                    historyCount = all.size - active.size,
                    categories = active.groupingBy { it.category }.eachCount(),
                    lastUpdatedAt = all.maxOfOrNull { it.updatedAt } ?: 0L,
                    approxBytes = all.sumOf { (it.text.length + it.obj.length) * 2L + ROW_OVERHEAD },
                    lastBackupAt = settings.lastBackupAt,
                    facts = filtered(all, s.query, s.filter, s.showHistory)
                )
            }
        }
    }

    private suspend fun allFacts(memory: OmniMemory2): List<MemoryFact> {
        val result = ArrayList<MemoryFact>()
        var after = 0L
        while (true) {
            val page = memory.store.page(MemoryStore.ALL_STATUSES - FactStatus.DELETED, after, PAGE)
            if (page.isEmpty()) break
            result += page.filter { it.status != FactStatus.DELETED && it.text.isNotBlank() }
            after = page.last().id
        }
        return result
    }

    private fun filtered(all: List<MemoryFact>, query: String, filter: FactCategory?, history: Boolean): List<MemoryFactUi> {
        val q = query.trim().lowercase()
        return all.asSequence()
            .filter { history || it.status == FactStatus.ACTIVE || it.status == FactStatus.DISPUTED }
            .filter { filter == null || it.category == filter }
            .filter { q.isEmpty() || it.text.lowercase().contains(q) || it.obj.lowercase().contains(q) }
            .sortedWith(compareBy<MemoryFact> { it.status != FactStatus.ACTIVE }.thenByDescending { it.updatedAt })
            .map { it.toUi() }
            .toList()
    }

    fun setQuery(query: String) {
        _ui.update { it.copy(query = query) }
        refresh()
    }

    fun setFilter(category: FactCategory?) {
        _ui.update { it.copy(filter = category) }
        refresh()
    }

    fun setShowHistory(show: Boolean) {
        _ui.update { it.copy(showHistory = show) }
        refresh()
    }

    fun setEnabled(enabled: Boolean) = settings.setEnabled(enabled)
    fun setCloudPersonal(allowed: Boolean) = settings.setCloudPersonal(allowed)

    fun openDetail(id: Long) {
        viewModelScope.launch {
            val memory = runtime.memory() ?: return@launch
            val fact = memory.store.get(id) ?: return@launch
            val history = memory.graph.history(id).map { it.toUi() }
            val related = memory.graph.neighbors(id, RELATED_TYPES).map { it.second.toUi() }.filter { r -> history.none { it.id == r.id } }
            _ui.update { it.copy(detail = MemoryDetailUi(fact.toUi(), history, related)) }
        }
    }

    fun closeDetail() = _ui.update { it.copy(detail = null) }

    fun delete(id: Long) {
        viewModelScope.launch {
            runtime.memory()?.delete(id)
            _ui.update { it.copy(detail = null) }
            refresh()
        }
    }

    fun add(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            runtime.memory()?.rememberExplicit(clean)
            refresh()
        }
    }

    fun restoreHidden(requestTurnId: Long) {
        viewModelScope.launch(Dispatchers.IO) { hiddenMemory.restore(requestTurnId) }
    }

    fun removeProcedure(trigger: String) {
        viewModelScope.launch { procedureDao.deleteProcedure(trigger) }
    }

    /** Полная очистка: новые и старые таблицы, ключ шифрования пересоздаётся. */
    fun wipeAll() {
        viewModelScope.launch {
            eraser.erase(DeletionKind.MEMORY)
            refresh()
        }
    }

    fun downloadModel(anyNetwork: Boolean) = models.download(anyNetwork)

    fun deleteModel() {
        viewModelScope.launch { models.delete() }
    }

    fun export(uri: Uri, password: CharArray) {
        _ui.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) {
                try {
                    val memory = runtime.memory() ?: return@withContext BackupMessage.Failed(null)
                    val hidden = hiddenMemory.factsToCopy() ?: return@withContext BackupMessage.Failed(null)
                    val payload = MemoryBackupService(memory.store).snapshot(journal.load(), settings.current(), E5Small.MODEL_ID, hidden)
                    val out = context.contentResolver.openOutputStream(uri, "wt") ?: return@withContext BackupMessage.Failed(null)
                    out.use { MemoryBackupCodec.write(payload, password, it) }
                    settings.lastBackupAt = System.currentTimeMillis()
                    BackupMessage.Saved(payload.facts.size)
                } catch (e: MemoryBackupException) {
                    BackupMessage.Failed(e.kind)
                } catch (e: java.io.IOException) {
                    BackupMessage.Failed(null)
                } catch (e: SecurityException) {
                    BackupMessage.Failed(null)
                } finally {
                    password.fill(' ')
                }
            }
            _ui.update { it.copy(busy = false, message = message) }
            refresh()
        }
    }

    fun import(uri: Uri, password: CharArray) {
        _ui.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val message = withContext(Dispatchers.IO) {
                try {
                    val memory = runtime.memory() ?: return@withContext BackupMessage.Failed(null)
                    val input = context.contentResolver.openInputStream(uri) ?: return@withContext BackupMessage.Failed(null)
                    val payload = input.use { MemoryBackupCodec.read(it, password) }
                    val report = MemoryBackupService(memory.store).restore(payload, hiddenMemory::hideCopied)
                    payload.journal?.let { mergeJournal(it) }
                    BackupMessage.Imported(report.added, report.skipped)
                } catch (e: MemoryBackupException) {
                    BackupMessage.Failed(e.kind)
                } catch (e: java.io.IOException) {
                    BackupMessage.Failed(null)
                } catch (e: SecurityException) {
                    BackupMessage.Failed(null)
                } finally {
                    password.fill(' ')
                }
            }
            _ui.update { it.copy(busy = false, message = message) }
            refresh()
        }
    }

    /** Дневник из копии: если на телефоне пусто — как есть; иначе остаётся текущий (без потери записей телефона). */
    private fun mergeJournal(json: String) {
        val current = journal.load()?.trim()
        if (current.isNullOrEmpty() || current == "[]") journal.save(json)
    }

    fun clearMessage() = _ui.update { it.copy(message = null) }

    private fun MemoryFact.toUi() = MemoryFactUi(id, text, category, status, sensitivity == Sensitivity.SENSITIVE, updatedAt)

    private companion object {
        const val PAGE = 500
        const val ROW_OVERHEAD = 200L
        val RELATED_TYPES = setOf(
            RelationType.BELONGS_TO, RelationType.RELATED_TO, RelationType.CAUSED_BY, RelationType.DEPENDS_ON,
            RelationType.ASSOCIATED_WITH, RelationType.CONTRADICTS, RelationType.CREATED_FROM
        )
    }
}
