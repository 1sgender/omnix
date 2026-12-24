package com.omnix.assistant.agent.journal

import com.omnix.assistant.agent.journal.JournalVoiceCommand.Command
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class JournalTest {

    private val zone: ZoneId = ZoneOffset.UTC
    /** 2026-12-10 09:00 UTC. */
    private val morning = LocalDate.of(2026, 12, 10).atTime(9, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val hour = 60 * 60 * 1000L

    @Test
    fun `voice commands`() {
        assertEquals(Command.Add("встретился с Ахмедом"), JournalVoiceCommand.parse("Запиши в дневник: встретился с Ахмедом"))
        assertEquals(Command.Add("купил подарок маме"), JournalVoiceCommand.parse("в дневник купил подарок маме"))
        assertEquals(Command.Add(""), JournalVoiceCommand.parse("запиши в дневник"))
        assertEquals(Command.Add("met Aman"), JournalVoiceCommand.parse("add to my journal met Aman"))
        assertEquals(Command.Read(false), JournalVoiceCommand.parse("что я сегодня делал?"))
        assertEquals(Command.Read(false), JournalVoiceCommand.parse("итог дня"))
        assertEquals(Command.Read(true), JournalVoiceCommand.parse("что я делал вчера"))
        assertEquals(Command.Read(true), JournalVoiceCommand.parse("дневник за вчера"))
        assertEquals(Command.DeleteLast, JournalVoiceCommand.parse("удали последнюю запись в дневнике"))
        assertNull(JournalVoiceCommand.parse("запиши номер телефона"))
        assertNull(JournalVoiceCommand.parse("что я делал бы без тебя"))
    }

    @Test
    fun `store keeps entries per day and survives reload`() {
        val storage = JournalStorage.InMemory()
        val store = JournalStore(storage)
        store.add("Встретился с Ахмедом", morning)
        store.add("Обед", morning + 3 * hour)
        store.add("Вчерашнее", morning - 24 * hour)

        val reloaded = JournalStore(storage)
        assertEquals(listOf("Встретился с Ахмедом", "Обед"), reloaded.forDay(LocalDate.of(2026, 12, 10), zone).map { it.text })
        assertEquals(1, reloaded.forDay(LocalDate.of(2026, 12, 9), zone).size)
        assertEquals("Обед", reloaded.removeLast()?.text)
        assertEquals(2, JournalStore(storage).count())
    }

    @Test
    fun `a copy brings the diary back without duplicates and without losing new entries`() {
        val old = JournalStore(JournalStorage.InMemory())
        old.add("Встретился с Ахмедом", morning)
        old.add("Обед", morning + 3 * hour)
        val storage = JournalStorage.InMemory()
        val store = JournalStore(storage)
        store.add("Обед", morning + 3 * hour)
        store.add("Вечером", morning + 9 * hour)
        repeat(2) { store.merge(old.export()!!) }
        store.add("Ночью", morning + 10 * hour)
        assertEquals(
            listOf("Встретился с Ахмедом", "Обед", "Вечером", "Ночью"),
            JournalStore(storage).forDay(LocalDate.of(2026, 12, 10), zone).map { it.text }
        )
        store.clear()
        store.add("Новое", morning)
        assertEquals(1, JournalStore(storage).count())
        store.clear()
        assertNull(store.export())
    }

    @Test
    fun `old entries are dropped`() {
        val store = JournalStore(JournalStorage.InMemory())
        store.add("давно", morning - 100 * 24 * hour)
        store.add("сегодня", morning)
        assertEquals(1, store.count())
    }

    @Test
    fun `promise with time becomes a reminder offer`() {
        val promise = JournalPromises.reminderFor("обещал позвонить Ахмеду в 18:00", morning, zone)
        assertNotNull(promise)
        assertEquals(morning + 9 * hour, promise!!.triggerAt)
        assertEquals("Записал. Напомнить сегодня в 18:00?", JournalSpeech.added(promise, morning, zone))
        assertNull(JournalPromises.reminderFor("встретился с Ахмедом в 18:00", morning, zone))
        assertNull(JournalPromises.reminderFor("обещал позвонить Ахмеду", morning, zone))
    }

    @Test
    fun `day summary`() {
        val entries = listOf(
            JournalEntry(1, morning, "Встретился с Ахмедом"),
            JournalEntry(2, morning + 4 * hour, "Надо купить билеты.")
        )
        val text = JournalSpeech.day(entries, yesterday = false, zone = zone)
        assertEquals(
            "Сегодня 2 записи. В 9:00 — Встретился с Ахмедом. В 13:00 — Надо купить билеты. Не забудьте: Надо купить билеты.",
            text
        )
        assertTrue(JournalSpeech.day(emptyList(), yesterday = true, zone = zone).startsWith("За вчера"))
    }
}
