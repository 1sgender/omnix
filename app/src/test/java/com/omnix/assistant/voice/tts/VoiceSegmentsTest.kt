package com.omnix.assistant.voice.tts

import com.omnix.assistant.core.locale.AppLanguage.EN
import com.omnix.assistant.core.locale.AppLanguage.RU
import com.omnix.assistant.core.locale.AppLanguage.TK
import org.junit.Assert.assertEquals
import org.junit.Test

/** Туркменские сообщения читает туркменский голос, рамку — голос языка ответа (владелец 22.12). */
class VoiceSegmentsTest {

    private fun split(text: String, app: com.omnix.assistant.core.locale.AppLanguage = RU) =
        VoiceSegments.split(text, app).map { it.text to it.language }

    @Test
    fun `turkmen message inside a russian announcement gets its own voice`() {
        assertEquals(
            listOf("Мама в Telegram:" to RU, "Nirede sen?" to TK, "Ответить?" to RU),
            split("Мама в Telegram: «Nirede sen?». Ответить?")
        )
    }

    @Test
    fun `an answer keeps its voice to the end`() {
        // Предложение без особых букв и просто число: голос тот же, что начал ответ.
        assertEquals(listOf("Bolar, 15:30." to TK), VoiceSegments.next("Bolar, 15:30.", TK, RU).map { it.text to it.language })
        assertEquals(listOf("15:30." to TK), VoiceSegments.next("15:30.", TK, RU).map { it.text to it.language })
        assertEquals("другой язык виден по тексту", listOf("Готово." to RU), VoiceSegments.next("Готово.", TK, RU).map { it.text to it.language })
        assertEquals("ответ только начинается", listOf("Hello there." to EN), VoiceSegments.next("Hello there.", null, RU).map { it.text to it.language })
    }

    @Test
    fun `russian message is read in one go`() {
        val text = "Мама в Telegram: «Ты где?». Ответить?"
        assertEquals(listOf(text to RU), split(text))
    }

    @Test
    fun `neighbouring turkmen messages keep their order`() {
        assertEquals(
            listOf("Сердар в Telegram, 2 сообщения:" to RU, "Salam" to TK, "Näme habar" to TK),
            split("Сердар в Telegram, 2 сообщения: «Salam» «Näme habar».")
        )
    }

    @Test
    fun `names in quotes do not switch the voice`() {
        val text = "Включаю «Spotify», приятного прослушивания."
        assertEquals(listOf(text to RU), split(text))
    }

    @Test
    fun `russian message with a turkmen frame`() {
        assertEquals(
            listOf("Täze habar geldi:" to TK, "Перезвони мне" to RU),
            split("Täze habar geldi: «Перезвони мне».", app = TK)
        )
    }

    @Test
    fun `text without quotes and an unclosed quote stay whole`() {
        assertEquals(listOf("Hello, what is this" to EN), split("Hello, what is this"))
        assertEquals(1, split("Мама пишет: «Nirede").size)
    }
}
