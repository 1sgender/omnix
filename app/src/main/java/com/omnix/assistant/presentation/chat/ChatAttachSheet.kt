package com.omnix.assistant.presentation.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.presentation.components.OmnixCameraLineIcon
import com.omnix.assistant.presentation.components.OmnixDocumentLineIcon
import com.omnix.assistant.presentation.components.OmnixImageLineIcon
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixSheetAction
import com.omnix.assistant.presentation.components.omnixArrive
import com.omnix.assistant.presentation.components.omnixTap
import com.omnix.assistant.presentation.design.OmnixTheme

/** Что приложить к сообщению. Вместо системного меню, которое закрывало собой переписку (26.12). */
@Composable
internal fun ChatAttachSheet(
    onDismiss: () -> Unit,
    onTakePhoto: () -> Unit,
    onPickPhoto: () -> Unit,
    onPickFile: () -> Unit
) {
    val sources = listOf(
        AttachSource(OmnixCameraLineIcon, stringResource(R.string.omnix_chat_attach_camera), onTakePhoto),
        AttachSource(OmnixImageLineIcon, stringResource(R.string.omnix_chat_attach_photo), onPickPhoto),
        AttachSource(OmnixDocumentLineIcon, stringResource(R.string.omnix_chat_attach_file), onPickFile)
    )
    OmnixSheet(onDismiss = onDismiss, title = stringResource(R.string.omnix_chat_attach)) {
        if (LocalDensity.current.fontScale > MAX_TILE_FONT_SCALE) {
            // Крупный шрифт: подпись не поместится в плитку, поэтому строки.
            sources.forEach { source ->
                OmnixSheetAction(text = source.label, icon = source.icon, onClick = { onDismiss(); source.onPick() })
            }
        } else {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                sources.forEachIndexed { index, source ->
                    AttachTile(source, delayMs = index * TILE_STEP_MS) { onDismiss(); source.onPick() }
                }
            }
        }
    }
}

private class AttachSource(val icon: ImageVector, val label: String, val onPick: () -> Unit)

@Composable
private fun RowScope.AttachTile(source: AttachSource, delayMs: Int, onClick: () -> Unit) {
    val colors = OmnixTheme.colors
    Column(
        modifier = Modifier
            .weight(1f)
            .omnixArrive(delayMs = delayMs)
            .omnixTap(TileShape, pressedScale = 0.95f, role = Role.Button, onClick = onClick)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.border), TileShape)
            .padding(horizontal = 6.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier.size(52.dp).background(colors.actionPrimary, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(source.icon, contentDescription = null, tint = colors.onActionPrimary, modifier = Modifier.size(24.dp))
        }
        Text(
            text = source.label,
            style = OmnixTheme.typography.callout.copy(fontWeight = FontWeight.Medium),
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

private val TileShape = RoundedCornerShape(20.dp)
private const val TILE_STEP_MS = 40
private const val MAX_TILE_FONT_SCALE = 1.4f
