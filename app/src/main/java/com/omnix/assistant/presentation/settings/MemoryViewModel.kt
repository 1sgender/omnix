package com.omnix.assistant.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.agent.memory.dao.ProcedureDao
import com.omnix.assistant.agent.memory.v2.FactCategory
import com.omnix.assistant.agent.memory.v2.FactStatus
import com.omnix.assistant.agent.memory.v2.MemoryFact
import com.omnix.assistant.agent.memory.v2.MemoryStore
import com.omnix.assistant.agent.memory.v2.OmniMemory2
import com.omnix.assistant.agent.memory.v2.RelationType
import com.omnix.assistant.agent.memory.v2.Sensitivity
import com.omnix.assistant.agent.memory.v2.embed.EmbeddingModelManager
import com.omnix.assistant.agent.memory.v2.embed.EmbeddingModelState
import com.omnix.assistant.agent.memory.v2.recall.HiddenMemory
import com.omnix.assistant.agent.memory.v2.recall.HiddenRequest
import com.omnix.assistant.agent.memory.v2.store.Memory2Runtime
import com.omnix.assistant.agent.memory.v2.store.MemorySettingsStore
import com.omnix.assistant.agent.memory.v2.store.MemoryState
import dagger.hilt.android.lifecycle.HiltViewModel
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

/** Запомненная команда: на что откликается и сколько раз выполнена. */
data class ProcedureEntryUi(val trigger: String, val executions: Int)

data class MemoryUiState(
    val state: MemoryState = MemoryState.Ready,
    val enabled: Boolean = true,
    val activeCount: Int = 0,
    val historyCount: Int = 0,
    val categories: Map<FactCategory, Int> = emptyMap(),
    val lastUpdatedAt: Long = 0L,
    val approxBytes: Long = 0L,
    val facts: List<MemoryFactUi> = emptyList(),
    val query: String = "",
    val filter: FactCategory? = null,
    val showHistory: Boolean = false,
    val detail: MemoryDetailUi? = null,
    val semantic: EmbeddingModelState = EmbeddingModelState.NotInstalled,
    val procedures: List<ProcedureEntryUi> = emptyList(),
    /** Что человек попросил не вспоминать: запись цела, её можно вернуть. */
    val hidden: List<HiddenRequest> = emptyList()
)

/**
 * «Память» (Memory 2.0): обзор, просмотр с поиском и фильтрами, история изменений и связи,
 * «Помнить обо мне» и смысловой поиск.
 */
@HiltViewModel
class MemoryViewModel @Inject constructor(
    private val runtime: Memory2Runtime,
    private val settings: MemorySettingsStore,
    private val models: EmbeddingModelManager,
    private val procedureDao: ProcedureDao,
    private val hiddenMemory: HiddenMemory
) : ViewModel() {

    private val _ui = MutableStateFlow(MemoryUiState())
    val ui: StateFlow<MemoryUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch { settings.state.collect { p -> _ui.update { it.copy(enabled = p.enabled) } } }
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

    fun downloadModel(anyNetwork: Boolean) = models.download(anyNetwork)

    fun deleteModel() {
        viewModelScope.launch { models.delete() }
    }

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
