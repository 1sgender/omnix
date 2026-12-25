package com.omnix.assistant.agent.tools.productivity

import android.content.Context
import com.omnix.assistant.R
import com.omnix.assistant.agent.reminder.DailyReminders
import com.omnix.assistant.agent.reminder.ReminderEntity
import com.omnix.assistant.agent.reminder.ReminderManager
import com.omnix.assistant.agent.reminder.ReminderVoiceCommand
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderVoiceToolTest {

    private val context = mockk<Context> {
        every { getString(R.string.omnix_reminder_today) } returns "сегодня"
        every { getString(R.string.omnix_reminder_tomorrow) } returns "завтра"
        every { getString(R.string.omnix_reminder_voice_none) } returns "Нет активного напоминания"
        every { getString(R.string.omnix_reminder_every_day, any()) } answers { "каждый день ${(args[1] as Array<*>).first()}" }
        every { getString(R.string.omnix_reminder_voice_list, any()) } answers { "Напоминания: ${(args[1] as Array<*>).first()}" }
        every { getString(R.string.omnix_reminder_voice_cancelled, any()) } answers { "Отменил: ${(args[1] as Array<*>).first()}" }
        every { getString(R.string.omnix_reminder_voice_which, any()) } answers { "Какое? ${(args[1] as Array<*>).first()}" }
    }
    private val manager = mockk<ReminderManager>(relaxed = true)
    private val daily = mockk<DailyReminders>(relaxed = true)
    private val tool = ReminderVoiceTool(context, manager, mockk(relaxed = true), mockk(relaxed = true), daily)

    private val water = DailyReminders.Daily("user_1", "Выпить воду", "09:00")

    private fun stored(once: List<ReminderEntity> = emptyList(), everyDay: List<DailyReminders.Daily> = emptyList()) {
        every { manager.active } returns flowOf(once)
        coEvery { daily.active() } returns everyDay
    }

    private suspend fun ask(action: String, about: String = "") = tool.execute(
        buildJsonObject {
            put(ReminderVoiceCommand.ARG_ACTION, action)
            put(ReminderVoiceCommand.ARG_ABOUT, about)
        }
    ).summary

    @Test
    fun `the list names one-time and daily reminders`() = runTest {
        stored(listOf(ReminderEntity(id = 7, text = "Позвонить отцу", triggerAt = System.currentTimeMillis())), listOf(water))

        val answer = ask(ReminderVoiceCommand.ACTION_LIST)

        assertTrue(answer, answer.startsWith("Напоминания: Позвонить отцу (сегодня "))
        assertTrue(answer, answer.endsWith("; Выпить воду (каждый день 09:00)"))
    }

    @Test
    fun `an empty list says so`() = runTest {
        stored()
        assertEquals("Нет активного напоминания", ask(ReminderVoiceCommand.ACTION_LIST))
    }

    @Test
    fun `a daily reminder is cancelled by the same request`() = runTest {
        stored(listOf(ReminderEntity(id = 7, text = "Позвонить отцу", triggerAt = System.currentTimeMillis())), listOf(water))

        assertEquals("Отменил: Выпить воду (каждый день 09:00)", ask(ReminderVoiceCommand.ACTION_CANCEL, "про воду"))

        coVerify(exactly = 1) { daily.cancel("user_1") }
        coVerify(exactly = 0) { manager.cancel(any()) }
    }

    @Test
    fun `an unclear cancel asks instead of guessing`() = runTest {
        stored(listOf(ReminderEntity(id = 7, text = "Позвонить отцу", triggerAt = System.currentTimeMillis())), listOf(water))

        assertTrue(ask(ReminderVoiceCommand.ACTION_CANCEL).startsWith("Какое? Позвонить отцу"))

        coVerify(exactly = 0) { daily.cancel(any()) }
        coVerify(exactly = 0) { manager.cancel(any()) }
    }
}
