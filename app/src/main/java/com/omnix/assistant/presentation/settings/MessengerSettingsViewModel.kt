package com.omnix.assistant.presentation.settings

import androidx.lifecycle.ViewModel
import com.omnix.assistant.agent.messages.MessengerSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** Голос → Сообщения: «читать новые сообщения вслух» в наушниках. */
@HiltViewModel
class MessengerSettingsViewModel @Inject constructor(
    private val settings: MessengerSettings
) : ViewModel() {
    val announce: StateFlow<Boolean> = settings.announceFlow

    fun setAnnounce(enabled: Boolean) = settings.setAnnounce(enabled)
}
