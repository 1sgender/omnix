package com.omnix.assistant.agent.fast

import com.omnix.assistant.agent.fast.SpokenRequest.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenRequestTest {

    private fun check(expected: Kind?, vararg phrases: String) =
        phrases.forEach { assertEquals(it, expected, SpokenRequest.kindOf(it)) }

    @Test
    fun `questions are recognised in every language of the app`() = check(
        Kind.QUESTION,
        "какая столица Франции", "Почему небо голубое?", "а сколько ему лет", "скажи, почему кошки мурлычут",
        "в каком году распался СССР", "есть ли жизнь на Марсе", "что такое любовь",
        "what is the capital of France", "in what year did it start", "how old is he",
        "Fransiýanyň paýtagty haýsy", "bu näme", "Fransa'nın başkenti neresi, hangi şehir",
        "Fransiya poytaxti qaysi", "Франция астанасы қандай"
    )

    @Test
    fun `greetings need no long pause either`() = check(Kind.QUESTION, "привет", "как дела", "спасибо")

    @Test
    fun `stories are often continued`() = check(
        Kind.STORY,
        "расскажи сказку", "объясни теорию относительности", "посоветуй хороший фильм", "tell me a story", "bana bir masal anlat"
    )

    @Test
    fun `broken off phrases and requests to act are neither`() = check(
        null,
        "почему", "а почему", "расскажи", "позвони маме", "напиши маме что я скоро буду", "напомни мне вечером",
        "завтра поедем на дачу", "а он сказал где", "", "переведи на английский"
    )
}
