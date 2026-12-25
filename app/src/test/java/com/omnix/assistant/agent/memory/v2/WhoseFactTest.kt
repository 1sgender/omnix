package com.omnix.assistant.agent.memory.v2

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Аудит 25.12: «мой брат переехал из Мары в Ашхабад» записывалось как переезд самого пользователя. */
class WhoseFactTest {

    private fun facts(text: String): List<FactCandidate> =
        (MemoryExtractionEngine().extractFast(text) as? ExtractionResult.Facts)?.candidates.orEmpty()

    private fun own(text: String) = facts(text).filter { it.subject == Subjects.USER && it.predicate != Predicates.NOTE }

    @Test
    fun `what is said about someone else is not written about the person`() {
        listOf(
            "Мой брат переехал из Мары в Ашхабад", "мой брат переехал в ашхабад", "Моя сестра недавно переехала в Дашогуз",
            "Он переехал в Мары", "Они переехали в Мары", "Родители переехали в Мары", "Мурад переехал в Ашхабад",
            "мурад уже переехал в ашхабад", "Айна переехала в Мары", "Мой друг Сердар переехал в Мары", "Вчера Мурад с женой переехал в Мары",
            "У меня есть друг, который переехал в Мары", "Мой брат уволился и переехал в Мары", "Моего брата зовут Мурад, раньше он жил в Мары",
            "Моего брата зовут Мурад, раньше жил в Мары", "Папа раньше жил в Мары", "Мой начальник решил продать машину",
            "Мурад решил купить машину", "Мой брат уволился", "Мой брат по профессии врач", "Мурад по профессии врач",
            "Мой брат каждый день бегает в парке", "Каждый день мама звонит бабушке", "Жена намерена купить машину",
            "Doganym her gün ylgaýar", "Maryda ýaşaýan doganym bar", "Мой старший брат переехал в Мары", "Наш сосед переехал в Мары"
        ).forEach { assertEquals(it, emptyList<FactCandidate>(), own(it)) }
    }

    @Test
    fun `what the person says about themselves is still kept`() {
        val moved = mapOf(
            "Я переехал в Мары" to "Мары", "переехал в мары" to "Мары", "Недавно переехал в Мары" to "Мары",
            "Вчера переехала в Мары" to "Мары", "Мы с женой переехали в Мары" to "Мары", "Я с братом переехал в Мары" to "Мары",
            "Два года назад переехал в Мары" to "Мары", "Пять лет назад переехал в Мары" to "Мары", "Летом переехал в Мары" to "Мары",
            "В прошлом году переехал в Мары" to "Мары", "После долгих раздумий переехал в Мары" to "Мары",
            "Жена родила, переехали в Мары" to "Мары", "Мой брат живёт в Дашогузе, а я переехал в Мары" to "Мары",
            "Уже переехали в Мары" to "Мары", "Я уволился и переехал в Мары" to "Мары", "Меня зовут Аман, переехал в Мары" to "Мары",
            "5 мая переехала в Мары" to "Мары", "Мой брат уволился, а я переехал в Мары" to "Мары"
        )
        moved.forEach { (said, place) ->
            assertTrue("$said → ${own(said)}", own(said).any { it.predicate == Predicates.LIVES_IN && it.obj == place })
        }
        mapOf(
            "Я решил купить машину" to Predicates.DECISION, "Долго думал и решил купить машину" to Predicates.DECISION,
            "Я уволился" to Predicates.WORKS_AT, "По профессии врач" to Predicates.WORKS_AS, "Моя профессия — врач" to Predicates.WORKS_AS,
            "Каждый день пью кофе" to Predicates.HABIT, "чай каждый день пью" to Predicates.HABIT, "по утрам бегаю с братом" to Predicates.HABIT,
            "Собираюсь купить машину" to Predicates.WANTS, "Намерен поступить в магистратуру" to Predicates.GOAL,
            "her gün ylgaýaryn" to Predicates.HABIT, "men Maryda ýaşaýan" to Predicates.LIVES_IN
        ).forEach { (said, predicate) -> assertTrue("$said → ${own(said)}", own(said).any { it.predicate == predicate }) }
    }

    /** «Запомни» — просьба: половина сказанного не может пропасть. */
    @Test
    fun `an order to remember keeps the part the rules did not understand`() {
        val said = facts("Запомни, что моего брата зовут Мурад и он живёт в Мары")
        assertTrue("$said", said.any { it.subject == Subjects.person("brother") && it.obj == "Мурад" })
        assertTrue("$said", said.any { it.predicate == Predicates.NOTE && it.obj == "моего брата зовут Мурад и он живёт в Мары" })
        assertEquals(listOf(Predicates.LIVES_IN), facts("Запомни, что я живу в Мары").map { it.predicate })
        assertEquals(listOf(Predicates.NOTE), facts("Запомни, что мой брат переехал в Ашхабад").map { it.predicate })
    }

    /** Модель на телефоне любой факт приписывает пользователю: рассказ о брате ей не отдаётся. */
    @Test
    fun `the phone model is not asked about other people`() = runBlocking {
        val asked = ArrayList<String>()
        val engine = MemoryExtractionEngine(localExtractor = LocalFactExtractor { text, language ->
            asked += text
            listOf(FactCandidate(Subjects.USER, Predicates.LIVES_IN, "Ашхабад", language, 0.6f))
        })
        assertEquals(ExtractionResult.Nothing, engine.extract("Мой брат переехал в Ашхабад"))
        assertEquals(emptyList<String>(), asked)
        engine.extract("Мне теперь ближе Ашхабад")
        assertEquals(1, asked.size)
    }
}
