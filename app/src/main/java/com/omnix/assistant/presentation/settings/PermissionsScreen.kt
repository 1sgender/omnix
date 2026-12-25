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
import com.omnix.assistant.presentation.components.OmnixCallLineIcon
import com.omnix.assistant.presentation.components.OmnixChatBubbleLineIcon
import com.omnix.assistant.presentation.components.OmnixLayersLineIcon
import com.omnix.assistant.presentation.components.OmnixLocationLineIcon
import com.omnix.assistant.presentation.components.OmnixLockLineIcon
import com.omnix.assistant.presentation.components.OmnixMicLineIcon
import com.omnix.assistant.presentation.components.OmnixPersonLineIcon
import com.omnix.assistant.presentation.components.OmnixStatusCard
import com.omnix.assistant.presentation.components.OmnixTone
import com.omnix.assistant.presentation.components.OmnixTuneLineIcon
import com.omnix.assistant.presentation.design.OmnixTheme

/** Раздел «Я → Разрешения»: всё, что OMNIX просит у Android, на одном экране. */
const val SECTION_PERMISSIONS = "permissions"

/**
 * Доступ, который выдаёт человек. [needed] — без него OMNIX не работает; остальное нужно
 * отдельным командам, и без него всё прочее работает как обычно.
 */
enum class AccessItem(val needed: Boolean) {
    MICROPHONE(needed = true),
    BACKGROUND(needed = true),
    NOTIFICATIONS(needed = true),
    BLUETOOTH(needed = true),
    CALLS(needed = false),
    CONTACTS(needed = false),
    SMS(needed = false),
    LOCATION(needed = false),
    OVERLAY(needed = false),
    ACCESSIBILITY(needed = false);

    /** О чём Android спрашивает сам; пусто — доступ включают на странице настроек. */
    val permissions: List<String>
        get() = when (this) {
            MICROPHONE -> listOf("android.permission.RECORD_AUDIO")
            NOTIFICATIONS -> listOf("android.permission.POST_NOTIFICATIONS")
            BLUETOOTH -> listOf("android.permission.BLUETOOTH_CONNECT")
            CALLS -> listOf("android.permission.CALL_PHONE")
            CONTACTS -> listOf("android.permission.READ_CONTACTS")
            SMS -> listOf("android.permission.SEND_SMS")
            LOCATION -> listOf("android.permission.ACCESS_COARSE_LOCATION", "android.permission.ACCESS_FINE_LOCATION")
            BACKGROUND, OVERLAY, ACCESSIBILITY -> emptyList()
        }
}

/** Рисовать поверх других приложений можно и через специальные возможности, и с отдельным разрешением. */
@Composable
internal fun rememberCanShowOverApps(): Boolean {
    val context = LocalContext.current
    val read = { AccessItem.OVERLAY.isGranted(context) || AccessItem.ACCESSIBILITY.isGranted(context) }
    var allowed by remember { mutableStateOf(read()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = read() }
    return allowed
}

private fun AccessItem.isGranted(context: Context): Boolean = when (this) {
    AccessItem.BACKGROUND -> BatteryOptimizationHelper.isIgnoringBatteryOptimizations(context)
    AccessItem.NOTIFICATIONS -> NotificationManagerCompat.from(context).areNotificationsEnabled()
    // До Android 12 отдельного вопроса про Bluetooth нет.
    AccessItem.BLUETOOTH -> Build.VERSION.SDK_INT < Build.VERSION_CODES.S || permissions.any(context::isGranted)
    AccessItem.OVERLAY -> Settings.canDrawOverlays(context)
    AccessItem.ACCESSIBILITY -> AccessibilityStatusReader.read(context) == AccessibilityEnablement.Status.ENABLED
    else -> permissions.any(context::isGranted)
}

@Composable
fun PermissionsRoute(onOpenAccessibility: () -> Unit, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    val read = { AccessItem.entries.filterTo(mutableSetOf()) { it.isGranted(context) } }
    var granted by remember { mutableStateOf<Set<AccessItem>>(read()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { granted = read() }
    val request = rememberPermissionRequest { granted = read() }

    PermissionsScreen(
        granted = granted,
        modifier = modifier,
        onBack = onBack,
        onOpenAll = { openAppDetails(context) },
        onOpen = { item ->
            when (item) {
                AccessItem.ACCESSIBILITY -> onOpenAccessibility()
                AccessItem.OVERLAY -> openOverlaySettings(context)
                // Исключение уже есть — остаётся экран автозапуска производителя (One UI усыпляет фон и так).
                AccessItem.BACKGROUND -> if (item in granted) {
                    BatteryOptimizationHelper.openOemAutostartSettings(context)
                } else {
                    BatteryOptimizationHelper.requestIgnoreBatteryOptimizations(context)
                }
                else -> if (item in granted) openAppDetails(context) else request(item.permissions)
            }
        }
    )
}

/** Сверху одним взглядом: хватает ли OMNIX доступа; ниже нужное для работы и нужное отдельным командам. */
@Composable
fun PermissionsScreen(
    granted: Set<AccessItem>,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onOpen: (AccessItem) -> Unit = {},
    onOpenAll: () -> Unit = {}
) {
    val (needed, optional) = AccessItem.entries.partition { it.needed }
    val missing = needed.filterNot { it in granted }.map { stringResource(it.titleRes) }
    SectionScaffold(stringResource(R.string.omnix_privacy_permissions), modifier, onBack) {
        OmnixStatusCard(
            icon = OmnixLockLineIcon,
            title = if (missing.isEmpty()) {
                stringResource(R.string.omnix_access_ready)
            } else {
                stringResource(R.string.omnix_access_missing, missing.joinToString(", "))
            },
            body = stringResource(if (missing.isEmpty()) R.string.omnix_access_ready_body else R.string.omnix_access_missing_body),
            tone = if (missing.isEmpty()) OmnixTone.READY else OmnixTone.WAITING
        )
        OmnixSettingsSectionHeader(stringResource(R.string.omnix_access_needed))
        AccessGroup(needed, granted, onOpen)
        OmnixSettingsSectionHeader(stringResource(R.string.omnix_access_optional))
        AccessGroup(optional, granted, onOpen)
        Spacer(Modifier.height(OmnixTheme.spacing.md))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_access_all),
                icon = OmnixTuneLineIcon,
                chevron = true,
                onClick = onOpenAll
            )
        }
    }
}

@Composable
private fun AccessGroup(items: List<AccessItem>, granted: Set<AccessItem>, onOpen: (AccessItem) -> Unit) {
    OmnixSettingsGroup {
        items.forEachIndexed { index, item ->
            if (index > 0) OmnixGroupDivider(afterIcon = true)
            val allowed = item in granted
            OmnixSettingRow(
                title = stringResource(item.titleRes),
                subtitle = stringResource(item.whyRes),
                icon = item.icon,
                value = if (allowed) stringResource(R.string.omnix_voice_background_allowed) else null,
                action = if (allowed) null else stringResource(R.string.omnix_voice_background_action),
                onClick = { onOpen(item) }
            )
        }
    }
}

private val AccessItem.titleRes: Int
    @StringRes get() = when (this) {
        AccessItem.MICROPHONE -> R.string.omnix_privacy_microphone
        AccessItem.BACKGROUND -> R.string.omnix_voice_background
        AccessItem.NOTIFICATIONS -> R.string.omnix_access_notifications
        AccessItem.BLUETOOTH -> R.string.omnix_access_bluetooth
        AccessItem.CALLS -> R.string.omnix_privacy_calls
        AccessItem.CONTACTS -> R.string.omnix_access_contacts
        AccessItem.SMS -> R.string.omnix_access_sms
        AccessItem.LOCATION -> R.string.omnix_access_location
        AccessItem.OVERLAY -> R.string.omnix_access_overlay
        AccessItem.ACCESSIBILITY -> R.string.omnix_a11y_title
    }

private val AccessItem.whyRes: Int
    @StringRes get() = when (this) {
        AccessItem.MICROPHONE -> R.string.omnix_access_microphone_why
        AccessItem.BACKGROUND -> R.string.omnix_access_background_why
        AccessItem.NOTIFICATIONS -> R.string.omnix_access_notifications_why
        AccessItem.BLUETOOTH -> R.string.omnix_access_bluetooth_why
        AccessItem.CALLS -> R.string.omnix_access_calls_why
        AccessItem.CONTACTS -> R.string.omnix_access_contacts_why
        AccessItem.SMS -> R.string.omnix_access_sms_why
        AccessItem.LOCATION -> R.string.omnix_access_location_why
        AccessItem.OVERLAY -> R.string.omnix_access_overlay_why
        AccessItem.ACCESSIBILITY -> R.string.omnix_access_accessibility_why
    }

private val AccessItem.icon: ImageVector
    get() = when (this) {
        AccessItem.MICROPHONE -> OmnixMicLineIcon
        AccessItem.BACKGROUND -> OmnixBatteryLineIcon
        AccessItem.NOTIFICATIONS -> OmnixBellLineIcon
        AccessItem.BLUETOOTH -> OmnixBluetoothLineIcon
        AccessItem.CALLS -> OmnixCallLineIcon
        AccessItem.CONTACTS -> OmnixPersonLineIcon
        AccessItem.SMS -> OmnixChatBubbleLineIcon
        AccessItem.LOCATION -> OmnixLocationLineIcon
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
