package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixCardLineIcon
import com.omnix.assistant.presentation.components.OmnixCloudLineIcon
import com.omnix.assistant.presentation.components.OmnixOnDeviceLineIcon
import com.omnix.assistant.presentation.components.OmnixPersonLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.firstrun.OmnixRingMark

/**
 * About (§42).
 *
 * Account and access status in human terms. "OMNIX Access" is the product
 * word for what the codebase calls a licence; the user is never shown the
 * word "licence key", a token, or an expiry timestamp in epoch millis.
 *
 * The access row opens the profile (status and plan), the renewal row opens
 * «Тарифы», where a paid plan is renewed through a manual order.
 */
@Composable
fun AboutScreen(
    accessState: AccessDisplayState,
    versionName: String,
    deviceCode: String?,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onManageAccount: (() -> Unit)? = null,
    onRenew: (() -> Unit)? = null,
    onVersionLongPress: () -> Unit = {}
) {
    SectionScaffold(stringResource(R.string.omnix_about_title), modifier, onBack) {
        // Long-press по версии — единственный вход в dev-секцию метрик
        // Diagnostics (план пересборки фронта 2026-09-26): потребительский
        // интерфейс остаётся без dev-данных, жест не объявляется и не
        // дублируется кнопкой.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = OmnixTheme.spacing.xl)
                .pointerInput(onVersionLongPress) { detectTapGestures(onLongPress = { onVersionLongPress() }) },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(OmnixTheme.spacing.xs)
        ) {
            OmnixRingMark(color = OmnixTheme.colors.textPrimary, width = 64.dp, height = 64.dp)
            Text(stringResource(R.string.omnix_me_version, versionName), style = OmnixTheme.typography.headline, color = OmnixTheme.colors.textPrimary)
        }
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_about_access),
                value = stringResource(
                    when (accessState) {
                        AccessDisplayState.Active -> R.string.omnix_about_access_active
                        AccessDisplayState.Expired -> R.string.omnix_about_access_expired
                        AccessDisplayState.NotConfigured -> R.string.omnix_about_access_not_configured
                    }
                ),
                icon = OmnixPersonLineIcon,
                chevron = onManageAccount != null,
                onClick = onManageAccount
            )
            // Продление работает через «Тарифы» (ручная заявка); раньше строка
            // говорила «Пока недоступно» и уводила тех, кто искал продление.
            if (onRenew != null) {
                OmnixGroupDivider(afterIcon = true)
                OmnixSettingRow(
                    title = stringResource(R.string.omnix_about_renewal),
                    icon = OmnixCardLineIcon,
                    chevron = true,
                    onClick = onRenew
                )
            }
            deviceCode?.let { code ->
                OmnixGroupDivider(afterIcon = true)
                OmnixSettingRow(
                    title = stringResource(R.string.omnix_about_device_code),
                    value = code,
                    icon = OmnixOnDeviceLineIcon
                )
            }
            // MET Norway (CC BY 4.0) требует указать источник прогноза.
            OmnixGroupDivider(afterIcon = true)
            OmnixSettingRow(
                title = stringResource(R.string.omnix_about_weather_source),
                value = stringResource(R.string.omnix_about_weather_source_value),
                icon = OmnixCloudLineIcon
            )
        }
    }
}

/** Access status, already reduced to what the UI needs to say. */
enum class AccessDisplayState { Active, Expired, NotConfigured }
