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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixHeadphonesLineIcon
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixProgressBar
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.clipLabel
import com.omnix.assistant.presentation.components.omnixCard
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.settings.SectionScaffold
import com.omnix.assistant.presentation.state.ClipCapability
import com.omnix.assistant.presentation.state.ClipState

/**
 * «Наушники»: подключены ли, сколько заряда и какие наушники OMNIX привязаны к аккаунту. Всё
 * показанное сообщает сама система: заряд есть, только когда его отдают наушники, и он один,
 * потому что наушники присылают одно число.
 *
 * Куда звучит перевод, выбирают в «Переводчике», доступы — в «Разрешениях».
 */
@Composable
fun DevicesScreen(
    clip: ClipState,
    modifier: Modifier = Modifier,
    onFind: () -> Unit = {},
    onOpenSystemBluetooth: () -> Unit = {},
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
