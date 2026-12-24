package com.omnix.assistant.presentation.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.omnix.assistant.R
import com.omnix.assistant.agent.tools.accessibility.AccessibilityEnablement
import com.omnix.assistant.agent.tools.accessibility.AccessibilityEnablement.Oem
import com.omnix.assistant.agent.tools.accessibility.AccessibilityEnablement.Status
import com.omnix.assistant.agent.tools.accessibility.AccessibilityEnablement.Step
import com.omnix.assistant.agent.tools.accessibility.AccessibilityStatusReader
import com.omnix.assistant.presentation.components.OmnixAccessibilityLineIcon
import com.omnix.assistant.presentation.components.OmnixDetails
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixInfoLineIcon
import com.omnix.assistant.presentation.components.OmnixPill
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixStep
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.design.OmnixTheme

/** Маршрут мастера: «Я → Специальные возможности». */
const val SECTION_ACCESSIBILITY_WIZARD = "accessibility"

/**
 * Мастер включения службы специальных возможностей в три шага.
 *
 * Служба необязательная: она позволяет открывать приложения голосом, когда
 * Android не даёт запускать их из фона. Без неё работают запасные пути.
 * На APK не из магазина Android 13+ сначала блокирует включение службы
 * («Ограниченные настройки»), поэтому первый шаг снимает это ограничение.
 *
 * Состояние читается заново при каждом возвращении на экран (ON_RESUME):
 * пользователь уходит в системные настройки и возвращается сюда.
 */
@Composable
internal fun AccessibilityWizardScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var status by remember { mutableStateOf(AccessibilityStatusReader.read(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) status = AccessibilityStatusReader.read(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val current = AccessibilityEnablement.currentStep(status)
    val enabled = status == Status.ENABLED

    SectionScaffold(stringResource(R.string.omnix_a11y_title), modifier, onBack) {
        OmnixStatusCard(
            icon = OmnixAccessibilityLineIcon,
            title = stringResource(if (enabled) R.string.omnix_a11y_on else R.string.omnix_a11y_off),
            body = stringResource(
                when (status) {
                    Status.ENABLED -> R.string.omnix_a11y_state_enabled
                    Status.DISABLED_RESTRICTED_LIKELY -> R.string.omnix_a11y_state_restricted
                    Status.DISABLED -> R.string.omnix_a11y_state_disabled
                }
            ),
            tone = if (enabled) OmnixTone.READY else OmnixTone.WAITING
        )
        Spacer(Modifier.height(OmnixTheme.spacing.sm))
        OmnixHint(stringResource(R.string.omnix_a11y_why))
        OmnixHint(stringResource(R.string.omnix_a11y_optional))

        Spacer(Modifier.height(OmnixTheme.spacing.sm))
        OmnixSettingsGroup {
            OmnixStep(
                number = 1,
                title = stringResource(R.string.omnix_a11y_step1_title),
                body = stringResource(R.string.omnix_a11y_step1_body),
                done = enabled
            ) {
                StepButton(stringResource(R.string.omnix_a11y_step1_button), current == Step.UNLOCK_RESTRICTED) { openAppDetails(context) }
            }
            OmnixGroupDivider(afterIcon = true)
            OmnixStep(
                number = 2,
                title = stringResource(R.string.omnix_a11y_step2_title),
                body = stringResource(R.string.omnix_a11y_step2_body),
                done = enabled
            ) {
                StepButton(stringResource(R.string.omnix_a11y_step2_button), current == Step.ENABLE_SERVICE) { openAccessibilitySettings(context) }
            }
        }

        Spacer(Modifier.height(OmnixTheme.spacing.md))
        OmnixDetails(title = stringResource(R.string.omnix_a11y_help), icon = OmnixInfoLineIcon) {
            OmnixHint(stringResource(R.string.omnix_a11y_block_warning))
            OmnixHint(stringResource(oemHint(AccessibilityStatusReader.oem())))
            OmnixHint(stringResource(R.string.omnix_a11y_step1_note))
        }
    }
}

/** Нужный сейчас шаг выделен основной кнопкой, остальные остаются доступны. */
@Composable
private fun StepButton(text: String, current: Boolean, onClick: () -> Unit) {
    if (current) {
        OmnixPrimaryButton(text = text, onClick = onClick, modifier = Modifier.fillMaxWidth().padding(top = OmnixTheme.spacing.xs))
    } else {
        OmnixPill(text = text, onClick = onClick)
    }
}

private fun oemHint(oem: Oem): Int = when (oem) {
    Oem.SAMSUNG -> R.string.omnix_a11y_hint_samsung
    Oem.PIXEL -> R.string.omnix_a11y_hint_pixel
    Oem.XIAOMI -> R.string.omnix_a11y_hint_xiaomi
    Oem.OTHER -> R.string.omnix_a11y_hint_other
}

private fun openAppDetails(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        .setData(Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun openAccessibilitySettings(context: Context) {
    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}
