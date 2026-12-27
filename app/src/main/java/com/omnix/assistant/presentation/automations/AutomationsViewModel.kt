package com.omnix.assistant.presentation.automations

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.agent.automation.Scenarios
import com.omnix.assistant.agent.automation.dao.AutomationDao
import com.omnix.assistant.agent.automation.engine.AutomationLimitReachedException
import com.omnix.assistant.agent.automation.engine.PersonalAutomationEngine
import com.omnix.assistant.agent.automation.entity.AutomationEntity
import com.omnix.assistant.agent.automation.model.AutomationDescriptions
import com.omnix.assistant.agent.automation.model.RuleLabels
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One rule as the screen shows it (§3): every field comes from the real entity. */
data class AutomationUiModel(
    val ruleId: String,
    val labels: RuleLabels,
    val lastTriggeredAt: Long?,
    val triggerCount: Int,
    val isEnabled: Boolean
)

data class AutomationsUiState(
    /** null — список ещё читается. */
    val rules: List<AutomationUiModel>? = null,
    /** Лимит тарифа на свои правила, если создать не удалось; null — ошибки нет. */
    val limitReached: Int? = null
)

/**
 * «Сценарии» (gap report 2026-09-26, block 1): the list is the same live Room stream the engine
 * matches against, so a disabled or deleted rule stops firing because the matcher reads the same
 * rows — not because the UI hides it.
 */
@HiltViewModel
class AutomationsViewModel @Inject constructor(
    private val automationDao: AutomationDao,
    private val scenarios: Scenarios,
    private val automationEngine: PersonalAutomationEngine
) : ViewModel() {

    private val _uiState = MutableStateFlow(AutomationsUiState())
    val uiState: StateFlow<AutomationsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            automationDao.getAllAutomationsStream().collect { rules ->
                _uiState.update { state ->
                    state.copy(rules = rules.map { it.toUiModel() })
                }
            }
        }
    }

    fun toggleRule(ruleId: String, enabled: Boolean) {
        viewModelScope.launch { scenarios.setEnabled(ruleId, enabled) }
    }

    /**
     * Новое правило из формы экрана. [name] собирает экран из переведённых подписей. Лимит тарифа
     * показывается честно, а не молча.
     */
    fun createRule(draft: AutomationDraft, name: String) {
        if (!draft.isComplete) return
        viewModelScope.launch {
            try {
                automationEngine.createAutomationRule(
                    name = name,
                    triggerType = draft.trigger.type,
                    triggerParam = draft.triggerParam,
                    actions = draft.toolCalls(),
                    cooldownMs = draft.cooldownMs
                )
                _uiState.update { it.copy(limitReached = null) }
            } catch (e: AutomationLimitReachedException) {
                _uiState.update { it.copy(limitReached = e.max) }
            }
        }
    }

    /** «Проверить сейчас»: сценарий выполняется сразу — слышно, правильно ли OMNIX его понял. */
    fun testRule(ruleId: String) {
        viewModelScope.launch { automationEngine.runRuleNow(ruleId) }
    }

    fun dismissLimit() {
        _uiState.update { it.copy(limitReached = null) }
    }

    fun deleteRule(ruleId: String) {
        viewModelScope.launch { scenarios.delete(ruleId) }
    }

    private fun AutomationEntity.toUiModel() = AutomationUiModel(
        ruleId = ruleId,
        labels = AutomationDescriptions.of(this),
        lastTriggeredAt = lastTriggeredAt.takeIf { it > 0L },
        triggerCount = triggerCount,
        isEnabled = isEnabled
    )
}
