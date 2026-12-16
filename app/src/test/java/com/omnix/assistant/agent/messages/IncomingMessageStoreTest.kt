package com.omnix.assistant.agent.messages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingMessageStoreTest {

    private val now = 1_800_000_000_000L
    private val sent = mutableListOf<String>()
    private val channel = ReplyChannel { sent.add(it); true }

    private fun store() = IncomingMessageStore()

    @Test
    fun `reposted notification adds only new messages`() {
        val s = store()
        val first = s.onPosted("k1", MessengerApp.TELEGRAM, null, listOf(ParsedMessage("Мама", "Ты где?", now - 2_000)), channel, now)
        assertEquals(1, first.size)
        val second = s.onPosted(
            "k1", MessengerApp.TELEGRAM, null,
            listOf(ParsedMessage("Мама", "Ты где?", now - 2_000), ParsedMessage("Мама", "Позвони 📞", now - 1_000)),
            channel, now
        )
        assertEquals(listOf("Позвони"), second.map { it.text })
        assertEquals(2, s.unheard().size)
    }

    @Test
    fun `important messages come from personal chats, groups are only counted`() {
        val s = store()
        val day = 24L * 60 * 60 * 1000
        s.onPosted("old", MessengerApp.TELEGRAM, null, listOf(ParsedMessage("Батыр", "Старое", now - 9 * day)), channel, now - 9 * day)
        s.onPosted("g1", MessengerApp.TELEGRAM, "Хакатон 2026", listOf(ParsedMessage("Мерген", "Всем привет", now - 5_000)), channel, now)
        val mom = s.onPosted("k1", MessengerApp.WHATSAPP, null, listOf(ParsedMessage("Мама", "Позвони", now - 4_000)), channel, now)
        s.markHeard(mom.map { it.id }) // уже озвученное тоже важно
        s.onPosted("k2", MessengerApp.TELEGRAM, null, listOf(ParsedMessage("Давут", "Директор ждёт в 15:00", now - 3_000)), channel, now)

        val all = s.important(sinceMs = now - 7 * day)
        assertEquals(listOf("Позвони", "Директор ждёт в 15:00"), all.messages.map { it.text })
        assertEquals(1, all.skippedGroups)
        assertEquals(listOf("Давут"), s.important(MessengerApp.TELEGRAM, sinceMs = now - 7 * day).messages.map { it.sender })

        val speech = MessageSpeech.importantChats(all.messages, all.skippedGroups)
        assertTrue(speech, speech.startsWith("Важные сообщения: 2."))
        assertTrue(speech, speech.endsWith("Ещё 1 сообщение в группах — не читаю."))
        assertEquals("Важных сообщений нет.", MessageSpeech.importantChats(emptyList(), 0))
    }

    @Test
    fun `heard and removed`() {
        val s = store()
        val added = s.onPosted("k1", MessengerApp.WHATSAPP, null, listOf(ParsedMessage("Ахмед", "Завтра в 9", 0)), channel, now)
        s.markHeard(added.map { it.id })
        assertTrue(s.unheard().isEmpty())
        assertEquals(1, s.recent().size)

        s.onPosted("k2", MessengerApp.TELEGRAM, null, listOf(ParsedMessage("Мама", "Ты где?", 0)), channel, now)
        s.onRemoved("k2")
        assertTrue(s.unheard().isEmpty())
        assertNull(s.findTarget("мама"))
    }

    @Test
    fun `targets by name and last read chat`() {
        val s = store()
        s.onPosted("k1", MessengerApp.TELEGRAM, null, listOf(ParsedMessage("Мама ❤️", "Ты где?", 0)), channel, now)
        s.onPosted("k2", MessengerApp.WHATSAPP, "Семья", listOf(ParsedMessage("Сердар", "Ужин в 7", 0)), channel, now)

        assertEquals("k1", s.findTarget("маме")?.notificationKey)
        assertEquals("Семья", s.findTarget("семье")?.label)
        assertEquals("k2", s.findTarget("сердару")?.notificationKey)
        assertNull(s.findTarget("маме", MessengerApp.WHATSAPP))
        assertNull(s.findTarget(null))

        s.rememberTarget(s.unheard().first())
        assertEquals("k1", s.findTarget(null)?.notificationKey)
    }

    @Test
    fun `reply dialog lives once and expires`() {
        val s = store()
        val target = ReplyTarget("k1", MessengerApp.TELEGRAM, "Мама")
        s.armReplyDialog(target, nowMs = now, ttlMs = 1_000)
        assertEquals(target, s.peekReplyDialog(now + 500))
        assertNull(s.peekReplyDialog(now + 2_000))
        s.armReplyDialog(target, nowMs = now, ttlMs = 1_000)
        assertEquals(target, s.takeReplyDialog(now))
        assertNull(s.takeReplyDialog(now))
    }

    @Test
    fun `planner picks named chat or last chat`() {
        val s = store()
        s.onPosted("k1", MessengerApp.TELEGRAM, null, listOf(ParsedMessage("Мама", "Ты где?", 0)), channel, now)
        s.onPosted("k2", MessengerApp.WHATSAPP, null, listOf(ParsedMessage("Ахмед", "Ты придёшь?", 0)), channel, now)
        s.rememberTarget(s.unheard().last())
        val planner = MessengerReplyPlanner(s)

        val toMom = planner.plan("маме что скоро буду", null) as MessengerReplyPlanner.Plan.Send
        assertEquals("k1", toMom.target.notificationKey)
        assertEquals("Скоро буду", toMom.message)

        val last = planner.plan("скоро буду", null) as MessengerReplyPlanner.Plan.Send
        assertEquals("k2", last.target.notificationKey)
        assertEquals("Скоро буду", last.message)

        val pronoun = planner.plan("ей ок", null) as MessengerReplyPlanner.Plan.Send
        assertEquals("k2", pronoun.target.notificationKey)
        assertEquals("Ок", pronoun.message)

        assertTrue(planner.plan("маме", null) is MessengerReplyPlanner.Plan.AskText)
        assertTrue(MessengerReplyPlanner(store()).plan("скоро буду", null) is MessengerReplyPlanner.Plan.NoTarget)
    }

    @Test
    fun `name match and text cleanup`() {
        assertTrue(NameMatch.matches("маме", "Мама"))
        assertTrue(NameMatch.matches("мамой", "Мамочка"))
        assertTrue(NameMatch.matches("сердару", "Сердар Мамедов"))
        assertFalse(NameMatch.matches("папе", "Мама"))
        // Имя из речи кириллицей, отправитель письма — латиницей.
        assertTrue(NameMatch.matches("давута", "Dawut"))
        assertTrue(NameMatch.matches("давута", "Davut Annayev"))
        assertTrue(NameMatch.matches("мердана", "merdan.a"))
        assertTrue(NameMatch.matchesExactly("сердара", "Serdar"))
        assertFalse(NameMatch.matches("давута", "David Smith"))
        assertFalse(NameMatch.matches("давута", "Dawlet"))
        assertFalse(NameMatch.matches("мердана", "Merjen"))
        assertEquals("Привет как дела", MessageText.clean("Привет 👋  как дела 😊"))
    }

    @Test
    fun `service notifications are noise`() {
        assertTrue(MessageNoise.isServiceText("WhatsApp", "5 новых сообщений", MessengerApp.WHATSAPP))
        assertTrue(MessageNoise.isServiceText("Мама", "3 new messages", MessengerApp.TELEGRAM))
        assertTrue(MessageNoise.isServiceText("Мама", "Входящий голосовой звонок", MessengerApp.WHATSAPP))
        assertFalse(MessageNoise.isServiceText("Мама", "Купи хлеб", MessengerApp.WHATSAPP))
    }
}
