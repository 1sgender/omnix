package com.omnix.assistant.presentation.settings

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.R
import com.omnix.assistant.agent.pc.PcNetwork
import com.omnix.assistant.agent.station.ConnectedStation
import com.omnix.assistant.agent.station.FoundStation
import com.omnix.assistant.agent.station.StationAnswer
import com.omnix.assistant.agent.station.StationApi
import com.omnix.assistant.agent.station.StationFinder
import com.omnix.assistant.agent.station.StationOutcome
import com.omnix.assistant.agent.station.StationProblem
import com.omnix.assistant.agent.station.StationSetup
import com.omnix.assistant.agent.station.StationStep
import com.omnix.assistant.agent.station.StationStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** [detail] — причина словами самой колонки. */
data class StationMessage(@StringRes val text: Int, val detail: String = "")

/** Что колонка просит у человека посреди настройки. */
enum class StationQuestion { PASSWORD, WRONG_PASSWORD, VPN, OTHER_VPN }

data class StationUiState(
    val loading: Boolean = true,
    val stations: List<ConnectedStation> = emptyList(),
    /** Пароли от настроек колонок, которые знает этот телефон. */
    val passwords: Map<String, String> = emptyMap(),
    /** Список колонок не пришёл: есть ли они, неизвестно. */
    val unknown: Boolean = false,
    /** Показать шаги, хотя колонка уже есть: подключают ещё одну. */
    val adding: Boolean = false,
    val searching: Boolean = false,
    val found: List<FoundStation> = emptyList(),
    val address: String = "",
    /** Адрес вводят руками, только когда поиск не помог. */
    val askAddress: Boolean = false,
    /** Идёт настройка: что телефон делает сейчас. */
    val step: StationStep? = null,
    val question: StationQuestion? = null,
    /** Настройка не удалась — её можно повторить. */
    val failed: Boolean = false,
    val message: StationMessage? = null
)

/** «Я → Колонка»: Яндекс Станция отвечает голосом OMNIX. */
@HiltViewModel
class StationViewModel @Inject constructor(
    private val api: StationApi,
    private val finder: StationFinder,
    private val setup: StationSetup,
    private val store: StationStore
) : ViewModel() {

    private val _state = MutableStateFlow(StationUiState())
    val state: StateFlow<StationUiState> = _state.asStateFlow()

    private var target: FoundStation? = null
    private var vpn: String? = null

    init {
        viewModelScope.launch {
            when (val answer = api.list()) {
                is StationAnswer.Ok -> show(answer.value) { it.copy(loading = false) }
                is StationAnswer.Refused -> _state.update { it.copy(loading = false, unknown = true, message = StationMessage(text(answer.problem))) }
            }
        }
    }

    fun add() = _state.update { it.copy(adding = true, message = null) }

    fun search() {
        if (_state.value.searching || _state.value.step != null) return
        _state.update { it.copy(searching = true, failed = false, message = null, found = emptyList()) }
        viewModelScope.launch {
            val found = finder.find()
            _state.update {
                it.copy(
                    searching = false,
                    found = found,
                    askAddress = it.askAddress || found.isEmpty(),
                    message = if (found.isEmpty()) StationMessage(R.string.omnix_station_not_found) else null
                )
            }
        }
    }

    fun setAddress(text: String) = _state.update { it.copy(address = text.trim(), message = null) }

    fun connectAddress() {
        val host = _state.value.address
        if (!PcNetwork.isHomeAddress(host)) {
            _state.update { it.copy(message = StationMessage(R.string.omnix_pc_bad_address)) }
            return
        }
        if (_state.value.searching) return
        _state.update { it.copy(searching = true, message = null) }
        viewModelScope.launch {
            val station = finder.at(host)
            _state.update { it.copy(searching = false, message = if (station == null) StationMessage(R.string.omnix_station_no_answer) else null) }
            station?.let(::connect)
        }
    }

    fun connect(station: FoundStation) {
        target = station
        vpn = null
        run()
    }

    fun retry() = run()

    /** Ответ на [StationUiState.question]: пароль или ссылка VPN. */
    fun answer(text: String) {
        val question = _state.value.question ?: return
        when (question) {
            StationQuestion.PASSWORD, StationQuestion.WRONG_PASSWORD -> run(password = text)
            StationQuestion.VPN, StationQuestion.OTHER_VPN -> {
                vpn = text
                run()
            }
        }
    }

    fun dismissQuestion() = _state.update { it.copy(question = null, failed = true) }

    private fun run(password: String? = null) {
        val station = target ?: return
        if (_state.value.step != null) return
        _state.update { it.copy(step = StationStep.SIGN_IN, question = null, failed = false, message = null) }
        viewModelScope.launch {
            val outcome = setup.run(station, password, vpn) { step -> _state.update { it.copy(step = step) } }
            val done = outcome is StationOutcome.Done
            val stations = if (done) (api.list() as? StationAnswer.Ok)?.value else null
            show(stations ?: _state.value.stations) {
                it.copy(
                    step = null,
                    adding = it.adding && !done,
                    found = if (done) emptyList() else it.found,
                    failed = !done,
                    question = question(outcome),
                    message = message(outcome)
                )
            }
        }
    }

    private suspend fun show(stations: List<ConnectedStation>, change: (StationUiState) -> StationUiState) {
        val passwords = withContext(Dispatchers.IO) {
            stations.mapNotNull { station -> store.password(station.id)?.let { station.id to it } }.toMap()
        }
        _state.update { change(it.copy(stations = stations, passwords = passwords, unknown = false)) }
    }

    fun remove(station: ConnectedStation) {
        viewModelScope.launch {
            when (val answer = api.remove(station.id)) {
                is StationAnswer.Ok -> {
                    withContext(Dispatchers.IO) { store.forget(station.id) }
                    show(answer.value) { it.copy(message = null) }
                }
                is StationAnswer.Refused -> _state.update { it.copy(message = StationMessage(text(answer.problem))) }
            }
        }
    }

    private fun question(outcome: StationOutcome): StationQuestion? = when (outcome) {
        is StationOutcome.NeedsPassword -> if (outcome.wrong) StationQuestion.WRONG_PASSWORD else StationQuestion.PASSWORD
        StationOutcome.NeedsVpn -> if (vpn == null) StationQuestion.VPN else StationQuestion.OTHER_VPN
        StationOutcome.VpnRefused -> StationQuestion.OTHER_VPN
        else -> null
    }

    private fun message(outcome: StationOutcome): StationMessage? = when (outcome) {
        is StationOutcome.Done -> if (outcome.spoke) null else StationMessage(R.string.omnix_station_silent)
        is StationOutcome.NeedsPassword -> StationMessage(R.string.omnix_station_password_needed)
        StationOutcome.NeedsRestart -> StationMessage(R.string.omnix_station_restart)
        StationOutcome.TooManyTries -> StationMessage(R.string.omnix_station_too_many_tries)
        StationOutcome.NeedsVpn, StationOutcome.VpnRefused -> StationMessage(R.string.omnix_station_vpn_needed)
        StationOutcome.NoDownload -> StationMessage(R.string.omnix_station_no_download)
        is StationOutcome.Refused -> StationMessage(text(outcome.problem))
        StationOutcome.Lost -> StationMessage(R.string.omnix_station_lost)
        is StationOutcome.Failed ->
            if (outcome.reason.isBlank()) StationMessage(R.string.omnix_station_failed) else StationMessage(R.string.omnix_station_failed_because, outcome.reason)
    }

    @StringRes
    private fun text(problem: StationProblem): Int = when (problem) {
        StationProblem.NO_CONNECTION -> R.string.omnix_station_no_internet
        StationProblem.NOT_ACTIVATED -> R.string.omnix_station_not_activated
        StationProblem.NO_PLAN -> R.string.omnix_station_no_plan
        StationProblem.TOO_MANY -> R.string.omnix_station_too_many
        StationProblem.SERVER -> R.string.omnix_station_server
    }
}
