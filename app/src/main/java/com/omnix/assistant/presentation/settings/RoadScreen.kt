package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixKeyLineIcon
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixSheetAction
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.OmnixWifiLineIcon

/** Раздел «Я → Связь». */
const val SECTION_ROAD = "road"

@Composable
internal fun RoadScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    viewModel: RoadViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    RoadScreen(
        state = state,
        modifier = modifier,
        onBack = onBack,
        onCheckAgain = viewModel::checkAgain,
        onEnterLink = viewModel::enterLink
    )
    if (state.enteringLink) {
        RoadLinkSheet(state, onSave = viewModel::saveLink, onForget = viewModel::forgetLink, onDismiss = viewModel::closeLink)
    }
}

@Composable
internal fun RoadScreen(
    state: RoadUiState,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onCheckAgain: () -> Unit = {},
    onEnterLink: () -> Unit = {}
) {
    SectionScaffold(stringResource(R.string.omnix_road_title), modifier, onBack) {
        // Без ссылки помочь может только она, поэтому первая кнопка просит её, а не повтор.
        val askLink = state.status == RoadStatus.CLOSED && state.canUseLinks && !state.hasLink
        OmnixStatusCard(
            icon = OmnixWifiLineIcon,
            title = stringResource(
                when (state.status) {
                    RoadStatus.CHECKING -> R.string.omnix_road_checking
                    RoadStatus.DIRECT, RoadStatus.THROUGH -> R.string.omnix_road_ready
                    RoadStatus.CLOSED -> R.string.omnix_road_closed
                }
            ),
            body = stringResource(
                when (state.status) {
                    RoadStatus.CHECKING -> R.string.omnix_road_checking_body
                    RoadStatus.DIRECT -> R.string.omnix_road_direct_body
                    RoadStatus.THROUGH -> R.string.omnix_road_through_body
                    RoadStatus.CLOSED -> when {
                        askLink -> R.string.omnix_road_closed_need_link
                        state.hasLink -> R.string.omnix_road_closed_all
                        else -> R.string.omnix_road_closed_body
                    }
                }
            ),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            tone = when (state.status) {
                RoadStatus.CHECKING -> OmnixTone.WAITING
                RoadStatus.DIRECT, RoadStatus.THROUGH -> OmnixTone.READY
                RoadStatus.CLOSED -> OmnixTone.PROBLEM
            },
            actions = if (state.status == RoadStatus.CHECKING) null else ({
                if (askLink) OmnixPrimaryButton(stringResource(R.string.omnix_road_paste), onEnterLink, Modifier.fillMaxWidth())
                OmnixSecondaryButton(stringResource(R.string.omnix_road_check_again), onCheckAgain, Modifier.fillMaxWidth())
            })
        )
        if (state.canUseLinks) {
            OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_road_if_closed))
            OmnixSettingsGroup {
                OmnixSettingRow(
                    title = stringResource(R.string.omnix_road_link),
                    value = stringResource(if (state.ownLink) R.string.omnix_road_link_added else R.string.omnix_road_link_none),
                    icon = OmnixKeyLineIcon,
                    chevron = true,
                    onClick = onEnterLink
                )
            }
            OmnixHint(stringResource(R.string.omnix_road_only_omnix))
        }
    }
}

@Composable
internal fun RoadLinkSheet(state: RoadUiState, onSave: (String) -> Unit, onForget: () -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    // Ошибка относится к тому, что проверяли: начали исправлять — она больше ни к чему.
    var refused by remember { mutableStateOf("") }
    OmnixSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.omnix_road_link),
        message = stringResource(R.string.omnix_road_link_body)
    ) {
        OmnixTextFieldRow(
            title = stringResource(R.string.omnix_road_link_field),
            value = text,
            onValueChange = { text = it },
            placeholder = "https://",
            isError = state.badLink && text == refused,
            errorText = stringResource(R.string.omnix_road_link_bad)
        )
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_road_link_save),
            onClick = {
                refused = text
                onSave(text)
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = text.isNotBlank()
        )
        if (state.ownLink) {
            OmnixSheetAction(
                text = stringResource(R.string.omnix_road_link_forget),
                icon = OmnixCloseLineIcon,
                danger = true,
                onClick = onForget
            )
        }
    }
}
