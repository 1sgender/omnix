package com.omnix.server.cost

import com.omnix.server.api.AiExecutionRequest
import com.omnix.server.api.ApiPrivacyLevel
import com.omnix.server.api.ApiRequestSource
import com.omnix.server.api.AttachmentDto
import com.omnix.server.api.MessageDto
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Сильной модели достаются только вопросы, где она нужна: каждый её ответ в десятки раз дороже. */
class QuestionDifficultyTest {

    private fun ask(text: String, source: ApiRequestSource = ApiRequestSource.CHAT) =
        AiExecutionRequest(text = text, source = source, privacyLevel = ApiPrivacyLevel.NORMAL)

    @Test
    fun `everyday questions are simple in every language`() {
        listOf(
            "Привет", "Спасибо!", "Какая завтра погода?", "Сколько будет 15 процентов от 200?", "Расскажи анекдот",
            "Почему небо голубое?", "Где сдать анализ крови?", "Какова вероятность дождя завтра?", "Где мой договор?",
            "Сколько стоит ремонт 50 м² в Ашхабаде?", "Я порешил все дела", "В 100 г - сколько калорий?", "Какой план на завтра?",
            "Что приготовить на ужин?", "Сравнительно недавно тут был магазин?", "Напиши Давуту, что я опоздаю",
            "What's the weather like?", "Tell me a joke", "Is it proven that coffee is good?", "Why is the sky blue?",
            "Howa nähili?", "Maňa bir degişme aýdyp ber", "Türkmenistanyň paýtagty haýsy şäher?",
            "Bugün hava nasıl?", "Hesaplarım nerede?", "Bugun ob-havo qanday?", "Inshoot qachon qurilgan?",
            "Бүгін ауа райы қандай?", "Шешем қайда?", "Есептер қайда?"
        ).forEach { assertFalse(it, QuestionDifficulty.isHard(ask(it))) }
    }

    @Test
    fun `tasks that need thinking are hard in every language`() {
        listOf(
            "Реши задачу: поезд вышел из Мары в 8:00…", "Сравни айфон и самсунг", "Проанализируй мои расходы",
            "Напиши мне программу для учёта товара", "Составь подробный план тренировок", "Напиши сочинение про осень",
            "Докажи, что корень из двух иррационален", "Найдите ошибку в этом тексте", "2x + 3 = 7", "x^2 - 5x + 6",
            "Solve this problem", "Compare these two phones", "Write a script that renames files", "Write an essay about autumn",
            "fun main() { println(1) }",
            "Meseläni çöz", "Iki telefony deňeşdir", "Güýz barada düzme ýaz",
            "Bu iki telefonu karşılaştır", "Kredi faizini hesapla",
            "Ikki telefonni solishtir", "Masalani yechib ber",
            "Екі телефонды салыстыр", "Осы есепті шешіп бер"
        ).forEach { assertTrue(it, QuestionDifficulty.isHard(ask(it))) }
    }

    /** Голосом ждут быстрый короткий ответ: сильная модель — только на явно сложное. */
    @Test
    fun `by voice the bar is higher`() {
        assertFalse(QuestionDifficulty.isHard(ask("Сравни айфон и самсунг", ApiRequestSource.VOICE)))
        assertTrue(QuestionDifficulty.isHard(ask("Сравни айфон и самсунг подробно", ApiRequestSource.VOICE)))
        assertTrue(QuestionDifficulty.isHard(ask("Реши уравнение два икс плюс три равно семь", ApiRequestSource.VOICE)))
    }

    @Test
    fun `a long conversation does not make a short question hard`() {
        val history = List(20) { MessageDto(role = "user", content = "Реши уравнение и докажи теорему. ".repeat(20)) }
        assertFalse(QuestionDifficulty.isHard(ask("Спасибо, понял").copy(history = history)))
    }

    @Test
    fun `a big file adds weight but does not decide alone`() {
        val file = AttachmentDto(name = "отчёт.txt", text = "строка отчёта\n".repeat(400))
        assertFalse(QuestionDifficulty.isHard(ask("О чём этот файл?").copy(attachments = listOf(file))))
        assertTrue(QuestionDifficulty.isHard(ask("Разбери этот файл подробно").copy(attachments = listOf(file))))
    }

    @Test
    fun `translation, command checks and memory never need the strong model`() {
        listOf(ApiRequestSource.TRANSLATE, ApiRequestSource.COMMAND, ApiRequestSource.MEMORY).forEach {
            assertFalse(it.name, QuestionDifficulty.isHard(ask("Реши уравнение и докажи теорему подробно", it)))
        }
    }
}
