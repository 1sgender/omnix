package com.omnix.assistant.presentation.chat

import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.omnix.assistant.R
import com.omnix.assistant.agent.reminder.ReminderEntity
import com.omnix.assistant.agent.reminder.ReminderLabels
import com.omnix.assistant.agent.reminder.ReminderStatus
import com.omnix.assistant.presentation.components.OmnixAlarmLineIcon
import com.omnix.assistant.presentation.components.OmnixIconTile
import com.omnix.assistant.presentation.components.OmnixPresence
import com.omnix.assistant.presentation.components.OmnixSecondaryButton
import com.omnix.assistant.presentation.components.OmnixTextButton
import com.omnix.assistant.presentation.components.omnixCard
import com.omnix.assistant.presentation.design.OmnixTheme
import java.time.Instant
import java.time.ZoneId

/**
 * Карточка в ленте чата после «напомни…»: будильник, когда прозвенит, текст
 * и кнопки «Изменить» / «Отменить».
 * Показывает живое состояние записи: отменённое или выполненное напоминание
 * остаётся в ленте без кнопок. [reminder] null — запись удалили из списка.
 */
@Composable
internal fun ReminderCard(
    reminder: ReminderEntity?,
    onEdit: (hour: Int, minute: Int) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = OmnixTheme.colors
    val context = LocalContext.current
    val waiting = reminder != null && reminder.status == ReminderStatus.PENDING
    val tail = when {
        reminder == null || reminder.status == ReminderStatus.CANCELLED ->
            stringResource(R.string.omnix_reminder_status_cancelled)
        reminder.status == ReminderStatus.DONE -> stringResource(R.string.omnix_reminder_done)
        else -> ReminderLabels.whenText(context, reminder.triggerAt)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .omnixCard()
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            OmnixIconTile(OmnixAlarmLineIcon, tint = if (waiting) colors.textPrimary else colors.textTertiary)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = reminder?.text ?: stringResource(R.string.omnix_reminder_label),
                    style = OmnixTheme.typography.callout,
                    color = if (waiting) colors.textPrimary else colors.textSecondary
                )
                Text(
                    text = tail.replaceFirstChar { it.uppercase() },
                    style = OmnixTheme.typography.caption,
                    color = colors.textSecondary
                )
            }
        }
        OmnixPresence(reminder.takeIf { waiting }) { planned ->
            Row(
                modifier = Modifier.padding(top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OmnixSecondaryButton(
                    text = stringResource(R.string.omnix_reminder_edit),
                    onClick = {
                        val at = Instant.ofEpochMilli(planned.triggerAt).atZone(ZoneId.systemDefault())
                        TimePickerDialog(
                            context,
                            { _, hour, minute -> onEdit(hour, minute) },
                            at.hour,
                            at.minute,
                            DateFormat.is24HourFormat(context)
                        ).show()
                    }
                )
                OmnixTextButton(text = stringResource(R.string.omnix_reminder_cancel), onClick = onCancel)
            }
        }
    }
}
