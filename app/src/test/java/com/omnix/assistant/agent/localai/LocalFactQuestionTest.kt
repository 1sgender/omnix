package com.omnix.assistant.agent.localai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFactQuestionTest {

    @Test
    fun `facts of the world are not guessed offline`() {
        listOf(
            "Как называется фильм про стива джобса?", "Кто написал Войну и мир", "Когда родился Пушкин",
            "В каком году основан Ашхабад", "Сколько лет Илону Маску", "Какая столица Австралии",
            "Кто такой Магтымгулы", "Who directed Titanic", "How many people live in Turkmenistan",
            "Türkmenistanyň paýtagty haýsy"
        ).forEach { assertTrue(it, LocalReplyGuard.isFactQuestion(it)) }
    }

    @Test
    fun `conversation and questions about the assistant stay local`() {
        listOf(
            "Привет, как дела?", "Кто тебя создал", "Как тебя зовут", "Расскажи анекдот",
            "Посоветуй, что приготовить на ужин", "Как мне успокоиться перед выступлением"
        ).forEach { assertFalse(it, LocalReplyGuard.isFactQuestion(it)) }
    }

    @Test
    fun `requests to do something are not small talk`() {
        listOf(
            "В телеграм",
            "По общайся с zyrokomek в тг пока я не скажу стоп отвечай на вопросы говори о чем угодно",
            "Отправь файл Осману",
            "Омни, найди рейс в Анкару",
            "ну закажи такси",
            "напиши Давуту в телеграм привет",
            "send it to Ahmed"
        ).forEach { assertTrue(it, LocalReplyGuard.isActionRequest(it)) }
    }

    @Test
    fun `talk is not taken for an action`() {
        listOf(
            "Привет, как дела",
            "расскажи анекдот",
            "напиши стих про осень",
            "в чём смысл жизни",
            "на улице холодно, что надеть",
            "мне грустно",
            "что такое осадок"
        ).forEach { assertFalse(it, LocalReplyGuard.isActionRequest(it)) }
    }
}
