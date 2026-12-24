package com.omnix.assistant.presentation.settings

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.R
import com.omnix.assistant.agent.pc.FoundPc
import com.omnix.assistant.agent.pc.PcClaude
import com.omnix.assistant.agent.pc.PcClaudeInfo
import com.omnix.assistant.agent.pc.PcDevice
import com.omnix.assistant.agent.pc.PcJob
import com.omnix.assistant.agent.pc.PcLink
import com.omnix.assistant.agent.pc.PcNetwork
import com.omnix.assistant.agent.pc.PcPairResult
import com.omnix.assistant.agent.pc.PcReply
import com.omnix.assistant.agent.pc.PcStore
import com.omnix.assistant.domain.chat.ChatConversationStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class ComputerUiState(
    val loading: Boolean = true,
    val device: PcDevice? = null,
    /** null — ещё проверяем. */
    val online: Boolean? = null,
    val searching: Boolean = false,
    val found: List<FoundPc> = emptyList(),
    val address: String = "",
    /** Адрес вводят руками, только когда поиск не помог. */
    val askAddress: Boolean = false,
    val connecting: Boolean = false,
    /** Код для сверки; после «совпадает» ждём ответа на компьютере. */
    val code: String? = null,
    @StringRes val message: Int? = null,
    val claude: PcClaudeInfo? = null,
    val project: String? = null,
    val sending: Boolean = false
)

/** «Я → Компьютер»: подключение компьютера и задания для Claude Code на нём. */
@HiltViewModel
class ComputerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val link: PcLink,
    private val claude: PcClaude,
    private val store: PcStore,
    private val conversations: ChatConversationStore
) : ViewModel() {

    private val _state = MutableStateFlow(ComputerUiState())
    val state: StateFlow<ComputerUiState> = _state.asStateFlow()
    val job: StateFlow<PcJob?> = claude.job
    private var answer: CompletableDeferred<Boolean>? = null

    init {
        viewModelScope.launch {
            val device = link.device()
            val project = withContext(Dispatchers.IO) { store.project }
            _state.update { it.copy(loading = false, device = device, project = project) }
        }
    }

    /** Связь с компьютером и работа Claude Code; экран зовёт, пока открыт. */
    suspend fun refresh() {
        if (_state.value.device == null) return
        when (val reply = claude.info()) {
            is PcReply.Ok -> {
                _state.update { it.copy(online = true, claude = PcClaudeInfo.from(reply.data)) }
                claude.resume(conversations.currentId.value)
            }
            PcReply.Forgotten -> _state.update { it.copy(online = false, message = R.string.omnix_pc_forgotten) }
            else -> _state.update { it.copy(online = false) }
        }
    }

    fun search() {
        if (_state.value.searching) return
        _state.update { it.copy(searching = true, message = null, found = emptyList()) }
        viewModelScope.launch {
            val found = link.find()
            _state.update {
                it.copy(
                    searching = false,
                    found = found,
                    askAddress = it.askAddress || found.isEmpty(),
                    message = if (found.isEmpty()) R.string.omnix_pc_not_found else null
                )
            }
        }
    }

    fun setAddress(text: String) = _state.update { it.copy(address = text.trim(), message = null) }

    fun connectAddress() {
        val host = _state.value.address
        if (PcNetwork.isHomeAddress(host)) connect(host, PcNetwork.PORT) else _state.update { it.copy(message = R.string.omnix_pc_bad_address) }
    }

    fun connect(pc: FoundPc) = connect(pc.host, pc.port)

    private fun connect(host: String, port: Int) {
        if (_state.value.connecting) return
        _state.update { it.copy(connecting = true, message = null) }
        viewModelScope.launch {
            val result = link.pair(host, port, phoneName()) { code ->
                val decision = CompletableDeferred<Boolean>()
                answer = decision
                _state.update { it.copy(code = code) }
                decision.await()
            }
            answer = null
            _state.update {
                it.copy(
                    connecting = false,
                    code = null,
                    device = (result as? PcPairResult.Done)?.device ?: it.device,
                    online = if (result is PcPairResult.Done) true else it.online,
                    message = when (result) {
                        is PcPairResult.Done, PcPairResult.Cancelled -> null
                        PcPairResult.NotWaiting -> R.string.omnix_pc_not_waiting
                        PcPairResult.Unreachable -> R.string.omnix_pc_unreachable
                        PcPairResult.Failed -> R.string.omnix_pc_pair_failed
                    }
                )
            }
            if (result is PcPairResult.Done) refresh()
        }
    }

    fun answerCode(same: Boolean) {
        _state.update { it.copy(code = null, message = if (same) R.string.omnix_pc_confirm_there else null) }
        answer?.complete(same)
    }

    fun disconnect() {
        viewModelScope.launch {
            link.forget()
            _state.update { ComputerUiState(loading = false) }
        }
    }

    fun chooseProject(name: String) {
        _state.update { it.copy(project = name) }
        viewModelScope.launch(Dispatchers.IO) { store.project = name }
    }

    /** [onSent] — задание принято: поле можно очистить. */
    fun send(prompt: String, onSent: () -> Unit) {
        if (prompt.isBlank() || _state.value.sending) return
        _state.update { it.copy(sending = true, message = null) }
        viewModelScope.launch {
            val reply = claude.start(prompt.trim(), _state.value.project, fresh = false, conversationId = conversations.currentId.value)
            if (reply is PcReply.Ok) onSent()
            _state.update { it.copy(sending = false, message = problem(reply)) }
        }
    }

    fun stop() {
        viewModelScope.launch {
            val reply = claude.stop()
            _state.update { it.copy(message = problem(reply)) }
        }
    }

    @StringRes
    private fun problem(reply: PcReply): Int? = when (reply) {
        is PcReply.Ok -> null
        PcReply.Forgotten -> R.string.omnix_pc_forgotten
        PcReply.NotPaired, PcReply.Unreachable -> R.string.omnix_pc_unreachable
        is PcReply.Refused -> when (reply.code) {
            "BUSY" -> R.string.omnix_pc_claude_busy
            "NO_CLAUDE" -> R.string.omnix_pc_claude_missing
            "NO_PROJECT" -> R.string.omnix_pc_claude_no_projects
            "NOT_RUNNING" -> null
            else -> R.string.omnix_pc_refused
        }
    }

    private fun phoneName(): String =
        // Имя вроде «.» на компьютере ничего не скажет: тогда называем модель.
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { name -> name.any(Char::isLetterOrDigit) }
            ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
}
