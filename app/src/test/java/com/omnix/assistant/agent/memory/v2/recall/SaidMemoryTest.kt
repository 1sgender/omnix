package com.omnix.assistant.agent.memory.v2.recall

import com.omnix.assistant.domain.chat.FollowUp
import com.omnix.assistant.domain.models.Message
import com.omnix.assistant.domain.models.MessageRole
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SaidMemoryTest {
    private class Log(var said: MutableList<SaidTurn> = mutableListOf()) : SaidLog {
        override suspend fun turns() = said.toList()
        override suspend fun stamp() = "${said.size}:${said.lastOrNull()?.id}"
        override suspend fun existing(ids: Set<Long>) = said.map { it.id }.filterTo(HashSet()) { it in ids }
    }

    private class Storage(var stored: List<HiddenSpan>? = emptyList()) : HiddenStorage {
        override fun load() = stored
        override fun save(spans: List<HiddenSpan>) {
            stored = spans
        }
    }

    private val log = Log()
    private val storage = Storage()
    private val hidden = HiddenMemory(storage)
    private val memory = SaidMemory(log, hidden, nowMs = { DAY * 40 })
    private val budget = RecallBudget(800, 400)

    private fun say(text: String, byUser: Boolean = true): SaidTurn {
        val id = log.said.size + 1L
        return SaidTurn(id, id / 10, DAY * 30 + id * 60_000, text, byUser).also { log.said += it }
    }

    private suspend fun recall(question: String) = memory.recall(question, emptySet(), budget, budget)

    private fun requests(answer: (String) -> String?) = MemoryRequests(memory, hidden, { answer(it) })

    @Test
    fun `finds what was said in another talk`() = runTest {
        say("Мы с женой летим в Стамбул двенадцатого марта")
        say("Собаку зовут Рекс, ему восемь лет")
        say("Какая сегодня погода?")
        assertTrue(recall("Напомни, когда мы летим в Стамбул?").cloud.contains("двенадцатого марта"))
        assertTrue(recall("Как зовут мою собаку?").cloud.contains("Рекс"))
        assertEquals("", recall("Сколько будет два плюс два?").cloud)
    }

    /** Скриншот 26.12: на «привет» нашлось старое «напиши Осману привет, я приду», и модель ответила им. */
    @Test
    fun `a greeting does not bring back an old message`() = runTest {
        say("Напиши Осману привет, я приду")
        say("Мой брат живёт в Мары")
        for (greeting in listOf("привет", "Привет!", "Омни, привет", "привет, как дела?", "salam", "спасибо")) {
            assertEquals(greeting, SaidExcerpts(), recall(greeting))
        }
        val found = recall("Привет, где живёт мой брат?").cloud
        assertTrue(found, found.contains("Мары") && !found.contains("Осману"))
        assertTrue(recall("Что я писал Осману?").cloud.contains("я приду"))
    }

    @Test
    fun `a question about him is searched with the question before it`() = runTest {
        say("Мой брат раньше жил в Мары")
        say("Какая сегодня погода?")
        val history = listOf(Message(role = MessageRole.USER, text = "Где живёт мой брат?"))
        val question = "а где он жил раньше?"
        val found = memory.recall(question, emptySet(), budget, budget, about = FollowUp.searchText(question, history))
        assertTrue(found.cloud, found.cloud.contains("Мары"))
    }

    private suspend fun told(question: String, before: String? = null) =
        memory.told(question, if (before == null) question else "$before\n$question").map { it.text }

    /** Аудит 25.12: про переезд брата рассказали в чате, а без связи «где живёт мой брат» отвечало ошибкой. */
    @Test
    fun `without the cloud the person's own words answer`() = runTest {
        say("Мой брат Мурад переехал из Мары в Ашхабад")
        say("Хорошо, запомнил: брат живёт в Ашхабаде", byUser = false)
        say("где живёт мой брат")
        say("Моя мама живёт в Теджене")
        say("Мой брат переехал в Туркменабад на прошлой неделе")
        assertEquals(listOf("Мой брат переехал в Туркменабад на прошлой неделе"), told("где живёт мой брат"))
        assertEquals(
            listOf("Мой брат Мурад переехал из Мары в Ашхабад", "Мой брат переехал в Туркменабад на прошлой неделе"),
            told("а где он жил раньше", before = "где живёт мой брат")
        )
        assertEquals(listOf("Моя мама живёт в Теджене"), told("Где живёт моя мама?"))

        say("Мой друг Мерген живёт в Мары")
        assertEquals("другой человек", emptyList<String>(), told("где живёт мой друг Аман"))
        assertEquals(listOf("Мой друг Мерген живёт в Мары"), told("где живёт мой друг Мерген"))
    }

    /** Модели, которая отсеяла бы лишнее, нет: лучше промолчать, чем ответить невпопад. */
    @Test
    fun `without the cloud nothing is quoted by theme alone`() = runTest {
        say("Мой брат переехал в Мары")
        say("Люблю готовить плов по выходным")
        say("Моя зарплата 14 тысяч манат")
        say("Моей собаке восемь лет")
        listOf(
            "где живёт моя сестра", "как приготовить плов", "как мне приготовить плов", "где живёт президент", "а где он жил раньше",
            "сколько лет моему брату", "какая у меня зарплата", "какая столица Австралии?", "позвони брату", "кто такой Илон Маск"
        ).forEach { assertEquals(it, emptyList<String>(), told(it)) }
        assertEquals(emptyList<String>(), told("сколько ему лет", before = "кто такой Илон Маск"))
        assertEquals(listOf("Моей собаке восемь лет"), told("сколько лет моей собаке?"))
    }

    @Test
    fun `a follow-up about money is not answered with the same quote again`() = runTest {
        say("Моя зарплата 14 тысяч манат")
        val history = listOf(Message(role = MessageRole.USER, text = "Напомни, какая у меня зарплата?"))
        val question = "а это много?"
        val found = memory.recall(question, emptySet(), budget, budget, about = FollowUp.searchText(question, history))
        assertEquals("", found.cloud)
        assertNull(found.quote)
    }

    @Test
    fun `a reminder is not a question to memory`() {
        listOf("напомни мне завтра в 9 принять таблетки", "напомни купить хлеб", "напомни про встречу в пять", "напомни, что завтра собрание")
            .forEach { assertFalse(it, RecallQuestion.of(it).asksToRecall) }
        listOf("напомни, где я живу", "напомни мне, что я говорил про отпуск", "напомни, как зовут моего врача", "ты помнишь мой адрес?")
            .forEach { assertTrue(it, RecallQuestion.of(it).asksToRecall) }
    }

    @Test
    fun `money and health never reach the cloud text and the phone answers itself`() = runTest {
        say("Моя зарплата 14 тысяч манат")
        val found = recall("Напомни, какая у меня зарплата?")
        assertEquals("", found.cloud)
        assertTrue(found.localOnly.contains("14 тысяч"))
        assertEquals("Моя зарплата 14 тысяч манат", found.quote?.text)
    }

    @Test
    fun `forgotten words disappear everywhere and nothing is deleted`() = runTest {
        say("Я живу на Парахате 7, дом 12, и работаю в Hiňlen")
        say("Понял, вы живёте на Парахате 7, дом 12", byUser = false)
        val turn = say("Забудь мой адрес")
        val done = requests { """{"kind":"forget","scope":"parts","lines":[{"n":1,"hide":["на Парахате 7, дом 12"]}]}""" }.handle(turn)
        assertEquals(HandledRequest(RequestKind.FORGET, complete = true, found = true), done)
        val after = recall("Напомни, где я живу?")
        assertFalse(after.cloud, after.cloud.contains("Парахат"))
        assertTrue(recall("Напомни, где я работаю?").cloud.contains("Hiňlen"))
        assertEquals(3, log.said.size)
        hidden.restore(turn.id)
        assertTrue(recall("Напомни, где я живу?").cloud.contains("Парахате 7"))
    }

    @Test
    fun `on hold until allowed again`() = runTest {
        say("Наш бюджет на ремонт кухни — пять тысяч")
        requests { """{"kind":"hold","scope":"parts","lines":[{"n":1,"hide":["пять тысяч"]}]}""" }.handle(say("Пока не используй бюджет на ремонт"))
        assertFalse(recall("Напомни, какой у нас бюджет на ремонт?").let { it.cloud + it.localOnly }.contains("пять тысяч"))
        val released = requests { """{"kind":"release","scope":"parts","lines":[],"release":[1]}""" }.handle(say("Можешь снова использовать"))
        assertEquals(HandledRequest(RequestKind.RELEASE, complete = true, found = true), released)
        assertTrue(recall("Напомни, какой у нас бюджет на ремонт?").let { it.cloud + it.localOnly }.contains("пять тысяч"))
    }

    @Test
    fun `without internet the phone hides the sentence and asks the AI later`() = runTest {
        say("Мою собаку зовут Рекс. Живу я в Мары")
        val turn = say("Забудь, как зовут мою собаку")
        requests { null }.handle(turn)
        assertTrue(hidden.spans.value.all { it.rough })
        assertFalse(recall("Как зовут мою собаку?").cloud.contains("Рекс"))
        assertTrue(recall("Напомни, где я живу?").cloud.contains("Мары"))
        requests { """{"kind":"forget","scope":"parts","lines":[]}""" }.refine()
        assertTrue(hidden.spans.value.none { it.rough })
        assertFalse(recall("Как зовут мою собаку?").cloud.contains("Рекс"))
    }

    @Test
    fun `not a memory request changes nothing`() = runTest {
        say("Я люблю чай")
        assertNull(requests { """{"kind":"none"}""" }.handle(say("Удали заметку про чай")))
        assertNull(requests { error("не спрашивать") }.handle(say("Не забудь купить чай")))
        assertNull(requests { error("не спрашивать") }.handle(say("Удали всё, что ты обо мне помнишь")))
        assertTrue(hidden.spans.value.isEmpty())
    }

    @Test
    fun `unreadable list of hidden words turns recall off and is not overwritten`() = runTest {
        storage.stored = null
        say("Собаку зовут Рекс")
        assertEquals("", recall("Как зовут мою собаку?").cloud)
        requests { null }.handle(say("Забудь про собаку"))
        assertNull(storage.stored)
        assertNull(hidden.facts())
        hidden.forgetTalks()
        assertNotNull(storage.stored)
        assertTrue(recall("Как зовут мою собаку?").cloud.contains("Рекс"))
    }

    @Test
    fun `deleted messages leave no words in the hidden list`() = runTest {
        say("Мой код от подъезда 4512")
        requests { """{"kind":"forget","scope":"parts","lines":[{"n":1,"hide":["4512"]}]}""" }.handle(say("Забудь код от подъезда"))
        assertTrue(hidden.spans.value.any { it.quote == "4512" })
        log.said.clear()
        memory.turns()
        assertTrue(hidden.spans.value.isEmpty())
    }

    @Test
    fun `a year of talks is searched fast enough for a phone`() = runTest {
        val words = "дом работа отпуск машина кухня ремонт встреча ужин подарок билет поезд город друг книга фильм врач школа погода музыка чай".split(' ')
        repeat(6_000) { i -> say("Сегодня ${words[i % 20]} и ${words[i * 7 % 20]} номер $i, потом ${words[i * 13 % 20]} и ещё ${words[i * 3 % 20]}", i % 2 == 0) }
        val first = time { memory.prepare() }
        say("Какая погода?")
        val next = time { recall("Напомни, что я говорил про отпуск номер 4242?") }
        say("Спасибо")
        val warm = time { recall("Напомни, что я говорил про машину номер 1717?") }
        println("@P first=$first next=$next warm=$warm ms")
        assertTrue("первый разбор $first мс", first < 6_000)
        assertTrue("следующая реплика $next мс", next < 1_500)
    }

    private suspend fun time(block: suspend () -> Unit): Long {
        val from = System.nanoTime()
        block()
        return (System.nanoTime() - from) / 1_000_000
    }

    private companion object {
        const val DAY = 86_400_000L
    }
}
