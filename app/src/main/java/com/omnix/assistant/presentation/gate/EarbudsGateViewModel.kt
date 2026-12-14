package com.omnix.assistant.presentation.gate

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.core.admin.AdminModelStore
import com.omnix.assistant.core.clip.ClipPairGate
import com.omnix.assistant.core.clip.ClipPairOutcome
import com.omnix.assistant.core.clip.ClipPairService
import com.omnix.assistant.core.clip.ConnectedPair
import com.omnix.assistant.core.license.LicenseManager
import com.omnix.assistant.voice.audio.BluetoothAudioRouter
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** Что показывает заглушка вместо приложения. */
enum class EarbudsGateStep {
    /** Своя пара подключена (или сервер пару не требует) — приложение открыто. */
    OPEN,

    /** Наушников нет: подключите наушники OMNIX. */
    CONNECT,

    /** Подключены наушники, спрашиваем сервер, что это за пара. */
    CHECKING,

    /** Подключены свободные наушники OMNIX из реестра — их можно привязать к аккаунту. */
    BIND,

    /** Подключены наушники не OMNIX (или чужая пара). */
    NOT_OMNIX
}

data class EarbudsGateUiState(
    val step: EarbudsGateStep = EarbudsGateStep.CHECKING,
    val isBinding: Boolean = false,
    val messageRes: Int? = null,
    val isOperator: Boolean = false
)

/**
 * Заглушка «только с наушниками OMNIX» (решение владельца 14.12): без
 * подключённой своей пары приложение не открывается.
 *
 * Список своих пар — из validate-ответа сервера (LicenseInfo.clipBinding,
 * работает и офлайн по кэшу), адреса — от Bluetooth. Пока приложение закрыто,
 * перепроверяем чаще: адрес профиля HEADSET появляется через секунды после
 * подключения. Сервер спрашиваем только при смене подключённого адреса.
 */
@HiltViewModel
class EarbudsGateViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val licenseManager: LicenseManager,
    private val bluetoothAudioRouter: BluetoothAudioRouter,
    private val clipPairs: ClipPairService
) : ViewModel() {

    private val _uiState = MutableStateFlow(EarbudsGateUiState(isOperator = AdminModelStore.isAdmin(context)))
    val uiState: StateFlow<EarbudsGateUiState> = _uiState.asStateFlow()

    private val wake = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Адрес, о котором уже спросили сервер, и его ответ. */
    private var checkedAddress: String? = null
    private var checkedStep: EarbudsGateStep = EarbudsGateStep.CHECKING

    /** Оператор упаковки открыл приложение без своей пары — до конца процесса. */
    private var operatorBypass = false

    init {
        viewModelScope.launch { licenseManager.licenseFlow.collect { wake.tryEmit(Unit) } }
        viewModelScope.launch { bluetoothAudioRouter.audioState.collect { wake.tryEmit(Unit) } }
        viewModelScope.launch {
            while (isActive) {
                recompute()
                val wait = if (_uiState.value.step == EarbudsGateStep.OPEN) OPEN_POLL_MS else BLOCKED_POLL_MS
                withTimeoutOrNull(wait) { wake.first() }
            }
        }
    }

    private suspend fun recompute() {
        val binding = licenseManager.getLicenseInfo().clipBinding
        if (operatorBypass || ClipPairGate.isAppUnlocked(binding, bluetoothAudioRouter.connectedAudioAddresses())) {
            setStep(EarbudsGateStep.OPEN)
            return
        }
        val address = clipPairs.connectedAddress()
        if (address == null) {
            checkedAddress = null
            setStep(EarbudsGateStep.CONNECT)
            return
        }
        if (address == checkedAddress) {
            setStep(checkedStep)
            return
        }
        setStep(EarbudsGateStep.CHECKING)
        val step = when (clipPairs.connectedPair()) {
            is ConnectedPair.Available -> EarbudsGateStep.BIND
            // Сервер считает пару нашей, а кэш лицензии ещё старый — обновить его.
            is ConnectedPair.Own -> {
                licenseManager.refreshFromServer()
                EarbudsGateStep.CHECKING
            }
            ConnectedPair.NotOmnix -> EarbudsGateStep.NOT_OMNIX
            // Сервер не ответил: спросим снова на следующем круге.
            ConnectedPair.None -> return
        }
        // Один запрос к серверу на адрес: после обновления лицензии своя пара
        // открывает приложение раньше, чем дойдёт до этого кэша.
        checkedAddress = address
        checkedStep = step
        setStep(step)
    }

    private fun setStep(step: EarbudsGateStep) {
        _uiState.update { if (it.step == step) it else it.copy(step = step, messageRes = null) }
    }

    /** Привязать подключённые свободные наушники OMNIX к этому аккаунту. */
    fun bind() {
        if (_uiState.value.isBinding) return
        _uiState.update { it.copy(isBinding = true, messageRes = null) }
        viewModelScope.launch {
            val outcome = clipPairs.bindConnected(withAccount = true).outcome
            _uiState.update {
                it.copy(isBinding = false, messageRes = if (outcome == ClipPairOutcome.ADDED) null else outcome.messageRes)
            }
            if (outcome != ClipPairOutcome.ADDED) checkedAddress = null
            wake.tryEmit(Unit)
        }
    }

    /** Оператор регистрирует наушники покупателей со своего телефона — ему заглушка не мешает. */
    fun operatorContinue() {
        if (!_uiState.value.isOperator) return
        operatorBypass = true
        wake.tryEmit(Unit)
    }

    private companion object {
        const val OPEN_POLL_MS = 5_000L
        const val BLOCKED_POLL_MS = 2_000L
    }
}
