package com.omnix.assistant.agent.briefing

import com.omnix.assistant.agent.messages.IncomingMessage
import com.omnix.assistant.agent.messages.MessageSpeech
import com.omnix.assistant.agent.reminder.ReminderEntity
import com.omnix.assistant.agent.reminder.ReminderStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Строки брифинга про то, что действительно ждёт пользователя: напоминания на
 * сегодня и непрочитанные сообщения. Чистые функции — проверяются на JVM.
 */
object BriefingLines {

    private const val MAX_REMINDERS = 3
    private const val MAX_SENDERS = 3
    private val TIME = DateTimeFormatter.ofPattern("H:mm")

    /** «Сегодня напоминания: в 18:00 — позвонить маме; в 20:00 — купить хлеб.» или null. */
    fun reminders(all: List<ReminderEntity>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String? {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val endOfDay = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val upcoming = all
            .filter { it.status == ReminderStatus.PENDING && it.triggerAt in nowMs until endOfDay }
            .sortedBy { it.triggerAt }
        if (upcoming.isEmpty()) return null
        val spoken = upcoming.take(MAX_REMINDERS).joinToString("; ") { r ->
            "в ${Instant.ofEpochMilli(r.triggerAt).atZone(zone).toLocalTime().format(TIME)} — ${r.text.trimEnd('.')}"
        }
        val more = upcoming.size - MAX_REMINDERS
        val tail = if (more > 0) " и ещё $more" else ""
        val head = if (upcoming.size == 1) "Сегодня напоминание" else "Сегодня напоминания"
        return "$head: $spoken$tail."
    }

    /** «3 новых сообщения: от Мама, Ахмед.» или null. */
    fun messages(unheard: List<IncomingMessage>): String? {
        if (unheard.isEmpty()) return null
        val senders = unheard.asReversed().map { it.conversation ?: it.sender }.distinct()
        val named = senders.take(MAX_SENDERS).joinToString(", ")
        val more = if (senders.size > MAX_SENDERS) " и других" else ""
        return "${MessageSpeech.countPhrase(unheard.size).replaceFirstChar { it.uppercaseChar() }}: от $named$more."
    }
}
