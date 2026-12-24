package com.omnix.assistant.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.agent.messages.MessengerSettings
import com.omnix.assistant.agent.messages.mail.MailAccount
import com.omnix.assistant.agent.messages.mail.MailAccountStore
import com.omnix.assistant.agent.messages.mail.MailException
import com.omnix.assistant.agent.messages.mail.MailInbox
import com.omnix.assistant.agent.messages.mail.MailProviders
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Почта в настройках: подключённый адрес, проверка входа, ошибка. */
data class MailUiState(
    val connectedEmail: String? = null,
    val checking: Boolean = false,
    val error: MailUiError? = null
)

enum class MailUiError { EMAIL, SERVER, PASSWORD, AUTH, NETWORK, PROTOCOL }

/**
 * Голос → Сообщения: «читать новые сообщения вслух» в наушниках и почтовый ящик
 * по паролю приложения. Ящик сохраняется только после удачного входа на сервер.
 */
@HiltViewModel
class MessengerSettingsViewModel @Inject constructor(
    private val settings: MessengerSettings,
    private val mailAccounts: MailAccountStore,
    private val mailInbox: MailInbox
) : ViewModel() {
    val announce: StateFlow<Boolean> = settings.announceFlow

    private val _mail = MutableStateFlow(MailUiState())
    val mail: StateFlow<MailUiState> = _mail.asStateFlow()

    init {
        viewModelScope.launch {
            val email = withContext(Dispatchers.IO) { mailAccounts.load()?.email }
            _mail.update { it.copy(connectedEmail = email) }
        }
    }

    fun setAnnounce(enabled: Boolean) = settings.setAnnounce(enabled)

    fun connectMail(email: String, password: String, server: String) {
        if (_mail.value.checking) return
        val address = email.trim()
        val known = MailProviders.knownHost(address)
        val host = server.trim().ifEmpty { MailProviders.guessHost(address).orEmpty() }.lowercase()
        // Пароли приложений Gmail, Mail.ru и Яндекса показываются группами через
        // пробел, сами пробелов не содержат.
        val secret = if (known != null) password.filterNot { it.isWhitespace() } else password.trim()
        val invalid = when {
            !MailProviders.isValidEmail(address) -> MailUiError.EMAIL
            !MailProviders.isValidHost(host) -> MailUiError.SERVER
            secret.isEmpty() || secret.any { it !in ' '..'~' } -> MailUiError.PASSWORD
            else -> null
        }
        if (invalid != null) {
            _mail.update { it.copy(error = invalid) }
            return
        }
        _mail.update { it.copy(checking = true, error = null) }
        viewModelScope.launch {
            val account = MailAccount(address, secret, host)
            when (val failure = mailInbox.verify(account)) {
                null -> {
                    withContext(Dispatchers.IO) { mailAccounts.save(account) }
                    _mail.value = MailUiState(connectedEmail = address)
                }
                else -> _mail.update { it.copy(checking = false, error = failure.toUiError()) }
            }
        }
    }

    fun disconnectMail() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { mailAccounts.clear() }
            _mail.value = MailUiState()
        }
    }

    fun clearMailError() = _mail.update { it.copy(error = null) }

    private fun MailException.Kind.toUiError(): MailUiError = when (this) {
        MailException.Kind.AUTH -> MailUiError.AUTH
        MailException.Kind.NETWORK -> MailUiError.NETWORK
        MailException.Kind.PROTOCOL -> MailUiError.PROTOCOL
    }
}
