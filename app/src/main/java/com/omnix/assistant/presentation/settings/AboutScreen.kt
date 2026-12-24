package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixCloudLineIcon
import com.omnix.assistant.presentation.components.OmnixDetails
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixInfoLineIcon
import com.omnix.assistant.presentation.components.OmnixTuneLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.firstrun.OmnixRingMark

/**
 * «О программе»: версия, диагностика и те, кому OMNIX обязан моделями и прогнозом. Имя, доступ и
 * тариф — в карточке человека наверху «Я», здесь они не повторяются.
 */
@Composable
fun AboutScreen(
    versionName: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onOpenDiagnostics: () -> Unit = {},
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
                title = stringResource(R.string.omnix_diagnostics_title),
                subtitle = stringResource(R.string.omnix_about_diagnostics_body),
                icon = OmnixTuneLineIcon,
                chevron = true,
                onClick = onOpenDiagnostics
            )
            // MET Norway (CC BY 4.0) требует указать источник прогноза.
            OmnixGroupDivider(afterIcon = true)
            OmnixSettingRow(
                title = stringResource(R.string.omnix_about_weather_source),
                value = stringResource(R.string.omnix_about_weather_source_value),
                icon = OmnixCloudLineIcon
            )
        }
        Spacer(Modifier.height(OmnixTheme.spacing.md))
        OmnixDetails(title = stringResource(R.string.omnix_offline_credits), icon = OmnixInfoLineIcon) {
            OmnixHint(stringResource(R.string.omnix_offline_ru_voice_credit))
            OmnixHint(stringResource(R.string.omnix_offline_tk_asr_credit))
        }
    }
}
