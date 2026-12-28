package com.omnix.assistant.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.core.network.road.Road
import com.omnix.assistant.core.network.road.RoadWay
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

enum class RoadStatus { CHECKING, DIRECT, THROUGH, CLOSED }

data class RoadUiState(
    val status: RoadStatus = RoadStatus.CHECKING,
    /** Ссылка VPN есть: своя или встроенная. */
    val hasLink: Boolean = false,
    val ownLink: Boolean = false,
    /** Без библиотеки VPN (в сборке без неё) ссылку вставлять незачем. */
    val canUseLinks: Boolean = false,
    val enteringLink: Boolean = false,
    val badLink: Boolean = false
)

/** «Я → Связь»: как OMNIX сейчас добирается до своего сервера. */
@HiltViewModel
class RoadViewModel @Inject constructor(private val road: Road) : ViewModel() {

    private val _state = MutableStateFlow(RoadUiState())
    val state: StateFlow<RoadUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            // Прежнее «не отвечает» могло устареть: на открытом экране проверяем заново.
            if (road.way.value == RoadWay.Closed || road.way.value == null) withContext(Dispatchers.IO) { road.look() }
            road.way.collect { way ->
                _state.update { it.copy(status = status(way)) }
                readLink()
            }
        }
    }

    fun checkAgain() = change { road.look() }

    fun enterLink() = _state.update { it.copy(enteringLink = true, badLink = false) }

    fun closeLink() = _state.update { it.copy(enteringLink = false, badLink = false) }

    fun saveLink(text: String) = change {
        val accepted = road.use(text)
        _state.update { it.copy(enteringLink = !accepted, badLink = !accepted) }
    }

    fun forgetLink() = change {
        road.forgetLink()
        _state.update { it.copy(enteringLink = false) }
    }

    private fun change(action: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { action() }
            readLink()
        }
    }

    private suspend fun readLink() = withContext(Dispatchers.IO) {
        val hasLink = road.helps
        val ownLink = road.ownLink
        val canUseLinks = road.canUseLinks
        _state.update { it.copy(hasLink = hasLink, ownLink = ownLink, canUseLinks = canUseLinks) }
    }

    private fun status(way: RoadWay?): RoadStatus = when (way) {
        null -> RoadStatus.CHECKING
        RoadWay.Direct -> RoadStatus.DIRECT
        is RoadWay.Through -> RoadStatus.THROUGH
        RoadWay.Closed -> RoadStatus.CLOSED
    }
}
