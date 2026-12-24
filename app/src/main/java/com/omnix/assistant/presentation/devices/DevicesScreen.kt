package com.omnix.assistant.presentation.devices

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.agent.capability.CapabilityStatus
import com.omnix.assistant.presentation.components.OmnixAccessibilityLineIcon
import com.omnix.assistant.presentation.components.OmnixAppearanceLineIcon
import com.omnix.assistant.presentation.components.OmnixBluetoothLineIcon
import com.omnix.assistant.presentation.components.OmnixCallLineIcon
import com.omnix.assistant.presentation.components.OmnixChatBubbleLineIcon
import com.omnix.assistant.presentation.components.OmnixHeadphonesLineIcon
import com.omnix.assistant.presentation.components.OmnixInfoLineIcon
import com.omnix.assistant.presentation.components.OmnixLocationLineIcon
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixPlayLineIcon
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixProgressBar
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixSegments
import com.omnix.assistant.presentation.components.OmnixSparkLineIcon
import com.omnix.assistant.presentation.components.OmnixWifiLineIcon
import com.omnix.assistant.presentation.components.clipLabel
import com.omnix.assistant.presentation.components.omnixCard
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.settings.OmnixGroupDivider
import com.omnix.assistant.presentation.settings.OmnixSettingRow
import com.omnix.assistant.presentation.settings.OmnixSettingsGroup
import com.omnix.assistant.presentation.settings.OmnixSettingsSectionHeader
import com.omnix.assistant.presentation.settings.OmnixToggleRow
import com.omnix.assistant.presentation.settings.SectionScaffold
import com.omnix.assistant.presentation.state.ClipCapability
import com.omnix.assistant.presentation.state.ClipState

/**
 * Headphones — design v2 canvas, artboard Devices.
 *
 * The status card (mark, name, connection, battery), the headphone switches
 * and the two actions. Every value is a fact the system reports: the battery
 * tile appears only when the headset reports a level, and it is one tile
 * because the headset reports one number.
 *
 * The canvas also draws a sound-mode selector (noise cancelling,
 * transparency) and an ear-sensor switch. Both need the Omnix firmware; this
 * build cannot drive them, so they are not shown as dead controls.
 *
 * Below the canvas content stays "On this phone" — the capability map the
 * agent plans with — because it is the only place permissions for calls, SMS
 * and the rest are granted.
 */
@Composable
fun DevicesScreen(
    clip: ClipState,
    modifier: Modifier = Modifier,
    translatorToHeadphones: Boolean = true,
    capabilities: List<CapabilityGroupUi> = emptyList(),
    onTranslatorToHeadphonesChange: (Boolean) -> Unit = {},
    /** Микрофон синхронного перевода: телефон, наушник или оба. */
    liveMicMode: com.omnix.assistant.voice.live.LiveMicMode = com.omnix.assistant.voice.live.LiveMicMode.DEFAULT,
    onLiveMicModeChange: (com.omnix.assistant.voice.live.LiveMicMode) -> Unit = {},
    onFind: () -> Unit = {},
    onOpenSystemBluetooth: () -> Unit = {},
    onRequestPermissions: (List<String>) -> Unit = {},
    /** Мастер включения службы специальных возможностей. */
    onOpenAccessibility: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    /** «Мои наушники» (пары OMNIX аккаунта); в превью/тестах пусто. */
    pairsSection: @Composable () -> Unit = {}
) {
    SectionScaffold(stringResource(R.string.omnix_devices_title), modifier, onBack) {
        // Android не даёт приложению ни подключить чужие наушники, ни разорвать
        // связь: и то и другое делается на системной странице Bluetooth, поэтому кнопка одна.
        StatusCard(clip = clip) {
            onFind()
            onOpenSystemBluetooth()
        }

        pairsSection()

        OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_translator_title))
        OmnixSettingsGroup {
            OmnixToggleRow(
                title = stringResource(R.string.omnix_devices_translate_title),
                subtitle = stringResource(R.string.omnix_devices_translate_sub),
                icon = OmnixHeadphonesLineIcon,
                checked = translatorToHeadphones,
                onCheckedChange = onTranslatorToHeadphonesChange
            )
            OmnixGroupDivider(afterIcon = true)
            LiveMicChoice(mode = liveMicMode, onChange = onLiveMicModeChange)
        }

        // Только то, что ждёт действия: «Доступно» человеку ничего не говорит
        // (замечание владельца 2026-10-21), а серое «нельзя» — тем более.
        val needAction = capabilitiesToFix(capabilities)
        if (needAction.isNotEmpty()) {
            OmnixSettingsSectionHeader(text = stringResource(R.string.omnix_devices_on_this_phone))
            OmnixSettingsGroup {
                needAction.forEachIndexed { index, group ->
                    if (index > 0) OmnixGroupDivider(afterIcon = true)
                    CapabilityGroupRow(group, onRequestPermissions, onOpenAccessibility)
                }
            }
        }
    }
}

/** Наушники крупно: знак, имя, связь, заряд и вход в настройки Bluetooth. */
@Composable
private fun StatusCard(clip: ClipState, onBluetooth: () -> Unit) {
    val colors = OmnixTheme.colors
    val connected = clip is ClipState.Connected || clip is ClipState.BatteryLow
    val name = when (clip) {
        is ClipState.Connected -> clip.deviceName
        is ClipState.BatteryLow -> clip.deviceName
        is ClipState.Connecting -> clip.deviceName
        is ClipState.Disconnected -> clip.lastDeviceName.orEmpty()
        is ClipState.ConnectionFailed -> clip.deviceName.orEmpty()
        else -> ""
    }.ifBlank { stringResource(R.string.omnix_devices_clip_name) }
    val battery = when (clip) {
        is ClipState.Connected -> (clip.battery as? ClipCapability.Available)?.value
        is ClipState.BatteryLow -> clip.percent
        else -> null
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .omnixCard()
            .padding(OmnixTheme.spacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(OmnixTheme.spacing.sm)
    ) {
        Box(
            modifier = Modifier
                .size(84.dp)
                .background(if (connected) colors.actionPrimary else colors.surfaceElevated, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                OmnixHeadphonesLineIcon,
                contentDescription = null,
                tint = if (connected) colors.onActionPrimary else colors.textSecondary,
                modifier = Modifier.size(40.dp)
            )
        }
        Column(
            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(text = name, style = OmnixTheme.typography.heading, color = colors.textPrimary, textAlign = TextAlign.Center)
            Text(text = clipLabel(clip), style = OmnixTheme.typography.subheadline, color = colors.textSecondary, textAlign = TextAlign.Center)
        }
        battery?.let { BatteryLine(percent = it) }
        val label = stringResource(if (connected) R.string.omnix_devices_disconnect else R.string.omnix_devices_find)
        // Не подключены — это главное действие экрана, подключены — второстепенное.
        if (connected) {
            OmnixSecondaryButton(text = label, onClick = onBluetooth, modifier = Modifier.fillMaxWidth())
        } else {
            OmnixPrimaryButton(text = label, onClick = onBluetooth, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** Заряд, который сообщают наушники: число и полоса. */
@Composable
private fun BatteryLine(percent: Int) {
    val colors = OmnixTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = OmnixTheme.spacing.xs)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.omnix_devices_battery), style = OmnixTheme.typography.subheadline, color = colors.textSecondary)
            Text(stringResource(R.string.omnix_percent, percent), style = OmnixTheme.typography.subheadline, color = colors.textPrimary)
        }
        OmnixProgressBar(percent / 100f)
    }
}

/** Микрофон синхронного перевода: телефон, наушник или оба. */
@Composable
private fun LiveMicChoice(
    mode: com.omnix.assistant.voice.live.LiveMicMode,
    onChange: (com.omnix.assistant.voice.live.LiveMicMode) -> Unit
) {
    OmnixSettingRow(
        title = stringResource(R.string.omnix_devices_live_mic_title),
        subtitle = stringResource(R.string.omnix_devices_live_mic_sub),
        icon = OmnixMicLineIcon
    )
    OmnixSegments(
        options = listOf(
            com.omnix.assistant.voice.live.LiveMicMode.PHONE to stringResource(R.string.omnix_devices_live_mic_phone),
            com.omnix.assistant.voice.live.LiveMicMode.EARBUD to stringResource(R.string.omnix_devices_live_mic_earbud),
            com.omnix.assistant.voice.live.LiveMicMode.BOTH to stringResource(R.string.omnix_devices_live_mic_both)
        ),
        selected = mode,
        onSelect = onChange,
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)
    )
}

/**
 * Возможность, которой не хватает действия человека: что это, зачем и кнопка «Разрешить»,
 * если Android умеет спросить сам.
 */
@Composable
private fun CapabilityGroupRow(
    group: CapabilityGroupUi,
    onRequestPermissions: (List<String>) -> Unit,
    onOpenAccessibility: () -> Unit
) {
    val status = group.status
    val permission = status as? CapabilityStatus.PermissionRequired
    val service = capabilityGroupToken(group.capability.id) == CapabilityGroupToken.ACCESSIBILITY
    OmnixSettingRow(
        title = capabilityGroupTitle(group.capability.id),
        subtitle = when (status) {
            is CapabilityStatus.UserActionRequired -> status.reason
            else -> capabilityStatusText(capabilityStatusLabel(status))
        },
        icon = capabilityIcon(group.capability.id),
        action = when {
            permission != null -> stringResource(R.string.omnix_reminders_allow)
            service -> stringResource(R.string.omnix_messages_access_off)
            else -> null
        },
        onClick = when {
            permission != null -> {
                { onRequestPermissions(permission.permissions) }
            }
            service -> onOpenAccessibility
            else -> null
        }
    )
}

private fun capabilityIcon(id: String): ImageVector = when (capabilityGroupToken(id)) {
    CapabilityGroupToken.BLUETOOTH -> OmnixBluetoothLineIcon
    CapabilityGroupToken.WIFI -> OmnixWifiLineIcon
    CapabilityGroupToken.BRIGHTNESS -> OmnixAppearanceLineIcon
    CapabilityGroupToken.SCREENSHOT -> OmnixOnDeviceLineIcon
    CapabilityGroupToken.APPS -> OmnixSparkLineIcon
    CapabilityGroupToken.SMS -> OmnixChatBubbleLineIcon
    CapabilityGroupToken.CALL -> OmnixCallLineIcon
    CapabilityGroupToken.MEDIA -> OmnixPlayLineIcon
    CapabilityGroupToken.ACCESSIBILITY -> OmnixAccessibilityLineIcon
    CapabilityGroupToken.LOCATION -> OmnixLocationLineIcon
    CapabilityGroupToken.OTHER -> OmnixInfoLineIcon
}

@Composable
private fun capabilityGroupTitle(id: String): String = when (capabilityGroupToken(id)) {
    CapabilityGroupToken.BLUETOOTH -> stringResource(R.string.omnix_capability_bluetooth)
    CapabilityGroupToken.WIFI -> stringResource(R.string.omnix_capability_wifi)
    CapabilityGroupToken.BRIGHTNESS -> stringResource(R.string.omnix_capability_brightness)
    CapabilityGroupToken.SCREENSHOT -> stringResource(R.string.omnix_capability_screenshot)
    CapabilityGroupToken.APPS -> stringResource(R.string.omnix_capability_apps)
    CapabilityGroupToken.SMS -> stringResource(R.string.omnix_capability_sms)
    CapabilityGroupToken.CALL -> stringResource(R.string.omnix_capability_call)
    CapabilityGroupToken.MEDIA -> stringResource(R.string.omnix_capability_media)
    CapabilityGroupToken.ACCESSIBILITY -> stringResource(R.string.omnix_capability_accessibility)
    CapabilityGroupToken.LOCATION -> stringResource(R.string.omnix_capability_location)
    CapabilityGroupToken.OTHER -> stringResource(R.string.omnix_capability_other)
}

@Composable
private fun capabilityStatusText(token: CapabilityStatusLabel): String = when (token) {
    CapabilityStatusLabel.AVAILABLE -> stringResource(R.string.omnix_capability_status_available)
    CapabilityStatusLabel.PERMISSION_REQUIRED -> stringResource(R.string.omnix_capability_status_permission)
    CapabilityStatusLabel.USER_ACTION_REQUIRED -> stringResource(R.string.omnix_capability_status_user_action)
    CapabilityStatusLabel.UNSUPPORTED -> stringResource(R.string.omnix_capability_status_unsupported)
}
