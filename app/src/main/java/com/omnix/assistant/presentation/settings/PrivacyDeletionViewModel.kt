package com.omnix.assistant.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.core.admin.AdminModelStore
import com.omnix.assistant.core.privacy.DeletionApprovals
import com.omnix.assistant.core.privacy.DeletionKind
import com.omnix.assistant.core.privacy.DeletionState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Что показать под строкой удаления. */
enum class DeletionRowStatus { READY, NEEDS_ADMIN, SENDING, NOT_SENT, FAILED, WAITING, REJECTED, DONE }

data class PrivacyDeletionUiState(
    val isAdmin: Boolean = false,
    val rows: Map<DeletionKind, DeletionRowStatus> = emptyMap()
)

/**
 * Удаление памяти и истории в «Приватности»: админ стирает сразу, остальные отправляют
 * запрос, а данные исчезают после разрешения админа ([DeletionApprovals]).
 */
@HiltViewModel
class PrivacyDeletionViewModel @Inject constructor(
    private val approvals: DeletionApprovals,
    admin: AdminModelStore
) : ViewModel() {
    /** Только то, что видно сейчас на экране: отправка, неудача, удаление админом. */
    private val transient = MutableStateFlow<Map<DeletionKind, DeletionRowStatus>>(emptyMap())
    private val isAdmin = admin.state

    val ui: StateFlow<PrivacyDeletionUiState> =
        combine(approvals.states, transient, isAdmin) { saved, now, adminState ->
            PrivacyDeletionUiState(
                isAdmin = adminState.isAdmin,
                rows = DeletionKind.entries.associateWith { kind ->
                    now[kind] ?: rowStatus(saved[kind] ?: DeletionState.NONE, adminState.isAdmin)
                }
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, PrivacyDeletionUiState())

    init {
        viewModelScope.launch { approvals.sync() }
    }

    /** Человек подтвердил удаление на экране. */
    fun delete(kind: DeletionKind) {
        if (transient.value[kind] == DeletionRowStatus.SENDING) return
        show(kind, DeletionRowStatus.SENDING)
        viewModelScope.launch {
            if (isAdmin.value.isAdmin) {
                show(kind, if (approvals.eraseNow(kind)) DeletionRowStatus.DONE else DeletionRowStatus.FAILED)
            } else {
                show(kind, if (approvals.request(kind)) null else DeletionRowStatus.NOT_SENT)
            }
        }
    }

    fun cancel(kind: DeletionKind) {
        viewModelScope.launch { approvals.cancel(kind) }
    }

    private fun show(kind: DeletionKind, status: DeletionRowStatus?) {
        transient.update { if (status == null) it - kind else it + (kind to status) }
    }
}

internal fun rowStatus(state: DeletionState, isAdmin: Boolean): DeletionRowStatus = when (state) {
    DeletionState.WAITING -> DeletionRowStatus.WAITING
    DeletionState.REJECTED -> DeletionRowStatus.REJECTED
    DeletionState.DONE -> DeletionRowStatus.DONE
    DeletionState.NONE -> if (isAdmin) DeletionRowStatus.READY else DeletionRowStatus.NEEDS_ADMIN
}
