package com.omnix.assistant.presentation.permission

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixTextButton

/**
 * Пользователь запретил доступ насовсем: системный диалог больше не появится.
 * Объясняем, зачем доступ, и ведём в настройки приложения.
 */
@Composable
fun PermissionSettingsDialog(
    accessLabel: String,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    OmnixSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.omnix_perm_settings_title),
        message = stringResource(R.string.omnix_perm_settings_body, accessLabel)
    ) {
        OmnixPrimaryButton(
            text = stringResource(R.string.omnix_perm_settings_open),
            onClick = onOpenSettings,
            modifier = Modifier.fillMaxWidth()
        )
        OmnixTextButton(
            text = stringResource(R.string.omnix_perm_settings_later),
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
