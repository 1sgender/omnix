package com.omnix.assistant.presentation.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixChevronLineIcon
import com.omnix.assistant.presentation.components.omnixTap
import com.omnix.assistant.presentation.design.OmnixMonoLabelStyle
import com.omnix.assistant.presentation.design.OmnixSans
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.navigation.OmnixDestination
import java.util.Locale

/** A titled group of rows on the Me screen. */
data class MeGroup(
    val title: String,
    val rows: List<MeRow>
)

/** One row of the Me lists: an icon tile, a label, a value. */
data class MeRow(
    val icon: ImageVector,
    val label: String,
    val value: String,
    val destination: OmnixDestination
)

/**
 * «Я»: карточка человека (имя, лицензия, тариф) и группы строк. Значения настоящие: число
 * протоколов, выбранный вид и язык, версия.
 */
@Composable
fun MeScreen(
    userName: String,
    licenseActive: Boolean,
    plan: String,
    groups: List<MeGroup>,
    modifier: Modifier = Modifier,
    onOpen: (OmnixDestination) -> Unit = {}
) {
    val colors = OmnixTheme.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 24.dp)
    ) {
        Text(
            text = stringResource(R.string.omnix_me_title),
            style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.SemiBold, fontSize = 30.sp, lineHeight = 36.sp),
            color = colors.textPrimary,
            modifier = Modifier.padding(top = 24.dp)
        )
        AccountCard(
            userName = userName,
            licenseActive = licenseActive,
            planId = plan,
            modifier = Modifier
                .padding(top = 20.dp)
                .omnixTap(RoundedCornerShape(20.dp), pressedScale = 0.98f, role = Role.Button) { onOpen(OmnixDestination.SettingsSection(SECTION_PROFILE)) }
        )
        Column(
            modifier = Modifier.padding(top = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            groups.forEach { group ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = group.title.uppercase(Locale.getDefault()),
                        style = OmnixMonoLabelStyle,
                        color = colors.textTertiary,
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .semantics { heading() }
                    )
                    RowGroup(rows = group.rows, onOpen = onOpen)
                }
            }
        }
    }
}

@Composable
private fun AccountCard(userName: String, licenseActive: Boolean, planId: String, modifier: Modifier = Modifier) {
    val colors = OmnixTheme.colors
    // Имени по умолчанию больше нет (было «Сэр»): без имени — нейтральная подпись.
    val placeholder = stringResource(R.string.omnix_me_no_name)
    val shownName = userName.trim().ifBlank { placeholder }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.border), RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .background(colors.actionPrimary, CircleShape)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = shownName.take(1).uppercase(Locale.getDefault()),
                style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
                color = colors.onActionPrimary
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = shownName,
                style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.SemiBold, fontSize = 17.sp),
                color = colors.textPrimary,
                maxLines = 1
            )
            Text(
                text = stringResource(
                    if (licenseActive) R.string.omnix_me_license_active else R.string.omnix_me_license_inactive
                ),
                style = TextStyle(fontFamily = OmnixSans, fontSize = 13.sp),
                color = colors.textSecondary
            )
        }
        // Тариф тем же названием, что в «Профиле» и «Тарифах»: Free / Pro / Max.
        run {
            Box(
                modifier = Modifier
                    .height(24.dp)
                    .background(colors.actionPrimary, RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = planDisplayName(planId).uppercase(Locale.getDefault()),
                    style = OmnixMonoLabelStyle.copy(fontSize = 11.sp),
                    color = colors.onActionPrimary
                )
            }
        }
    }
}

@Composable
private fun RowGroup(rows: List<MeRow>, onOpen: (OmnixDestination) -> Unit) {
    val colors = OmnixTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.border), RoundedCornerShape(20.dp))
    ) {
        rows.forEachIndexed { index, row ->
            if (index > 0) {
                Box(
                    Modifier
                        .padding(start = 62.dp)
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(colors.textPrimary.copy(alpha = 0.06f))
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(role = Role.Button) { onOpen(row.destination) }
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .background(colors.surfaceElevated, RoundedCornerShape(11.dp))
                        .clearAndSetSemantics {},
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        row.icon,
                        contentDescription = null,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Text(
                    text = row.label,
                    style = TextStyle(fontFamily = OmnixSans, fontSize = 15.sp),
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                if (row.value.isNotEmpty()) {
                    Text(
                        text = row.value,
                        style = TextStyle(fontFamily = OmnixSans, fontSize = 13.sp),
                        color = colors.textSecondary,
                        maxLines = 1
                    )
                }
                Icon(
                    OmnixChevronLineIcon,
                    contentDescription = null,
                    tint = colors.textTertiary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

const val SECTION_VOICE = "voice"
const val SECTION_ANSWER_STYLE = "answer_style"
const val SECTION_LANGUAGE = "language"
const val SECTION_APPEARANCE = "appearance"
const val SECTION_ABOUT = "about"
const val SECTION_ADVANCED = "advanced"
const val SECTION_DIAGNOSTICS = "diagnostics"
const val SECTION_PROFILE = "profile"
const val SECTION_TARIFFS = "tariffs"
