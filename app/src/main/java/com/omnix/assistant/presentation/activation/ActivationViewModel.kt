package com.omnix.assistant.presentation.activation

import android.content.Context
import android.widget.Toast
import com.omnix.assistant.presentation.devices.formatTrialDate
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.R
import com.omnix.assistant.core.clip.ClipPairOutcome
import com.omnix.assistant.core.clip.ClipPairService
import com.omnix.assistant.core.license.ActivationResult
import com.omnix.assistant.core.license.LicenseInfo
import com.omnix.assistant.core.license.LicenseManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ActivationUiState(
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val licenseInfo: LicenseInfo? = null,
    val isActivated: Boolean = false
)

/**
 * Активация только наушниками OMNIX: вход по коду убран 14.12 (решение владельца).
 * Код активации остался лишь на сервере — для поддержки и старых установок.
 *
 * Исключение для отдельного телефона (владелец, 23.12): в сборке для своих код от
 * администратора вводится после долгого нажатия на знак — см. [isCodeEntryAllowed].
 */
@HiltViewModel
class ActivationViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val licenseManager: LicenseManager,
    private val clipPairs: ClipPairService
) : ViewModel() {

    private val _uiState = MutableStateFlow(ActivationUiState(
        isActivated = licenseManager.isActivatedAndValid(),
        licenseInfo = licenseManager.getLicenseInfo()
    ))
    val uiState: StateFlow<ActivationUiState> = _uiState.asStateFlow()

    init {
        observeLicense()
    }

    private fun observeLicense() {
        viewModelScope.launch {
            licenseManager.licenseFlow.collectLatest { info ->
                _uiState.update {
                    it.copy(
                        licenseInfo = info,
                        isActivated = info.isActivated && !info.isExpired
                    )
                }
            }
        }
    }

    /** Одноразовый код от администратора; сервер привязывает его к этому телефону. */
    fun activateWithCode(code: String) {
        if (_uiState.value.isLoading || code.isBlank()) return
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            val error = when (val result = licenseManager.activateWithCode(code)) {
                is ActivationResult.Success -> null
                is ActivationResult.InvalidCode -> result.reason
                is ActivationResult.ServiceUnavailable -> result.message
                is ActivationResult.AlreadyExpired -> result.message
            }
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = error,
                    isActivated = licenseManager.isActivatedAndValid(),
                    licenseInfo = licenseManager.getLicenseInfo()
                )
            }
        }
    }

    /**
     * Подключённые наушники OMNIX, зарегистрированные при упаковке, сами дают
     * доступ (сервер создаёт аккаунт и лицензию).
     */
    fun activateWithPair() {
        if (_uiState.value.isLoading) return
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            val result = clipPairs.bindConnected(withAccount = false)
            val outcome = result.outcome
            result.trialUntil?.let { until ->
                // Экран сразу уходит дальше — пробный показываем тостом.
                Toast.makeText(context, context.getString(R.string.omnix_pair_trial_until, formatTrialDate(until)), Toast.LENGTH_LONG).show()
            }
            _uiState.update {
                if (outcome == ClipPairOutcome.ADDED) {
                    it.copy(
                        isLoading = false,
                        isActivated = licenseManager.isActivatedAndValid(),
                        licenseInfo = licenseManager.getLicenseInfo()
                    )
                } else {
                    it.copy(isLoading = false, errorMessage = context.getString(outcome.messageRes))
                }
            }
        }
    }
}

/** Вход по коду есть только в сборке для своих (staging); у покупателей — только наушники OMNIX. */
internal fun isCodeEntryAllowed(flavor: String): Boolean = flavor == "staging"
