package com.omnix.assistant.presentation.chat

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.datastore.preferences.core.edit
import com.omnix.assistant.R
import com.omnix.assistant.domain.files.ChatMessageText
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import com.omnix.assistant.presentation.components.ConfirmationSheet
import com.omnix.assistant.presentation.components.OmnixCloseLineIcon
import com.omnix.assistant.presentation.components.OmnixCopyLineIcon
import com.omnix.assistant.presentation.components.OmnixEditLineIcon
import com.omnix.assistant.presentation.components.OmnixGlobeLineIcon
import com.omnix.assistant.presentation.components.OmnixHairline
import com.omnix.assistant.presentation.components.OmnixRefreshLineIcon
import com.omnix.assistant.presentation.components.OmnixSelectTextLineIcon
import com.omnix.assistant.presentation.components.OmnixShareLineIcon
import com.omnix.assistant.presentation.components.OmnixSheet
import com.omnix.assistant.presentation.components.OmnixSheetAction
import com.omnix.assistant.presentation.components.OmnixTrashLineIcon
import com.omnix.assistant.presentation.design.OmnixSans
import com.omnix.assistant.presentation.design.OmnixTheme
import com.omnix.assistant.presentation.state.ConfirmationRequest

/** Что можно сделать с сообщением: действия, которых нет, — null. */
internal class ChatMessageCallbacks(
    val onEdit: ((Message) -> Unit)?,
    val onSendAgain: ((Message) -> Unit)?,
    val onDelete: (Message) -> Unit
)

/** Слова сообщения, как их видит человек: без служебных блоков файла и фото. */
internal fun Message.visibleText(): String =
    if (role == MessageRole.USER) ChatMessageText.visible(text) else copyableAnswer(text)

/**
 * Меню сообщения (долгое нажатие): скопировать, выделить часть, изменить,
 * поделиться, удалить. Работает из любого места длинного сообщения — листать
 * его до конца ради кнопки «Скопировать» не нужно.
 */
@Composable
internal fun ChatMessageMenu(message: Message, callbacks: ChatMessageCallbacks, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val text = remember(message) { message.visibleText() }
    val links = remember(text) { ChatMessageText.links(text) }
    var selecting by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    if (selecting) {
        SelectTextDialog(text = text, onDismiss = onDismiss)
        return
    }
    if (deleting) {
        ConfirmationSheet(
            request = ConfirmationRequest(
                title = stringResource(R.string.omnix_chat_message_delete_title),
                detail = text.take(DELETE_PREVIEW_CHARS).ifBlank { null },
                confirmLabel = stringResource(R.string.omnix_chat_message_delete),
                cancelLabel = stringResource(R.string.omnix_cancel),
                voiceEnabled = false
            ),
            onConfirm = {
                onDismiss()
                callbacks.onDelete(message)
            },
            onCancel = onDismiss
        )
        return
    }

    OmnixSheet(onDismiss = onDismiss) {
        if (text.isNotBlank()) {
            MessagePreview(text)
            OmnixSheetAction(stringResource(R.string.omnix_chat_copy), icon = OmnixCopyLineIcon, onClick = {
                clipboard.setText(AnnotatedString(text))
                onDismiss()
            })
            OmnixSheetAction(
                stringResource(R.string.omnix_chat_select_text),
                icon = OmnixSelectTextLineIcon,
                onClick = { selecting = true }
            )
        }
        callbacks.onEdit?.let { edit ->
            OmnixSheetAction(stringResource(R.string.omnix_chat_edit), icon = OmnixEditLineIcon, onClick = {
                onDismiss()
                edit(message)
            })
        }
        callbacks.onSendAgain?.let { again ->
            OmnixSheetAction(stringResource(R.string.omnix_chat_send_again), icon = OmnixRefreshLineIcon, onClick = {
                onDismiss()
                again(message)
            })
        }
        links.forEach { link ->
            val host = remember(link) { Uri.parse(link).host ?: link }
            OmnixSheetAction(stringResource(R.string.omnix_chat_open_link, host), icon = OmnixGlobeLineIcon, onClick = {
                onDismiss()
                openLink(context, link)
            })
        }
        if (text.isNotBlank()) {
            OmnixSheetAction(stringResource(R.string.omnix_chat_share), icon = OmnixShareLineIcon, onClick = {
                onDismiss()
                shareText(context, text)
            })
        }
        Box(Modifier.fillMaxWidth().height(OmnixHairline).background(OmnixTheme.colors.border))
        OmnixSheetAction(
            stringResource(R.string.omnix_chat_message_delete),
            danger = true,
            icon = OmnixTrashLineIcon,
            onClick = { deleting = true }
        )
    }
}

/** Начало сообщения над действиями: видно, к чему они относятся, когда лента закрыта шторкой. */
@Composable
private fun MessagePreview(text: String) {
    Text(
        text = text,
        style = OmnixTheme.typography.subheadline,
        color = OmnixTheme.colors.textSecondary,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .padding(top = 12.dp, bottom = 8.dp)
            .fillMaxWidth()
            .background(OmnixTheme.colors.surface, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    )
}

private const val DELETE_PREVIEW_CHARS = 160

private fun openLink(context: Context, link: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun shareText(context: Context, text: String) {
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    runCatching { context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Весь текст сообщения на отдельном экране: выделяется любой кусок. */
@Composable
private fun SelectTextDialog(text: String, onDismiss: () -> Unit) {
    val colors = OmnixTheme.colors
    val closeLabel = stringResource(R.string.omnix_cancel)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.omnix_chat_select_text),
                    style = TextStyle(fontFamily = OmnixSans, fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                CopyButton(text = text, size = 48.dp)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss)
                        .clearAndSetSemantics {
                            contentDescription = closeLabel
                            role = Role.Button
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(OmnixCloseLineIcon, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(20.dp))
                }
            }
            SelectionContainer(modifier = Modifier.weight(1f)) {
                Text(
                    text = text,
                    style = TextStyle(fontFamily = OmnixSans, fontSize = 16.sp, lineHeight = 24.sp),
                    color = colors.textPrimary,
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                )
            }
        }
    }
}
