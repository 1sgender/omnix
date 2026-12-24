package com.omnix.assistant.presentation.settings

import android.content.Intent
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import com.omnix.assistant.R
import com.omnix.assistant.agent.metrics.VoiceLatencyMetrics
import com.omnix.assistant.presentation.components.OmnixAccessibilityLineIcon
import com.omnix.assistant.presentation.components.OmnixBatteryLineIcon
import com.omnix.assistant.presentation.components.OmnixBluetoothLineIcon
import com.omnix.assistant.presentation.components.OmnixCloudLineIcon
import com.omnix.assistant.presentation.components.OmnixDetails
import com.omnix.assistant.presentation.components.OmnixGlobeLineIcon
import com.omnix.assistant.presentation.components.OmnixHeadphonesLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixInfoLineIcon
import com.omnix.assistant.presentation.components.OmnixKeyLineIcon
import com.omnix.assistant.presentation.components.OmnixLockLineIcon
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixSpeedLineIcon
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.OmnixVoiceLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.diagnostics.DiagnosticCheckId
import com.omnix.assistant.presentation.diagnostics.DiagnosticResult
import com.omnix.assistant.presentation.diagnostics.DiagnosticStatus
import com.omnix.assistant.presentation.diagnostics.DiagnosticsViewModel
import com.omnix.assistant.presentation.diagnostics.formatPercentCount
import com.omnix.assistant.presentation.diagnostics.formatPercentiles

/**
 * OMNIX DIAGNOSTICS (§21 ТЗ): экран самопроверки.
 *
 * 12 строк — каждая с РЕАЛЬНЫМ статусом от [DiagnosticsViewModel]
 * (ok/fail/warning, N/A — когда проверить нельзя). RUN FULL TEST гоняет
 * все проверки последовательно с прогрессом, EXPORT REPORT отдаёт
 * текстовый отчёт через ACTION_SEND.
 */
@Composable
fun DiagnosticsScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    viewModel: DiagnosticsViewModel = hiltViewModel()
) {
    val rows by viewModel.rows.collectAsState()
    val running by viewModel.running.collectAsState()
    val completed by viewModel.completed.collectAsState()
    val context = LocalContext.current
    val spacing = OmnixTheme.spacing

    SectionScaffold(stringResource(R.string.omnix_diagnostics_title), modifier, onBack) {
        val problems = rows.count { it.status == DiagnosticStatus.FAIL || it.status == DiagnosticStatus.WARNING }
        val checked = rows.none { it.status == DiagnosticStatus.PENDING }
        OmnixStatusCard(
            icon = OmnixSpeedLineIcon,
            title = when {
                running -> stringResource(R.string.omnix_diagnostics_running, completed, viewModel.total)
                !checked -> stringResource(R.string.omnix_diagnostics_idle)
                problems == 0 -> stringResource(R.string.omnix_diagnostics_all_good)
                else -> stringResource(R.string.omnix_diagnostics_problems, problems)
            },
            body = if (running || checked) null else stringResource(R.string.omnix_diagnostics_intro),
            tone = when {
                running || !checked -> OmnixTone.WAITING
                problems == 0 -> OmnixTone.READY
                else -> OmnixTone.PROBLEM
            },
            progress = if (running) completed.toFloat() / viewModel.total.coerceAtLeast(1) else null
        ) {
            OmnixPrimaryButton(
                text = stringResource(R.string.omnix_diagnostics_run),
                onClick = viewModel::runFullTest,
                enabled = !running,
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(Modifier.height(spacing.md))
        OmnixSettingsGroup {
            rows.forEachIndexed { index, result ->
                if (index > 0) OmnixGroupDivider(afterIcon = true)
                DiagnosticRow(result = result)
            }
        }
        val details = rows.filter { it.detail.isNotEmpty() }
        if (details.isNotEmpty()) {
            Spacer(Modifier.height(spacing.md))
            OmnixDetails(title = stringResource(R.string.omnix_diagnostics_details), icon = OmnixInfoLineIcon) {
                details.forEach { OmnixHint(stringResource(titleFor(it.id)) + ": " + it.detail) }
            }
        }

        // Dev-секция метрик (блок 8 плана пересборки фронта 2026-09-26):
        // скрыта по умолчанию, открывается long-press'ом строки версии в
        // About и живёт до перезапуска приложения. Потребительский интерфейс
        // dev-цифр не видит.
        val devMetricsVisible by viewModel.devMetricsVisible.collectAsState()
        LaunchedEffect(devMetricsVisible) {
            if (devMetricsVisible) viewModel.refreshDevMetrics()
        }
        if (devMetricsVisible) {
            val router by viewModel.routerSnapshot.collectAsState()
            val latency by viewModel.aiLatency.collectAsState()
            OmnixSettingsSectionHeader(
                text = stringResource(R.string.omnix_diagnostics_dev_metrics)
            )
            OmnixSettingsGroup {
                router?.let { snap ->
                    OmnixSettingRow(
                        title = stringResource(R.string.omnix_metrics_local_execution),
                        value = formatPercentCount(snap.localExecutionPercent, snap.localExecuted)
                    )
                    OmnixGroupDivider()
                    OmnixSettingRow(
                        title = stringResource(R.string.omnix_metrics_cloud_execution),
                        value = formatPercentCount(snap.cloudExecutionPercent, snap.cloudRequests),
                        // Счётчик конкатенируется в коде: «%d + слово» в XML
                        // ловит lint PluralsCandidate (dev-секции точность
                        // формулировки не критична).
                        subtitle = stringResource(R.string.omnix_metrics_escalations) +
                            " " + snap.cloudEscalations
                    )
                    OmnixGroupDivider()
                }
                OmnixSettingRow(
                    title = stringResource(R.string.omnix_metrics_ai_local),
                    value = latencyValue(latency.local),
                    subtitle = stringResource(R.string.omnix_metrics_percentiles)
                )
                OmnixGroupDivider()
                OmnixSettingRow(
                    title = stringResource(R.string.omnix_metrics_ai_cloud),
                    value = latencyValue(latency.cloud),
                    subtitle = stringResource(R.string.omnix_metrics_percentiles)
                )
            }
        }

        Spacer(Modifier.height(spacing.md))

        OmnixSecondaryButton(
            text = stringResource(R.string.omnix_diagnostics_export),
            onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, viewModel.buildReportText())
                }
                context.startActivity(
                    Intent.createChooser(
                        send,
                        context.getString(R.string.omnix_diagnostics_share_title)
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            },
            enabled = !running,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun DiagnosticRow(result: DiagnosticResult) {
    val colors = OmnixTheme.colors
    val bad = result.status == DiagnosticStatus.FAIL
    val problem = bad || result.status == DiagnosticStatus.WARNING
    OmnixSettingRow(
        title = stringResource(titleFor(result.id)),
        subtitle = if (problem) stringResource(hintFor(result.id)) else null,
        icon = iconFor(result.id),
        trailing = {
            Text(
                text = stringResource(statusText(result.status)),
                style = OmnixTheme.typography.subheadline,
                color = when {
                    bad -> colors.stateError
                    result.status == DiagnosticStatus.WARNING -> colors.textPrimary
                    else -> colors.textSecondary
                },
                maxLines = 1
            )
        }
    )
}

private fun statusText(status: DiagnosticStatus): Int = when (status) {
    DiagnosticStatus.OK -> R.string.omnix_diag_status_ok
    DiagnosticStatus.WARNING -> R.string.omnix_diag_status_warning
    DiagnosticStatus.FAIL -> R.string.omnix_diag_status_fail
    DiagnosticStatus.NA -> R.string.omnix_diag_status_na
    DiagnosticStatus.RUNNING -> R.string.omnix_diag_status_running
    DiagnosticStatus.PENDING -> R.string.omnix_diag_status_pending
}

/** Что не так и что сделать — простыми словами; технические данные лежат в «Технических данных» и в отчёте. */
private fun hintFor(id: DiagnosticCheckId): Int = when (id) {
    DiagnosticCheckId.WAKE_WORD -> R.string.omnix_diag_hint_wake
    DiagnosticCheckId.MIC -> R.string.omnix_diag_hint_mic
    DiagnosticCheckId.STT -> R.string.omnix_diag_hint_stt
    DiagnosticCheckId.LOCAL_AI -> R.string.omnix_diag_hint_local_ai
    DiagnosticCheckId.CLOUD_AI -> R.string.omnix_diag_hint_cloud_ai
    DiagnosticCheckId.BLUETOOTH -> R.string.omnix_diag_hint_bluetooth
    DiagnosticCheckId.CLIP -> R.string.omnix_diag_hint_clip
    DiagnosticCheckId.ACCESSIBILITY -> R.string.cap_reason_accessibility_off
    DiagnosticCheckId.PERMISSIONS -> R.string.omnix_diag_hint_permissions
    DiagnosticCheckId.TTS -> R.string.omnix_diag_hint_tts
    DiagnosticCheckId.LICENSE -> R.string.omnix_me_license_inactive
    DiagnosticCheckId.NETWORK -> R.string.omnix_diag_hint_network
    DiagnosticCheckId.BATTERY -> R.string.omnix_diag_hint_battery
}

private fun iconFor(id: DiagnosticCheckId): ImageVector = when (id) {
    DiagnosticCheckId.WAKE_WORD, DiagnosticCheckId.TTS -> OmnixVoiceLineIcon
    DiagnosticCheckId.MIC, DiagnosticCheckId.STT -> OmnixMicLineIcon
    DiagnosticCheckId.LOCAL_AI -> OmnixOnDeviceLineIcon
    DiagnosticCheckId.CLOUD_AI -> OmnixCloudLineIcon
    DiagnosticCheckId.BLUETOOTH -> OmnixBluetoothLineIcon
    DiagnosticCheckId.CLIP -> OmnixHeadphonesLineIcon
    DiagnosticCheckId.ACCESSIBILITY -> OmnixAccessibilityLineIcon
    DiagnosticCheckId.PERMISSIONS -> OmnixLockLineIcon
    DiagnosticCheckId.LICENSE -> OmnixKeyLineIcon
    DiagnosticCheckId.NETWORK -> OmnixGlobeLineIcon
    DiagnosticCheckId.BATTERY -> OmnixBatteryLineIcon
}

private fun titleFor(id: DiagnosticCheckId): Int =
    when (id) {
        DiagnosticCheckId.WAKE_WORD -> R.string.omnix_diag_wake_word
        DiagnosticCheckId.MIC -> R.string.omnix_diag_mic
        DiagnosticCheckId.STT -> R.string.omnix_diag_stt
        DiagnosticCheckId.LOCAL_AI -> R.string.omnix_diag_local_ai
        DiagnosticCheckId.CLOUD_AI -> R.string.omnix_diag_cloud_ai
        DiagnosticCheckId.BLUETOOTH -> R.string.omnix_diag_bluetooth
        DiagnosticCheckId.CLIP -> R.string.omnix_diag_clip
        DiagnosticCheckId.ACCESSIBILITY -> R.string.omnix_diag_accessibility
        DiagnosticCheckId.PERMISSIONS -> R.string.omnix_diag_permissions
        DiagnosticCheckId.TTS -> R.string.omnix_diag_tts
        DiagnosticCheckId.LICENSE -> R.string.omnix_diag_license
        DiagnosticCheckId.NETWORK -> R.string.omnix_diag_network
        DiagnosticCheckId.BATTERY -> R.string.omnix_diag_battery
    }

/** Перцентили или «нет данных» для пустой серии. */
@Composable
private fun latencyValue(p: VoiceLatencyMetrics.Percentiles?): String =
    if (p == null) {
        stringResource(R.string.omnix_metrics_no_data)
    } else {
        formatPercentiles(p)
    }
