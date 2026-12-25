package com.omnix.assistant.presentation.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.omnix.assistant.R
import com.omnix.assistant.agent.tools.accessibility.AccessibilityEnablement
import com.omnix.assistant.agent.tools.accessibility.AccessibilityStatusReader
import com.omnix.assistant.core.battery.BatteryOptimizationHelper
import com.omnix.assistant.core.permission.PermissionOutcome
import com.omnix.assistant.presentation.components.OmnixAccessibilityLineIcon
import com.omnix.assistant.presentation.components.OmnixBatteryLineIcon
import com.omnix.assistant.presentation.components.OmnixBellLineIcon
import com.omnix.assistant.presentation.components.OmnixBluetoothLineIcon
import com.omnix.assistant.presentation.components.OmnixLayersLineIcon
import com.omnix.assistant.presentation.components.OmnixLockLineIcon
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.design.OmnixTheme

/** Раздел «Я → Разрешения»: чего OMNIX ещё не разрешили. Всё выдано — раздела в «Я» нет. */
const val SECTION_PERMISSIONS = "permissions"

/**
 * Доступ, который выдаёт человек. [needed] — без него OMNIX не работает; остальное по желанию.
 * Звонки, контакты, SMS и местоположение сюда не входят: о них спрашивает сама команда.
 */
enum class AccessItem(val needed: Boolean) {
    MICROPHONE(needed = true),
    BACKGROUND(needed = true),
    NOTIFICATIONS(needed = true),
    BLUETOOTH(needed = true),
    OVERLAY(needed = false),
    ACCESSIBILITY(needed = false);

    /** О чём Android спрашивает сам; пусто — доступ включают на странице настроек. */
    val permissions: List<String>
        get() = when (this) {
            MICROPHONE -> listOf("android.permission.RECORD_AUDIO")
            NOTIFICATIONS -> listOf("android.permission.POST_NOTIFICATIONS")
            BLUETOOTH -> listOf("android.permission.BLUETOOTH_CONNECT")
            BACKGROUND, OVERLAY, ACCESSIBILITY -> emptyList()
        }
}

/** Что уже разрешено; перечитывается, когда человек вернулся из настроек Android. */
@Composable
internal fun rememberGrantedAccess(): Set<AccessItem> = rememberAccess().value

@Composable
private fun rememberAccess(): MutableState<Set<AccessItem>> {
    val context = LocalContext.current
    val granted = remember { mutableStateOf(grantedAccess(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { granted.value = grantedAccess(context) }
    return granted
}

private fun grantedAccess(context: Context): Set<AccessItem> = AccessItem.entries.filterTo(mutableSetOf()) { it.isGranted(context) }

private fun AccessItem.isGranted(context: Context): Boolean = when (this) {
    AccessItem.BACKGROUND -> BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context)
    AccessItem.NOTIFICATIONS -> NotificationManagerCompat.from(context).areNotificationsEnabled()
    // До Android 12 отдельного вопроса про Bluetooth нет.
    AccessItem.BLUETOOTH -> Build.VERSION.SDK_INT < Build.VERSION_CODES.S || permissions.any(context::isGranted)
    // Поверх приложений можно показываться и через специальные возможности.
    AccessItem.OVERLAY -> Settings.canDrawOverlays(context) || AccessItem.ACCESSIBILITY.isGranted(context)
    AccessItem.ACCESSIBILITY -> AccessibilityStatusReader.read(context) == AccessibilityEnablement.Status.ENABLED
    else -> permissions.any(context::isGranted)
}

@Composable
fun PermissionsRoute(onOpenAccessibility: () -> Unit, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    var granted by rememberAccess()
    val request = rememberPermissionRequest { granted = grantedAccess(context) }

    PermissionsScreen(
        granted = granted,
        modifier = modifier,
        onBack = onBack,
        onOpen = { item ->
            when (item) {
                AccessItem.ACCESSIBILITY -> onOpenAccessibility()
                AccessItem.OVERLAY -> openOverlaySettings(context)
                AccessItem.BACKGROUND -> BatteryOptimizationHelper.requestIgnoreBatteryOptimizations(context)
                else -> request(item.permissions)
            }
        }
    )
}

/** Сверху — хватает ли OMNIX доступа, ниже — только то, что ещё не разрешено: сначала нужное, потом желательное. */
@Composable
fun PermissionsScreen(
    granted: Set<AccessItem>,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onOpen: (AccessItem) -> Unit = {}
) {
    val left = AccessItem.entries.filterNot { it in granted }
    val missing = left.filter { it.needed }.map { stringResource(it.titleRes) }
    SectionScaffold(stringResource(R.string.omnix_privacy_permissions), modifier, onBack) {
        OmnixStatusCard(
            icon = OmnixLockLineIcon,
            title = if (missing.isEmpty()) {
                stringResource(R.string.omnix_access_ready)
            } else {
                stringResource(R.string.omnix_access_missing, missing.joinToString(", "))
            },
            body = when {
                missing.isNotEmpty() -> stringResource(R.string.omnix_access_missing_body)
                left.isNotEmpty() -> stringResource(R.string.omnix_access_ready_body)
                else -> null
            },
            tone = if (missing.isEmpty()) OmnixTone.READY else OmnixTone.WAITING
        )
        if (left.isNotEmpty()) {
            Spacer(Modifier.height(OmnixTheme.spacing.md))
            OmnixSettingsGroup {
                left.forEachIndexed { index, item ->
                    if (index > 0) OmnixGroupDivider(afterIcon = true)
                    OmnixSettingRow(
                        title = stringResource(item.titleRes),
                        subtitle = stringResource(item.whyRes),
                        icon = item.icon,
                        action = stringResource(R.string.omnix_voice_background_action),
                        onClick = { onOpen(item) }
                    )
                }
            }
        }
    }
}

private val AccessItem.titleRes: Int
    @StringRes get() = when (this) {
        AccessItem.MICROPHONE -> R.string.omnix_privacy_microphone
        AccessItem.BACKGROUND -> R.string.omnix_voice_background
        AccessItem.NOTIFICATIONS -> R.string.omnix_access_notifications
        AccessItem.BLUETOOTH -> R.string.omnix_access_bluetooth
        AccessItem.OVERLAY -> R.string.omnix_access_overlay
        AccessItem.ACCESSIBILITY -> R.string.omnix_a11y_title
    }

private val AccessItem.whyRes: Int
    @StringRes get() = when (this) {
        AccessItem.MICROPHONE -> R.string.omnix_access_microphone_why
        AccessItem.BACKGROUND -> R.string.omnix_access_background_why
        AccessItem.NOTIFICATIONS -> R.string.omnix_access_notifications_why
        AccessItem.BLUETOOTH -> R.string.omnix_access_bluetooth_why
        AccessItem.OVERLAY -> R.string.omnix_access_overlay_why
        AccessItem.ACCESSIBILITY -> R.string.omnix_access_accessibility_why
    }

private val AccessItem.icon: ImageVector
    get() = when (this) {
        AccessItem.MICROPHONE -> OmnixMicLineIcon
        AccessItem.BACKGROUND -> OmnixBatteryLineIcon
        AccessItem.NOTIFICATIONS -> OmnixBellLineIcon
        AccessItem.BLUETOOTH -> OmnixBluetoothLineIcon
        AccessItem.OVERLAY -> OmnixLayersLineIcon
        AccessItem.ACCESSIBILITY -> OmnixAccessibilityLineIcon
    }

internal fun Context.isGranted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/**
 * Запрос разрешений с экрана настроек. О запрещённом насовсем Android больше не спрашивает, и
 * нажатие выглядело бы пустым: тогда открываем страницу приложения в настройках.
 */
@Composable
internal fun rememberPermissionRequest(onResult: () -> Unit): (List<String>) -> Unit {
    val context = LocalContext.current
    val latest by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        latest()
        val activity = context as? Activity
        val nothingGranted = answers.values.none { it }
        if (activity != null && nothingGranted) {
            val forever = PermissionOutcome.permanentlyDenied(answers.keys, activity::shouldShowRequestPermissionRationale)
            if (forever.isNotEmpty()) openAppDetails(context)
        }
    }
    return remember(launcher) { { permissions -> launcher.launch(permissions.toTypedArray()) } }
}

/** Страница OMNIX в настройках Android: разрешения, уведомления, батарея. */
internal fun openAppDetails(context: Context) = context.openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)

internal fun openOverlaySettings(context: Context) = context.openSettings(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)

private fun Context.openSettings(action: String) {
    val intent = Intent(action)
        .setData(Uri.fromParts("package", packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(intent) }
}
