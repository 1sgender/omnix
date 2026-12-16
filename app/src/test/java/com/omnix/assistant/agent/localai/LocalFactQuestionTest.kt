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
}
