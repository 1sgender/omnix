package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.agent.pc.AndroidPcView
import com.omnix.assistant.agent.pc.PcJob
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixSheetAction
import com.omnix.assistant.presentation.components.OmnixTextButton
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.state.ConfirmationRequest
import kotlinx.coroutines.delay

/** Раздел «Я → Компьютер». */
const val SECTION_COMPUTER = "computer"

private const val REFRESH_MS = 10_000L
private const val RESULT_PREVIEW = 600

@Composable
internal fun ComputerScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    viewModel: ComputerViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val job by viewModel.job.collectAsStateWithLifecycle()
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, state.device?.id) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.refresh()
                delay(REFRESH_MS)
            }
        }
    }

    SectionScaffold(stringResource(R.string.omnix_pc_title), modifier, onBack) {
        when {
            state.loading -> Unit
            state.device == null -> ConnectComputer(state, viewModel)
            else -> ConnectedComputer(state, job, viewModel)
        }
    }

    state.code?.let { code ->
        OmnixSheet(
            onDismiss = { viewModel.answerCode(false) },
            title = code.chunked(3).joinToString(" "),
            message = stringResource(R.string.omnix_pc_code_body)
        ) {
            OmnixPrimaryButton(stringResource(R.string.omnix_pc_code_same), { viewModel.answerCode(true) }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(OmnixTheme.spacing.sm))
            OmnixSecondaryButton(stringResource(R.string.omnix_pc_code_different), { viewModel.answerCode(false) }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun ConnectComputer(state: ComputerUiState, viewModel: ComputerViewModel) {
    val spacing = OmnixTheme.spacing
    Hint(stringResource(R.string.omnix_pc_intro))
    Spacer(Modifier.height(spacing.md))
    Text(
        text = stringResource(R.string.omnix_pc_steps),
        style = OmnixTheme.typography.body,
        color = OmnixTheme.colors.textPrimary
    )
    Spacer(Modifier.height(spacing.md))
    OmnixPrimaryButton(
        text = stringResource(if (state.searching) R.string.omnix_pc_searching else R.string.omnix_pc_search),
        onClick = viewModel::search,
        modifier = Modifier.fillMaxWidth(),
        enabled = !state.searching && !state.connecting
    )
    Message(state.message)
    if (state.found.isNotEmpty()) {
        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_pc_found))
        OmnixSettingsGroup {
            state.found.forEachIndexed { index, pc ->
                if (index > 0) OmnixGroupDivider()
                OmnixSettingRow(
                    title = pc.name.ifBlank { pc.host },
                    subtitle = pc.host,
                    enabled = !state.connecting,
                    inset = true,
                    chevron = true,
                    onClick = { viewModel.connect(pc) }
                )
            }
        }
    }
    if (state.askAddress) {
        Spacer(Modifier.height(spacing.sm))
        OmnixTextFieldRow(
            title = stringResource(R.string.omnix_pc_address),
            subtitle = stringResource(R.string.omnix_pc_address_body),
            value = state.address,
            onValueChange = viewModel::setAddress,
            placeholder = "192.168.1.5"
        )
        OmnixSecondaryButton(
            text = stringResource(R.string.omnix_pc_connect),
            onClick = viewModel::connectAddress,
            modifier = Modifier.fillMaxWidth(),
            enabled = state.address.isNotEmpty() && !state.connecting
        )
    }
}

@Composable
private fun ConnectedComputer(state: ComputerUiState, job: PcJob?, viewModel: ComputerViewModel) {
    val spacing = OmnixTheme.spacing
    var disconnecting by rememberSaveable { mutableStateOf(false) }
    OmnixSettingsGroup {
        OmnixSettingRow(
            title = state.device?.name.orEmpty().ifBlank { stringResource(R.string.omnix_pc_title) },
            subtitle = stringResource(
                when (state.online) {
                    null -> R.string.omnix_pc_checking
                    true -> R.string.omnix_pc_online
                    false -> R.string.omnix_pc_offline
                }
            ),
            inset = true,
            trailing = { OmnixTextButton(stringResource(R.string.omnix_pc_disconnect), { disconnecting = true }) }
        )
    }
    if (state.online == false) {
        Spacer(Modifier.height(spacing.sm))
        Hint(stringResource(R.string.omnix_pc_offline_hint))
    }
    Message(state.message)

    OmnixSettingsSectionHeader(text = "Claude Code")
    val info = state.claude
    when {
        info == null -> Hint(stringResource(R.string.omnix_pc_claude_intro))
        !info.available -> Hint(stringResource(R.string.omnix_pc_claude_missing))
        info.projects.isEmpty() -> Hint(stringResource(R.string.omnix_pc_claude_no_projects))
        else -> ClaudeSection(state, info.projects, job, viewModel)
    }

    OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_pc_examples_title))
    Hint(stringResource(R.string.omnix_pc_examples))

    if (disconnecting) {
        ConfirmationSheet(
            request = ConfirmationRequest(
                title = stringResource(R.string.omnix_pc_disconnect_title),
                detail = stringResource(R.string.omnix_pc_disconnect_body),
                confirmLabel = stringResource(R.string.omnix_pc_disconnect),
                cancelLabel = stringResource(R.string.omnix_cancel),
                voiceEnabled = false
            ),
            onConfirm = {
                disconnecting = false
                viewModel.disconnect()
            },
            onCancel = { disconnecting = false }
        )
    }
}

@Composable
private fun ClaudeSection(state: ComputerUiState, projects: List<String>, job: PcJob?, viewModel: ComputerViewModel) {
    val spacing = OmnixTheme.spacing
    val context = LocalContext.current
    var prompt by rememberSaveable { mutableStateOf("") }
    var choosing by rememberSaveable { mutableStateOf(false) }
    val project = state.project?.takeIf { it in projects } ?: projects.first()

    OmnixSettingsGroup {
        OmnixSettingRow(
            title = stringResource(R.string.omnix_pc_project),
            value = project,
            inset = true,
            chevron = true,
            onClick = { choosing = true }
        )
    }
    if (job != null) {
        Spacer(Modifier.height(spacing.sm))
        val running = job.state == PcJob.State.RUNNING
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = job.prompt,
                subtitle = when {
                    running -> AndroidPcView.stepLabel(context, job.step)
                    job.needsLogin -> stringResource(R.string.omnix_pc_claude_login)
                    else -> job.text.take(RESULT_PREVIEW).ifBlank { null }
                },
                inset = true,
                trailing = if (running) {
                    { OmnixTextButton(stringResource(R.string.omnix_chat_stop), viewModel::stop) }
                } else {
                    null
                }
            )
        }
    }
    if (job?.state != PcJob.State.RUNNING) {
        OmnixTextFieldRow(
            title = stringResource(R.string.omnix_pc_claude_task),
            subtitle = stringResource(R.string.omnix_pc_claude_task_body),
            value = prompt,
            onValueChange = { prompt = it },
            singleLine = false
        )
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_pc_claude_send),
            onClick = {
                if (state.project != project) viewModel.chooseProject(project)
                viewModel.send(prompt) { prompt = "" }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = prompt.isNotBlank() && !state.sending && state.online == true
        )
    }

    if (choosing) {
        OmnixSheet(onDismiss = { choosing = false }, title = stringResource(R.string.omnix_pc_project)) {
            projects.forEach { name ->
                OmnixSheetAction(
                    text = name,
                    muted = name != project,
                    onClick = {
                        viewModel.chooseProject(name)
                        choosing = false
                    }
                )
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text = text, style = OmnixTheme.typography.caption, color = OmnixTheme.colors.textSecondary)
}

@Composable
private fun Message(message: Int?) {
    if (message == null) return
    Spacer(Modifier.height(OmnixTheme.spacing.sm))
    Text(
        text = stringResource(message),
        style = OmnixTheme.typography.body,
        color = OmnixTheme.colors.textPrimary,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    )
}
