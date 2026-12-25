package com.omnix.assistant.agent.memory.v2

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Аудит 24.12: без сервера и «запомни …», и вопрос о записанном отвечали «нет соединения». */
class OfflineAnswerTest {

    private var now = 1_797_336_000_000L
    private val memory = OmniMemory2(InMemoryMemoryStore(), nowMs = { now })

    private fun say(text: String) = runBlocking { memory.processTurn(text, emptyList()); now += 60_000 }
    private fun answer(text: String) = runBlocking { memory.answerOffline(text) }

    private fun known(question: String, vararg expected: String, past: Boolean = false) {
        val answer = answer(question)
        assertTrue("$question → $answer", answer is OfflineAnswer.Known)
        val all = (answer as OfflineAnswer.Known).facts.joinToString("; ").lowercase()
        for (part in expected) assertTrue("$question → $all", part.lowercase() in all)
        assertEquals("$question → $answer", past, answer.past)
    }

    @Test
    fun `an order to remember is carried out without the cloud`() {
        assertEquals(OfflineAnswer.Remembered("ключи от дачи у Мурата"), answer("Запомни, что ключи от дачи у Мурата."))
        known("у кого ключи от дачи?", "Мурат")
        known("Где ключи от дачи", "Мурат")
        assertEquals(OfflineAnswer.Remembered("the spare key is under the mat"), answer("Remember that the spare key is under the mat"))
    }

    /** Реплика уже прошла обычный разбор памяти: второй раз то же самое не записывается. */
    @Test
    fun `the same words are not stored twice`() {
        say("Запомни, что ключи от дачи у Мурата")
        val before = runBlocking { memory.store.count(MemoryStore.ALL_STATUSES) }
        assertEquals(1, before)
        assertEquals(OfflineAnswer.Remembered("ключи от дачи у Мурата"), answer("Запомни, что ключи от дачи у Мурата"))
        assertEquals(1, runBlocking { memory.store.count(MemoryStore.ALL_STATUSES) })
    }

    @Test
    fun `a question about the person is answered from the record`() {
        say("Меня зовут Аман")
        say("Я живу в Мары")
        say("Маму зовут Айна")
        known("Как меня зовут?", "Аман")
        known("Где я живу?", "Мары")
        known("Как зовут мою маму?", "Айна")
    }

    @Test
    fun `the past is not told as the present`() {
        say("Я живу в Мары")
        say("Я переехал в Ашхабад")
        known("Где я живу?", "Ашхабад")
        known("Где я жил раньше?", "Мары", past = true)
    }

    /** Ответить городом самого человека на вопрос о другом — хуже, чем промолчать. */
    @Test
    fun `a question about someone else is never answered with facts about the person`() {
        say("Я живу в Мары")
        say("Я переехал в Ашхабад")
        listOf(
            "Где он живёт?", "А где он жил раньше?", "Где живёт мой брат?", "Где она живёт?", "Где живёт Мурад?",
            "Where does he live?", "Where does my brother live?", "Ol nirede ýaşaýar?", "O nerede yaşıyor?"
        ).forEach { assertNull("$it → ${answer(it)}", answer(it)) }

        answer("Запомни, что моего брата зовут Мурад и он живёт в Туркменабаде")
        say("Мой брат переехал в Мары")
        known("Где живёт мой брат?", "Туркменабад")
        known("Как зовут моего брата?", "Мурад")
        known("Где я живу?", "Ашхабад")
    }

    @Test
    fun `unrelated questions and plain talk get no answer`() {
        say("Меня зовут Аман")
        say("Я живу в Мары")
        answer("запомни, что ключи от дачи у Мурата")
        listOf(
            "Какая столица Франции?", "Что такое фотосинтез?", "Расскажи анекдот", "Где находится Эйфелева башня?",
            "Сколько стоит дача в Ашхабаде?", "Когда мой день рождения?", "Спасибо"
        ).forEach { assertNull("$it → ${answer(it)}", answer(it)) }
    }

    @Test
    fun `switched off memory stays silent`() {
        val off = OmniMemory2(InMemoryMemoryStore(), preferences = { MemoryPreferences(enabled = false) })
        assertNull(runBlocking { off.answerOffline("запомни, что ключи у Мурата") })
    }
}
