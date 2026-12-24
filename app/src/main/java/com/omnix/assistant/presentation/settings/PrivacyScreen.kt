package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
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
import com.omnix.assistant.presentation.components.OmnixCloudLineIcon
import com.omnix.assistant.presentation.components.OmnixDocumentLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixTrashLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.state.ConfirmationRequest

/**
 * «Конфиденциальность»: где лежат данные, что уходит в облако, можно ли отправлять личное и как
 * всё стереть. Пишем простыми словами, без названий моделей и поставщиков, и только то, что
 * приложение действительно делает (§3, §4).
 *
 * Разрешения Android и подтверждения команд — отдельные строки в «Я»: они про то, что OMNIX можно
 * делать, а не про данные.
 *
 * Удаление памяти и истории необратимо: сначала вопрос, а для всех, кроме администратора, это
 * просьба, которую он одобряет (решение владельца 23.12) — см. PrivacyDeletionViewModel.
 */
@Composable
fun PrivacyScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    deletion: PrivacyDeletionUiState = PrivacyDeletionUiState(),
    onDelete: ((DeletionKind) -> Unit)? = null,
    onCancelDelete: (DeletionKind) -> Unit = {},
    memory: @Composable () -> Unit = {}
) {
    var armed by remember { mutableStateOf<DeletionKind?>(null) }
    val openPolicy = rememberOpenPrivacyPolicy()

    SectionScaffold(stringResource(R.string.omnix_privacy_title), modifier, onBack) {
        WhereDataLives()
        PrivacyCloudCard()
        Spacer(Modifier.height(OmnixTheme.spacing.md))
        OmnixSettingsGroup {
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
private fun WhereDataLives() {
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
    }
    // Согласия перед отправкой нет с 7.12 (см. PrivacyClassifier) — экран говорит об этом прямо.
    OmnixHint(stringResource(R.string.omnix_privacy_cloud_controlled))
}
