package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.agent.pc.AndroidPcView
import com.omnix.assistant.agent.pc.PcJob
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixCheckLineIcon
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixComputerLineIcon
import com.omnix.assistant.presentation.components.OmnixFolderLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixSheetAction
import com.omnix.assistant.presentation.components.OmnixSparkLineIcon
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixStep
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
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
    OmnixStatusCard(
        icon = OmnixComputerLineIcon,
        title = stringResource(R.string.omnix_pc_not_connected),
        body = stringResource(R.string.omnix_pc_intro)
    )
    Spacer(Modifier.height(OmnixTheme.spacing.md))
    OmnixSettingsGroup {
        OmnixStep(number = 1, title = stringResource(R.string.omnix_pc_step_start))
        OmnixStep(number = 2, title = stringResource(R.string.omnix_pc_step_wifi))
        OmnixStep(number = 3, title = stringResource(R.string.omnix_pc_step_find)) {
            OmnixPrimaryButton(
                text = stringResource(if (state.searching) R.string.omnix_pc_searching else R.string.omnix_pc_search),
                onClick = viewModel::search,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = OmnixTheme.spacing.xs),
                enabled = !state.searching && !state.connecting
            )
        }
    }
    Message(state.message)
    if (state.found.isNotEmpty()) {
        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_pc_found))
        OmnixSettingsGroup {
            state.found.forEachIndexed { index, pc ->
                if (index > 0) OmnixGroupDivider(afterIcon = true)
                OmnixSettingRow(
                    title = pc.name.ifBlank { pc.host },
                    subtitle = pc.host,
                    icon = OmnixComputerLineIcon,
                    enabled = !state.connecting,
                    action = stringResource(R.string.omnix_pc_connect),
                    onClick = { viewModel.connect(pc) }
                )
            }
        }
    }
    if (state.askAddress) {
        Spacer(Modifier.height(OmnixTheme.spacing.md))
        OmnixSettingsGroup {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = OmnixTheme.spacing.sm),
                    enabled = state.address.isNotEmpty() && !state.connecting
                )
            }
        }
    }
}

@Composable
private fun ConnectedComputer(state: ComputerUiState, job: PcJob?, viewModel: ComputerViewModel) {
    var disconnecting by rememberSaveable { mutableStateOf(false) }
    OmnixStatusCard(
        icon = OmnixComputerLineIcon,
        title = state.device?.name.orEmpty().ifBlank { stringResource(R.string.omnix_pc_title) },
        body = when (state.online) {
            null -> stringResource(R.string.omnix_pc_checking)
            true -> stringResource(R.string.omnix_pc_online)
            false -> stringResource(R.string.omnix_pc_offline) + ". " + stringResource(R.string.omnix_pc_offline_hint)
        },
        tone = when (state.online) {
            null -> OmnixTone.WAITING
            true -> OmnixTone.READY
            false -> OmnixTone.PROBLEM
        }
    )
    Message(state.message)

    OmnixSettingsSectionHeader(text = "Claude Code")
    val info = state.claude
    when {
        info == null -> OmnixHint(stringResource(R.string.omnix_pc_claude_intro))
        !info.available -> OmnixHint(stringResource(R.string.omnix_pc_claude_missing))
        info.projects.isEmpty() -> OmnixHint(stringResource(R.string.omnix_pc_claude_no_projects))
        else -> ClaudeSection(state, info.projects, job, viewModel)
    }

    OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_pc_examples_title))
    OmnixSettingsGroup {
        stringResource(R.string.omnix_pc_examples).lines().forEachIndexed { index, phrase ->
            if (index > 0) OmnixGroupDivider(afterIcon = true)
            OmnixSettingRow(title = phrase, icon = OmnixVoiceLineIcon)
        }
    }

    Spacer(Modifier.height(OmnixTheme.spacing.xl))
    OmnixSettingsGroup {
        OmnixSettingRow(
            title = stringResource(R.string.omnix_pc_disconnect),
            icon = OmnixCloseLineIcon,
            titleColor = OmnixTheme.colors.stateError,
            onClick = { disconnecting = true }
        )
    }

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
    var prompt by rememberSaveable { mutableStateOf("") }
    var choosing by rememberSaveable { mutableStateOf(false) }
    val project = state.project?.takeIf { it in projects } ?: projects.first()

    job?.let {
        ClaudeJobCard(it, onStop = viewModel::stop)
        Spacer(Modifier.height(OmnixTheme.spacing.md))
    }
    OmnixSettingsGroup {
        OmnixSettingRow(
            title = stringResource(R.string.omnix_pc_project),
            value = project,
            icon = OmnixFolderLineIcon,
            chevron = true,
            onClick = { choosing = true }
        )
        if (job?.state != PcJob.State.RUNNING) {
            OmnixGroupDivider()
            Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = OmnixTheme.spacing.sm),
                    enabled = prompt.isNotBlank() && !state.sending && state.online == true
                )
            }
        }
    }

    if (choosing) {
        OmnixSheet(onDismiss = { choosing = false }, title = stringResource(R.string.omnix_pc_project)) {
            projects.forEach { name ->
                OmnixSheetAction(
                    text = name,
                    icon = if (name == project) OmnixCheckLineIcon else OmnixFolderLineIcon,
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

/** Задание Claude Code: что просили, что он делает сейчас или чем закончил. */
@Composable
private fun ClaudeJobCard(job: PcJob, onStop: () -> Unit) {
    val context = LocalContext.current
    val running = job.state == PcJob.State.RUNNING
    OmnixStatusCard(
        icon = OmnixSparkLineIcon,
        title = job.prompt,
        body = when {
            running -> AndroidPcView.stepLabel(context, job.step)
            job.needsLogin -> stringResource(R.string.omnix_pc_claude_login)
            else -> job.text.take(RESULT_PREVIEW).ifBlank { null }
        },
        tone = if (job.needsLogin) OmnixTone.PROBLEM else OmnixTone.WAITING,
        actions = if (running) {
            { OmnixSecondaryButton(stringResource(R.string.omnix_chat_stop), onStop, Modifier.fillMaxWidth()) }
        } else {
            null
        }
    )
}

@Composable
private fun Message(message: Int?) {
    if (message == null) return
    OmnixHint(
        text = stringResource(message),
        color = OmnixTheme.colors.textPrimary,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    )
}
