package com.omnix.assistant.presentation.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.agent.automation.dao.AutomationDao
import com.omnix.assistant.agent.automation.entity.AutomationEntity
import com.omnix.assistant.core.license.LicenseInfo
import com.omnix.assistant.core.license.LicenseManager
import com.omnix.assistant.core.security.AccessTokenPolicy
import com.omnix.assistant.core.security.SecurityManager
import com.omnix.assistant.data.preferences.SettingsDataStore
import com.omnix.assistant.domain.usecases.GetSettingsUseCase
import com.omnix.assistant.domain.usecases.SaveSettingsUseCase
import com.omnix.assistant.voice.wakeword.clearNearMiss
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SettingsUiState(
    val userName: String = "",
    /** Токен доступа к OMNIX API (Этап 3). Ключей провайдеров на устройстве нет. */
    val accessToken: String = "",
    val isAccessTokenHidden: Boolean = true,
    val isAccessTokenInvalid: Boolean = false,
    val systemPrompt: String = "",
    val speechRate: Float = 1.0f,
    val speechPitch: Float = 1.0f,
    val selectedModel: String = "server-managed",
    val isHeadsetOnlyMode: Boolean = false,
    val wakeWordSensitivity: Float = 0.5f,
    /** Near-miss захват (данные v0.2): доступен только в dev/staging. */
    val nearMissCapture: Boolean = false,
    /** Мастер-выключатель wake-word «Omni» (план пересборки фронта, блок 7). */
    val wakeWordEnabled: Boolean = false,
    val capsuleEnabled: Boolean = true,
    val automations: List<AutomationEntity> = emptyList(),
    val licenseInfo: LicenseInfo? = null,
    val isSavedSuccess: Boolean = false
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val getSettingsUseCase: GetSettingsUseCase,
    private val saveSettingsUseCase: SaveSettingsUseCase,
    private val securityManager: SecurityManager,
    private val automationDao: AutomationDao,
    private val licenseManager: LicenseManager,
    private val settingsDataStore: SettingsDataStore,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState(licenseInfo = licenseManager.getLicenseInfo()))
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        loadSettings()
        loadAutomations()
        observeLicense()
        observeNearMissCapture()
        observeWakeWordEnabled()
        observeCapsuleEnabled()
    }

    private fun loadSettings() {
        _uiState.update { it.copy(accessToken = securityManager.getAccessToken()) }

        viewModelScope.launch {
            getSettingsUseCase().collectLatest { settings ->
                _uiState.update { 
                    it.copy(
                        userName = settings.userName,
                        systemPrompt = settings.systemPrompt,
                        speechRate = settings.speechRate,
                        speechPitch = settings.speechPitch,
                        selectedModel = settings.selectedModel,
                        isHeadsetOnlyMode = settings.isHeadsetOnlyMode,
                        wakeWordSensitivity = settings.wakeWordSensitivity
                    )
                }
            }
        }
    }

    private fun loadAutomations() {
        viewModelScope.launch {
            automationDao.getAllAutomationsStream().collectLatest { rules ->
                _uiState.update { it.copy(automations = rules) }
            }
        }
    }

    private fun observeNearMissCapture() {
        viewModelScope.launch {
            settingsDataStore.nearMissCaptureFlow.collectLatest { enabled ->
                _uiState.update { it.copy(nearMissCapture = enabled) }
            }
        }
    }

    private fun observeCapsuleEnabled() {
        viewModelScope.launch {
            settingsDataStore.capsuleEnabledFlow.collectLatest { enabled ->
                _uiState.update { it.copy(capsuleEnabled = enabled) }
            }
        }
    }

    private fun observeWakeWordEnabled() {
        viewModelScope.launch {
            settingsDataStore.wakeWordEnabledFlow.collectLatest { enabled ->
                _uiState.update { it.copy(wakeWordEnabled = enabled) }
            }
        }
    }

    private fun observeLicense() {
        viewModelScope.launch {
            licenseManager.licenseFlow.collectLatest { info ->
                _uiState.update { it.copy(licenseInfo = info) }
            }
        }
    }

    fun toggleAutomation(ruleId: String, isEnabled: Boolean) {
        viewModelScope.launch {
            automationDao.toggleEnabled(ruleId, isEnabled)
        }
    }

    fun deleteAutomation(ruleId: String) {
        viewModelScope.launch {
            automationDao.deleteAutomation(ruleId)
        }
    }

    fun onUserNameChanged(name: String) {
        _uiState.update { it.copy(userName = name) }
    }

    /** Профиль: имя сохраняется сразу, без общей кнопки «Сохранить». */
    fun saveUserName(name: String) {
        val trimmed = name.trim()
        _uiState.update { it.copy(userName = trimmed) }
        viewModelScope.launch {
            saveSettingsUseCase.saveUserName(trimmed)
        }
    }

    fun onAccessTokenChanged(token: String) {
        _uiState.update {
            it.copy(
                accessToken = token,
                isAccessTokenInvalid = false,
                isSavedSuccess = false
            )
        }
    }

    fun toggleAccessTokenVisibility() {
        _uiState.update { it.copy(isAccessTokenHidden = !it.isAccessTokenHidden) }
    }

    fun onSystemPromptChanged(prompt: String) {
        // Новая правка стиля снова делает «Сохранить» активной.
        _uiState.update { it.copy(systemPrompt = prompt, isSavedSuccess = false) }
    }

    /**
     * Скорость речи сохраняется сразу, как наушники и чувствительность:
     * общий [saveAllSettings] молча отказывал при битом токене.
     */
    fun onSpeechRateChanged(rate: Float) {
        _uiState.update { it.copy(speechRate = rate) }
        viewModelScope.launch {
            saveSettingsUseCase.saveSpeechRate(rate)
        }
    }

    fun onSpeechPitchChanged(pitch: Float) {
        _uiState.update { it.copy(speechPitch = pitch) }
    }

    fun onHeadsetOnlyModeChanged(enabled: Boolean) {
        _uiState.update { it.copy(isHeadsetOnlyMode = enabled) }
        viewModelScope.launch {
            saveSettingsUseCase.saveHeadsetOnlyMode(enabled)
        }
    }

    fun onWakeWordSensitivityChanged(sensitivity: Float) {
        _uiState.update { it.copy(wakeWordSensitivity = sensitivity) }
        viewModelScope.launch {
            saveSettingsUseCase.saveWakeWordSensitivity(sensitivity)
        }
    }

    /**
     * Near-miss захват (данные v0.2, только dev/staging): запись 2.5-с
     * аудио-хвостов на кадры, где «Omni» почти распознано. Только явное
     * включение; запись app-private, с капом 40 МБ.
     */
    fun onNearMissCaptureChanged(enabled: Boolean) {
        _uiState.update { it.copy(nearMissCapture = enabled) }
        viewModelScope.launch {
            settingsDataStore.setNearMissCapture(enabled)
        }
    }

    /**
     * Мастер-выключатель wake-word: immediate-write в тот же DataStore-ключ,
     * который NeuralWakeWordEngine читает на старте прослушивания. Dev-ручки
     * (patience/cooldown/debug) в UI не выводятся — план владельца.
     */
    fun onWakeWordEnabledChanged(enabled: Boolean) {
        _uiState.update { it.copy(wakeWordEnabled = enabled) }
        viewModelScope.launch {
            settingsDataStore.setWakeWordEnabled(enabled)
        }
    }

    fun onCapsuleEnabledChanged(enabled: Boolean) {
        _uiState.update { it.copy(capsuleEnabled = enabled) }
        viewModelScope.launch { settingsDataStore.setCapsuleEnabled(enabled) }
    }

    /** Удаление всех near-miss записей (privacy-выход). Возвращает число файлов. */
    fun clearNearMissCaptures(): Int {
        return context.filesDir.clearNearMiss()
    }

    /** «Стиль ответов»: свой путь, потому что [saveAllSettings] отказывает при неверном токене. */
    fun saveSystemPrompt() {
        viewModelScope.launch {
            saveSettingsUseCase.saveSystemPrompt(_uiState.value.systemPrompt)
            _uiState.update { it.copy(isSavedSuccess = true) }
        }
    }

    fun saveAllSettings() {
        viewModelScope.launch {
            val state = _uiState.value
            val token = state.accessToken.trim()
            if (token.isNotEmpty() && !AccessTokenPolicy.isValid(token)) {
                _uiState.update {
                    it.copy(isAccessTokenInvalid = true, isSavedSuccess = false)
                }
                return@launch
            }
            securityManager.saveAccessToken(token)
            saveSettingsUseCase.saveUserName(state.userName)
            saveSettingsUseCase.saveSystemPrompt(state.systemPrompt)
            saveSettingsUseCase.saveSpeechRate(state.speechRate)
            saveSettingsUseCase.saveSpeechPitch(state.speechPitch)
            saveSettingsUseCase.saveModel(state.selectedModel)
            saveSettingsUseCase.saveHeadsetOnlyMode(state.isHeadsetOnlyMode)
            saveSettingsUseCase.saveWakeWordSensitivity(state.wakeWordSensitivity)
            _uiState.update { it.copy(isSavedSuccess = true) }
        }
    }
}
