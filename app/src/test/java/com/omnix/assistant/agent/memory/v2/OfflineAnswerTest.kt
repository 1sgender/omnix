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
    private fun answer(text: String, before: String? = null) = runBlocking { memory.answerOffline(text, if (before == null) text else "$before\n$text") }

    private fun known(question: String, vararg expected: String, past: Boolean = false, before: String? = null) {
        val answer = answer(question, before)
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

    /** Аудит 25.12: на «как приготовить плов» звучало «любит зелёный чай», на «где он жил раньше» — про ключи. */
    @Test
    fun `a shared theme is not an answer`() {
        say("Я люблю зелёный чай")
        say("Я каждый день в 9 утра пью витамины")
        answer("запомни, что запасные ключи от дома у Мурата")
        answer("запомни, что моя машина стоит на парковке у рынка")
        listOf(
            "как приготовить плов", "Как мне приготовить чай?", "что поесть на ужин?", "сколько стоит машина", "а где он жил раньше",
            "где купить дом?", "какая столица Австралии?", "как пить витамины?"
        ).forEach { assertNull("$it → ${answer(it)}", answer(it)) }
        assertNull(answer("а где он жил раньше", before = "где живёт мой брат"))
        assertNull(answer("а сколько ему лет?", before = "где запасные ключи"))

        known("у кого запасные ключи", "Мурат")
        known("где стоит моя машина?", "парковке")
    }

    /** Признак из прошлого вопроса на этот не переносится: «он» — не я, а «где» — не «как зовут». */
    @Test
    fun `a follow-up is about the same thing but not the same question`() {
        say("Я живу в Мары")
        answer("запомни, что моего брата зовут Мурад")
        assertNull(answer("а где он живёт?", before = "Где я живу?"))
        assertNull(answer("а где он живёт?", before = "Как зовут моего брата?"))
        known("а где они лежат?".also { answer("запомни, что ключи от дачи лежат под ковриком") }, "ковриком", before = "где ключи от дачи")
    }

    @Test
    fun `switched off memory stays silent`() {
        val off = OmniMemory2(InMemoryMemoryStore(), preferences = { MemoryPreferences(enabled = false) })
        assertNull(runBlocking { off.answerOffline("запомни, что ключи у Мурата") })
    }
}
