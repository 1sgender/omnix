package com.omnix.assistant.presentation.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omnix.assistant.presentation.design.OmnixMonoLabelStyle
import com.omnix.assistant.presentation.design.OmnixTheme

/**
 * Единая нижняя шторка OMNIX: вместо стандартного Material-диалога и меню.
 * Тональная поверхность без контура, скругление 24dp сверху, тонкая «ручка»,
 * заголовок и пояснение слева, много воздуха. Все диалоги и контекстные меню
 * приложения строятся на ней, чтобы вид был один.
 */
@Composable
fun OmnixSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    message: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = OmnixTheme.colors
    OmnixSheetSurface(onDismiss = onDismiss, title = title, modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
        ) {
            if (title != null) {
                Text(
                    text = title,
                    style = OmnixTheme.typography.heading,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }
            if (message != null) {
                Text(
                    text = message,
                    style = OmnixTheme.typography.body,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            if (title != null || message != null) {
                Box(Modifier.height(16.dp))
            }
            content()
        }
    }
}

/**
 * Строка-действие внутри [OmnixSheet]: плоская, 56dp, без рамки.
 * [danger] — красный текст, [muted] — приглушённый (отмена). Иконка слева помогает
 * найти действие взглядом; в одной шторке она есть либо у всех действий, либо ни у одного.
 */
@Composable
fun OmnixSheetAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    muted: Boolean = false,
    icon: ImageVector? = null
) {
    val colors = OmnixTheme.colors
    val tint = when {
        danger -> colors.stateError
        muted -> colors.textSecondary
        else -> colors.textPrimary
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .omnixTap(ActionShape, pressedScale = 0.98f, role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OmnixTheme.spacing.md)
    ) {
        icon?.let { Icon(it, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp)) }
        Text(
            text = text,
            style = OmnixTheme.typography.callout,
            color = tint,
            textAlign = TextAlign.Start
        )
    }
}

private val ActionShape = RoundedCornerShape(14.dp)

/** Метка раздела: моноширинный капс, как строка даты на главной. */
@Composable
fun OmnixSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(java.util.Locale.getDefault()),
        style = OmnixMonoLabelStyle,
        color = OmnixTheme.colors.textTertiary,
        modifier = modifier
    )
}
