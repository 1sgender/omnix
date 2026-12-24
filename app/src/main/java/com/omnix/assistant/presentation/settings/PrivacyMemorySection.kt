package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.omnix.assistant.R
import com.omnix.assistant.agent.memory.v2.MemoryPreferences
import com.omnix.assistant.agent.memory.v2.recall.HiddenMemory
import com.omnix.assistant.agent.memory.v2.recall.HiddenRequest
import com.omnix.assistant.agent.memory.v2.store.MemorySettingsStore
import com.omnix.assistant.presentation.components.OmnixMemoryLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * То, что про память должен мочь каждый: раздел «Память» открыт только админу, а вернуть скрытое
 * и запретить отправку личного — право самого человека.
 */
@HiltViewModel
class PrivacyMemoryViewModel @Inject constructor(
    private val settings: MemorySettingsStore,
    private val memory: HiddenMemory
) : ViewModel() {
    val preferences: StateFlow<MemoryPreferences> = settings.state
    private val _hidden = MutableStateFlow<List<HiddenRequest>>(emptyList())
    val hidden: StateFlow<List<HiddenRequest>> = _hidden.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) { memory.load().spans.collect { _hidden.value = memory.requests() } }
    }

    fun setCloudPersonal(allowed: Boolean) = settings.setCloudPersonal(allowed)

    fun restore(requestTurnId: Long) {
        viewModelScope.launch(Dispatchers.IO) { memory.restore(requestTurnId) }
    }
}

@Composable
fun PrivacyMemorySection(viewModel: PrivacyMemoryViewModel = hiltViewModel()) {
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val hidden by viewModel.hidden.collectAsStateWithLifecycle()
    Spacer(Modifier.height(OmnixTheme.spacing.md))
    OmnixSettingsGroup {
        OmnixToggleRow(
            title = stringResource(R.string.omnix_mem2_cloud),
            subtitle = stringResource(R.string.omnix_mem2_cloud_body),
            icon = OmnixMemoryLineIcon,
            checked = preferences.cloudPersonal,
            onCheckedChange = viewModel::setCloudPersonal
        )
    }
    if (hidden.isNotEmpty()) HiddenSection(hidden, viewModel::restore)
}
