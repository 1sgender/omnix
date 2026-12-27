package com.omnix.server.provider

import org.junit.Assert.assertEquals
import org.junit.Test

class LeakedThoughtsTest {

    private fun leaks(expected: String, raw: String) = assertEquals(expected, LeakedThoughts.strip(raw))
    private fun untouched(text: String) = assertEquals(text, LeakedThoughts.strip(text))

    /** Так ответ прозвучал в наушнике 26.12 на «угу». */
    @Test
    fun `thoughts glued between drafts leave only the last answer`() = leaks(
        "Что бы вы хотели узнать или сделать?",
        "Понял. Что нужно сделать?User says \"угу\" which is acknowledgement. We can prompt.Какой у вас вопрос?" +
            "We need to respond in Russian, friendly, short.Что бы вы хотели узнать или сделать?"
    )

    @Test
    fun `thoughts before the answer are dropped`() {
        leaks("Привет! Чем помочь?", "User says hi. We need to respond in Russian. Привет! Чем помочь?")
        leaks("Привет!", "The user greets. Should be short. Friendly. Привет!")
        leaks("Salam! Näme kömek edeýin?", "User says \"salam\". We should answer in Turkmen, short.Salam! Näme kömek edeýin?")
    }

    @Test
    fun `quoted draft inside a thought is not the answer`() = leaks(
        "Слушаю вас.",
        "We can ask \"Что сделать?\" short. But instructions: one sentence.Слушаю вас."
    )

    @Test
    fun `thoughts after the answer are dropped too`() = leaks(
        "Сейчас семь часов.",
        "Сейчас семь часов.We need to be short."
    )

    @Test
    fun `only thoughts means no answer`() = leaks("", "User says \"та\".We need to respond in Russian.")

    @Test
    fun `channel marks of the model are cut`() {
        leaks("Готово.", "analysis We need to respond.assistantfinalГотово.")
        leaks("Готово.", "<|channel|>analysis<|message|>User says да<|end|><|channel|>final<|message|>Готово.<|end|>")
    }

    @Test
    fun `answer of several sentences survives whole`() = leaks(
        "Небо голубое из-за рассеяния. Синий свет рассеивается сильнее. Поэтому так.",
        "User asks why. Need to answer in Russian.Небо голубое из-за рассеяния. Синий свет рассеивается сильнее. Поэтому так."
    )

    @Test
    fun `ordinary answers are not touched`() {
        untouched("Привет! Чем могу помочь?")
        untouched("Сейчас 7.30. Включить будильник?")
        untouched("We need to use a bigger pan. We can keep the sauce warm.")
        untouched("The user said that the room is cold.")
        untouched("Фраза «The user says» переводится «пользователь говорит». Ещё пример нужен?")
        untouched("Есть три шага:\n1. Откройте Настройки.\n2. Выберите Wi-Fi.")
        untouched("Siz näme isleýärsiňiz? Men kömek edip bilerin.")
        untouched("```\n// User is null\nWe need to use this.Код\n```")
        untouched("Ответ: node.js и Next.js. Подробнее?")
    }
}
