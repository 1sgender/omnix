package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixFolderLineIcon
import com.omnix.assistant.presentation.components.OmnixHint
import com.omnix.assistant.presentation.components.OmnixPill
import com.omnix.assistant.presentation.components.OmnixPrimaryButton
import com.omnix.assistant.presentation.design.OmnixSans
import com.omnix.assistant.presentation.design.OmnixTheme
import java.util.Locale

/** What the subscription card says about the licence. */
enum class ProfileLicense { ACTIVE, INACTIVE, EXPIRED }

/**
 * Profile (design «Трафарет»): the initial in an inverted circle, the name
 * Omni calls you (edited in place), the subscription and the saved memory.
 * Opened from the account card in "Me".
 */
@Composable
fun ProfileScreen(
    userName: String,
    license: ProfileLicense,
    expiryText: String?,
    planId: String,
    /** Google-аккаунт, в котором живёт память. */
    account: String?,
    onSaveName: (String) -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onOpenTariffs: () -> Unit = {},
    onOpenCopy: () -> Unit = {}
) {
    val colors = OmnixTheme.colors
    val placeholder = stringResource(R.string.omnix_me_no_name)
    val shownName = userName.trim().ifBlank { placeholder }
    var editing by remember { mutableStateOf(false) }
    var draft by remember(userName) { mutableStateOf(userName) }

    SectionScaffold(stringResource(R.string.omnix_profile_title), modifier, onBack) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(96.dp)
                    .background(colors.actionPrimary, CircleShape)
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = shownName.take(1).uppercase(Locale.getDefault()),
                    style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.SemiBold, fontSize = 38.sp),
                    color = colors.onActionPrimary
                )
            }

            if (editing) {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it.take(NAME_MAX) },
                    singleLine = true,
                    textStyle = TextStyle(
                        fontFamily = OmnixSans,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 22.sp,
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center
                    ),
                    cursorBrush = SolidColor(colors.textPrimary),
                    modifier = Modifier
                        .padding(top = 16.dp)
                        .fillMaxWidth()
                        .border(BorderStroke(1.dp, colors.textPrimary), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                )
                OmnixHint(stringResource(R.string.omnix_profile_name_hint))
                OmnixPrimaryButton(
                    text = stringResource(R.string.omnix_profile_save),
                    onClick = {
                        onSaveName(draft)
                        editing = false
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Text(
                    text = shownName,
                    style = OmnixTheme.typography.title2,
                    color = colors.textPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 14.dp)
                )
                OmnixPill(text = stringResource(R.string.omnix_profile_edit), onClick = { editing = true })
            }
        }

        PlanCard(
            planId = planId,
            status = subscriptionStatus(license, expiryText),
            onOpenTariffs = onOpenTariffs,
            modifier = Modifier.padding(top = 24.dp)
        )

        Spacer(Modifier.height(OmnixTheme.spacing.md))
        OmnixSettingsGroup {
            OmnixSettingRow(
                title = stringResource(R.string.omnix_copy_title),
                subtitle = account,
                icon = OmnixFolderLineIcon,
                chevron = true,
                onClick = onOpenCopy
            )
        }
    }
}

/** Состояние подписки одной строкой: «Активна до 12 января», «Не активирована», «Истекла». */
@Composable
private fun subscriptionStatus(license: ProfileLicense, expiryText: String?): String = when (license) {
    ProfileLicense.ACTIVE -> expiryText?.let { stringResource(R.string.omnix_profile_active_until, it) }
        ?: stringResource(R.string.omnix_profile_active)
    ProfileLicense.INACTIVE -> stringResource(R.string.omnix_profile_inactive)
    ProfileLicense.EXPIRED -> stringResource(R.string.omnix_profile_expired)
}

private const val NAME_MAX = 40
