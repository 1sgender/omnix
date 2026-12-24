package com.omnix.assistant.presentation.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.omnix.assistant.R
import com.omnix.assistant.core.privacy.DeletionKind
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixClockLineIcon
import com.omnix.assistant.presentation.components.OmnixCloudLineIcon
import com.omnix.assistant.presentation.components.OmnixDocumentLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixShieldLineIcon
import com.omnix.assistant.presentation.components.OmnixTrashLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.state.ConfirmationRequest
import java.util.Locale

/**
 * Privacy (§26, §42, §52).
 *
 * The point of this screen is reassurance through specificity: it states what
 * is kept, where it is kept, and what leaves the phone — in sentences a
 * non-technical person can act on. It never mentions providers, endpoints,
 * model names or token counts (§4).
 *
 * Every value shown here is read from real state; nothing is asserted that
 * the app does not actually enforce (§3). Deleting memory or history is
 * irreversible: it asks through the shared confirmation sheet first, and for
 * everyone but the administrator it is a request the administrator approves
 * (owner, 2026-12-23) — see PrivacyDeletionViewModel.
 *
 * Working controls (frontend-rebuild plan 2026-09-26): confirmation policies
 * and trusted contacts write through to the policy engine immediately — there
 * is no batch "Save" anywhere on this screen. Forced rules (money, deletions,
 * typing in other apps, automation actions) are stated as facts, never as
 * switches: the engine does not let anyone turn them off. The screen-reading
 * boundary edits the same store the accessibility service reads synchronously.
 */
@Composable
fun PrivacyScreen(
    microphoneAllowed: Boolean,
    historyStored: Boolean,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onManagePermissions: (() -> Unit)? = null,
    deletion: PrivacyDeletionUiState = PrivacyDeletionUiState(),
    onDelete: ((DeletionKind) -> Unit)? = null,
    onCancelDelete: (DeletionKind) -> Unit = {},
    onOpenConfirmations: (() -> Unit)? = null,
    memory: @Composable () -> Unit = {}
) {
    var armed by remember { mutableStateOf<DeletionKind?>(null) }
    val openPolicy = rememberOpenPrivacyPolicy()

    SectionScaffold(stringResource(R.string.omnix_privacy_title), modifier, onBack) {
        WhereDataLives(historyStored)

        OmnixSettingsSectionHeader(stringResource(R.string.omnix_mem2_controls))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_privacy_confirmations),
                subtitle = stringResource(R.string.omnix_privacy_confirmations_body),
                icon = OmnixShieldLineIcon,
                chevron = onOpenConfirmations != null,
                onClick = onOpenConfirmations
            )
            OmnixGroupDivider(afterIcon = true)
            OmnixSettingRow(
                title = stringResource(R.string.omnix_privacy_permissions),
                subtitle = stringResource(R.string.omnix_privacy_microphone) + ": " + stringResource(
                    if (microphoneAllowed) R.string.omnix_privacy_allowed else R.string.omnix_privacy_not_allowed
                ).lowercase(Locale.getDefault()),
                icon = OmnixMicLineIcon,
                chevron = onManagePermissions != null,
                onClick = onManagePermissions
            )
            OmnixGroupDivider(afterIcon = true)
            // Публичная политика на сервере OMNIX (адрес берётся из сборки).
            OmnixSettingRow(
                title = stringResource(R.string.omnix_privacy_policy_link),
                subtitle = stringResource(R.string.omnix_privacy_policy_link_body),
                icon = OmnixDocumentLineIcon,
                chevron = true,
                onClick = openPolicy
            )
        }
        memory()

        // Удаление — отдельной карточкой в самом низу, чтобы не задеть случайно.
        if (onDelete != null) {
            OmnixSettingsSectionHeader(stringResource(R.string.omnix_privacy_delete_section))
            OmnixSettingsGroup {
                DeletionKind.entries.forEachIndexed { index, kind ->
                    if (index > 0) OmnixGroupDivider(afterIcon = true)
                    val status = deletion.rows[kind] ?: DeletionRowStatus.NEEDS_ADMIN
                    OmnixSettingRow(
                        title = stringResource(deletionTitle(kind)),
                        subtitle = deletionStatusText(status)?.let { stringResource(it) },
                        icon = OmnixTrashLineIcon,
                        titleColor = OmnixTheme.colors.stateError,
                        enabled = status != DeletionRowStatus.SENDING,
                        onClick = { armed = kind }
                    )
                }
            }
        }
    }

    armed?.let { kind ->
        val waiting = deletion.rows[kind] == DeletionRowStatus.WAITING
        ConfirmationSheet(
            request = if (waiting) takeBackRequest() else deletionRequest(kind, deletion.isAdmin),
            onConfirm = {
                armed = null
                if (waiting) onCancelDelete(kind) else onDelete?.invoke(kind)
            },
            onCancel = { armed = null }
        )
    }
}

/** Админ стирает сразу; остальные отправляют просьбу, и вопрос честно говорит об этом. */
@Composable
private fun deletionRequest(kind: DeletionKind, isAdmin: Boolean) = ConfirmationRequest(
    title = stringResource(deletionTitle(kind)),
    detail = stringResource(
        when {
            !isAdmin -> R.string.omnix_delete_request_body
            kind == DeletionKind.MEMORY -> R.string.omnix_mem2_delete_all_body
            else -> R.string.omnix_chat_clear_confirm_body
        }
    ),
    confirmLabel = stringResource(if (isAdmin) R.string.omnix_delete_now else R.string.omnix_delete_send),
    cancelLabel = stringResource(R.string.omnix_cancel),
    voiceEnabled = false
)

@Composable
private fun takeBackRequest() = ConfirmationRequest(
    title = stringResource(R.string.omnix_delete_take_back_title),
    detail = stringResource(R.string.omnix_delete_take_back_body),
    confirmLabel = stringResource(R.string.omnix_delete_take_back),
    cancelLabel = stringResource(R.string.omnix_cancel),
    voiceEnabled = false
)

private fun deletionTitle(kind: DeletionKind): Int = when (kind) {
    DeletionKind.MEMORY -> R.string.omnix_mem2_delete_all
    DeletionKind.CHAT_HISTORY -> R.string.omnix_privacy_delete_history
}

private fun deletionStatusText(status: DeletionRowStatus): Int? = when (status) {
    DeletionRowStatus.READY -> null
    DeletionRowStatus.NEEDS_ADMIN -> R.string.omnix_delete_needs_admin
    DeletionRowStatus.SENDING -> R.string.omnix_delete_sending
    DeletionRowStatus.NOT_SENT -> R.string.omnix_delete_not_sent
    DeletionRowStatus.FAILED -> R.string.omnix_delete_failed
    DeletionRowStatus.WAITING -> R.string.omnix_delete_waiting
    DeletionRowStatus.REJECTED -> R.string.omnix_delete_rejected
    DeletionRowStatus.DONE -> R.string.omnix_delete_done
}

/** Где живут данные: две строки — «На телефоне» и «В облаке» — вместо двух узких колонок. */
@Composable
private fun WhereDataLives(historyStored: Boolean) {
    OmnixSettingsGroup {
        OmnixSettingRow(
            title = stringResource(R.string.omnix_privacy_where_device),
            subtitle = stringResource(R.string.omnix_privacy_where_device_body),
            icon = OmnixOnDeviceLineIcon,
            verticalAlignment = Alignment.Top
        )
        OmnixGroupDivider(afterIcon = true)
        OmnixSettingRow(
            title = stringResource(R.string.omnix_privacy_where_cloud),
            subtitle = stringResource(R.string.omnix_privacy_where_cloud_body),
            icon = OmnixCloudLineIcon,
            verticalAlignment = Alignment.Top
        )
        OmnixGroupDivider(afterIcon = true)
        OmnixSettingRow(
            title = stringResource(R.string.omnix_privacy_voice_history),
            subtitle = stringResource(
                if (historyStored) R.string.omnix_privacy_stored_on_device else R.string.omnix_privacy_not_stored
            ),
            icon = OmnixClockLineIcon
        )
    }
    // Согласия перед отправкой нет с 7.12 (см. PrivacyClassifier) — экран говорит об этом прямо.
    OmnixHint(stringResource(R.string.omnix_privacy_cloud_controlled))
}
