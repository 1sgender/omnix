package com.omnix.assistant.agent.briefing

import com.omnix.assistant.agent.messages.IncomingMessage
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.reminder.ReminderEntity
import com.omnix.assistant.agent.reminder.ReminderStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class BriefingLinesTest {

    private val zone = ZoneOffset.UTC
    private val morning = LocalDate.of(2026, 12, 11).atTime(8, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val hour = 60 * 60 * 1000L

    @Test
    fun `only today's pending reminders after now`() {
        val all = listOf(
            ReminderEntity(id = 1, text = "Позвонить маме", triggerAt = morning + 10 * hour),
            ReminderEntity(id = 2, text = "Уже было", triggerAt = morning - hour),
            ReminderEntity(id = 3, text = "Завтра", triggerAt = morning + 30 * hour),
            ReminderEntity(id = 4, text = "Сработало", triggerAt = morning + 2 * hour, status = ReminderStatus.FIRED),
            ReminderEntity(id = 5, text = "Купить хлеб.", triggerAt = morning + hour)
        )
        assertEquals(
            "Сегодня напоминания: в 9:00 — Купить хлеб; в 18:00 — Позвонить маме.",
            BriefingLines.reminders(all, morning, zone)
        )
        assertNull(BriefingLines.reminders(all.take(4).drop(1), morning, zone))
    }

    @Test
    fun `unheard messages name the latest chats`() {
        fun msg(id: Long, sender: String, group: String? = null) =
            IncomingMessage(id, "k$sender", MessengerApp.TELEGRAM, sender, group, "текст", morning)
        assertEquals(
            "3 новых сообщения: от Ахмед, Мама.",
            BriefingLines.messages(listOf(msg(1, "Мама"), msg(2, "Мама"), msg(3, "Ахмед")))
        )
        assertEquals("1 новое сообщение: от Семья.", BriefingLines.messages(listOf(msg(1, "Сердар", "Семья"))))
        assertNull(BriefingLines.messages(emptyList()))
    }
}
