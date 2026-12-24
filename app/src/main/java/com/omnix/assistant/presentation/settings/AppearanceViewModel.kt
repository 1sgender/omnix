package com.omnix.assistant.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.data.preferences.OmnixExperienceStore
import com.omnix.assistant.presentation.design.OmnixAppearance
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Presentation preferences that shape the app itself (§29, §47).
 *
 * These are read at the very top of the tree — above the theme — because
 * appearance must apply to every screen at once, not to whichever screen
 * happens to observe it. Своей настройки «Меньше движения» нет: она незаметно
 * замораживала логотип и «Думаю» (решение владельца 22.12), движение убирает
 * только системная настройка телефона.
 */
data class AppearanceUiState(
    val appearance: OmnixAppearance = OmnixAppearance.System,
    val nightDimming: Boolean = false,
    val haptics: Boolean = true,
    /**
     * True once the stored values have actually been read. Until then the
     * app must not commit to a theme, or a dark-mode user would see one
     * light frame on every cold start.
     */
    val loaded: Boolean = false
)

@HiltViewModel
class AppearanceViewModel @Inject constructor(
    private val store: OmnixExperienceStore
) : ViewModel() {

    private val presentation = combine(
        store.appearance,
        store.nightDimming,
        store.haptics
    ) { appearance, nightDimming, haptics ->
        AppearanceUiState(
            haptics = haptics,
            appearance = appearanceOf(appearance),
            nightDimming = nightDimming,
            loaded = true
        )
    }

    val uiState: StateFlow<AppearanceUiState> = presentation.stateIn(
        scope = viewModelScope,
        // Kept alive across configuration changes so rotating the device
        // does not momentarily drop back to the default theme.
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppearanceUiState()
    )

    fun setAppearance(value: OmnixAppearance) {
        viewModelScope.launch { store.setAppearance(value.name) }
    }

    fun setNightDimming(enabled: Boolean) {
        viewModelScope.launch { store.setNightDimming(enabled) }
    }

    fun setHaptics(enabled: Boolean) {
        viewModelScope.launch { store.setHaptics(enabled) }
    }

    private companion object {
        /** Tolerates an unknown stored value rather than crashing on it. */
        fun appearanceOf(stored: String): OmnixAppearance =
            OmnixAppearance.entries.firstOrNull { it.name == stored }
                ?: OmnixAppearance.Dark
    }
}
