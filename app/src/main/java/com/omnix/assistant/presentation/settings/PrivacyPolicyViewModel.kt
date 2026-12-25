package com.omnix.assistant.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.agent.policy.ActionPolicySettingsProvider
import com.omnix.assistant.agent.policy.CallConfirmationPolicy
import com.omnix.assistant.agent.policy.MessagingConfirmationPolicy
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Когда OMNIX переспрашивает и кому верит без вопроса. */
data class PrivacyPolicyUiState(
    val callPolicy: CallConfirmationPolicy = CallConfirmationPolicy.ALWAYS,
    val messagingPolicy: MessagingConfirmationPolicy = MessagingConfirmationPolicy.ALWAYS,
    val trustedContacts: List<String> = emptyList()
) {
    /** «Спрашивать перед звонком и сообщением»: переспрашивает хотя бы в одном случае. */
    val asksFirst: Boolean
        get() = callPolicy != CallConfirmationPolicy.NEVER || messagingPolicy != MessagingConfirmationPolicy.NEVER
}

/** Каждая правка пишется сразу, без кнопки «Сохранить». */
@HiltViewModel
class PrivacyPolicyViewModel @Inject constructor(
    private val policyProvider: ActionPolicySettingsProvider
) : ViewModel() {

    private val _uiState = MutableStateFlow(PrivacyPolicyUiState())
    val uiState: StateFlow<PrivacyPolicyUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            policyProvider.settings.collectLatest { settings ->
                _uiState.update {
                    it.copy(
                        callPolicy = settings.callPolicy,
                        messagingPolicy = settings.messagingPolicy,
                        trustedContacts = settings.trustedContacts.toList()
                    )
                }
            }
        }
    }

    /** Один переключатель на звонки и сообщения; деньги и удаление подтверждаются всегда. */
    fun setAsksFirst(asks: Boolean) {
        viewModelScope.launch {
            policyProvider.update {
                it.copy(
                    callPolicy = if (asks) CallConfirmationPolicy.ALWAYS else CallConfirmationPolicy.NEVER,
                    messagingPolicy = if (asks) MessagingConfirmationPolicy.ALWAYS else MessagingConfirmationPolicy.NEVER
                )
            }
        }
    }

    fun setCallPolicy(policy: CallConfirmationPolicy) {
        viewModelScope.launch {
            policyProvider.update { it.copy(callPolicy = policy) }
        }
    }

    fun setMessagingPolicy(policy: MessagingConfirmationPolicy) {
        viewModelScope.launch {
            policyProvider.update { it.copy(messagingPolicy = policy) }
        }
    }

    /** Пустая строка после trim игнорируется; дубль не создаётся. */
    fun addTrustedContact(raw: String) {
        val contact = raw.trim()
        if (contact.isEmpty()) return
        viewModelScope.launch {
            policyProvider.update { settings ->
                if (contact in settings.trustedContacts) settings
                else settings.copy(trustedContacts = settings.trustedContacts + contact)
            }
        }
    }

    fun removeTrustedContact(contact: String) {
        viewModelScope.launch {
            policyProvider.update { settings ->
                settings.copy(trustedContacts = settings.trustedContacts - contact)
            }
        }
    }
}
