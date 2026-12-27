package com.omnix.assistant.presentation.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.omnix.assistant.R
import com.omnix.assistant.core.license.AiReserve
import com.omnix.assistant.core.license.QuotaResetUnit
import com.omnix.assistant.core.license.ReserveNote
import com.omnix.assistant.core.license.ResetWait

/** Запас ответов словами: сколько осталось и когда пополнится. */
@Composable
internal fun reserveText(reserve: AiReserve): String {
    val wait = reserve.refill?.let { waitText(it) }
    return when {
        wait == null -> stringResource(R.string.omnix_reserve_left, reserve.percent)
        reserve.empty -> stringResource(R.string.omnix_reserve_empty, wait)
        else -> stringResource(R.string.omnix_reserve_left_wait, reserve.percent, wait)
    }
}

/** То же для самой умной модели: на неё запаса может не хватать, хотя простые ответы ещё есть. */
@Composable
internal fun strongReserveText(reserve: AiReserve): String {
    if (reserve.strong) return reserveText(reserve)
    val wait = reserve.refill?.let { waitText(it) } ?: return stringResource(R.string.omnix_reserve_strong_off)
    return stringResource(R.string.omnix_reserve_strong_wait, wait)
}

/** Строка под ответом, после которого запас стал мал или кончился. */
@Composable
internal fun reserveNoteText(note: ReserveNote): String {
    val wait = waitText(note.refill)
    return if (note.empty) {
        stringResource(R.string.omnix_reserve_note_empty, wait)
    } else {
        stringResource(R.string.omnix_reserve_note_low, note.percent, wait)
    }
}

/** «через 3 часа», «через 2 дня». */
@Composable
private fun waitText(wait: ResetWait): String = pluralStringResource(
    if (wait.unit == QuotaResetUnit.HOURS) R.plurals.omnix_reserve_wait_hours else R.plurals.omnix_reserve_wait_days,
    wait.amount,
    wait.amount
)
