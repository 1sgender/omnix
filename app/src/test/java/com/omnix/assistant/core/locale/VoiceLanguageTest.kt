package com.omnix.assistant.core.locale

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceLanguageTest {

    private fun voice(text: String, app: AppLanguage) = SpeechLanguage.voiceLanguageFor(text, app)

    @Test
    fun `russian answer with turkmen interface is read by the russian voice`() {
        assertEquals(AppLanguage.RU, voice("Привет, как дела?", AppLanguage.TK))
        assertEquals(AppLanguage.RU, voice("Включаю Spotify, приятного прослушивания.", AppLanguage.TK))
    }

    @Test
    fun `turkmen answer with russian interface is read by the turkmen voice`() {
        assertEquals(AppLanguage.TK, voice("Salam, näme habar?", AppLanguage.RU))
        assertEquals(AppLanguage.TK, voice("Bolýar, aýdym goýýaryn.", AppLanguage.KK))
    }

    @Test
    fun `latin text without marks keeps a latin interface language`() {
        assertEquals(AppLanguage.TK, voice("Salam", AppLanguage.TK))
        assertEquals(AppLanguage.UZ, voice("Salom", AppLanguage.UZ))
    }

    @Test
    fun `latin text with a cyrillic interface is english unless marks say otherwise`() {
        assertEquals(AppLanguage.EN, voice("Hello there", AppLanguage.RU))
        assertEquals(AppLanguage.TR, voice("Merhaba, nasılsın?", AppLanguage.RU))
        assertEquals(AppLanguage.UZ, voice("Yaxshi, hozir qoʻyaman.", AppLanguage.RU))
    }

    @Test
    fun `english answer is recognised by common words`() {
        assertEquals(AppLanguage.EN, voice("Sure, the weather is sunny today.", AppLanguage.TK))
        assertEquals(AppLanguage.EN, voice("Who's calling? What is this", AppLanguage.UZ))
    }

    @Test
    fun `kazakh letters choose the kazakh voice, plain cyrillic the russian one`() {
        assertEquals(AppLanguage.KK, voice("Сәлем", AppLanguage.KK))
        assertEquals(AppLanguage.KK, voice("Қазір қосамын", AppLanguage.RU))
        assertEquals(AppLanguage.RU, voice("Хорошо", AppLanguage.KK))
    }

    @Test
    fun `turkmen typed without special letters is still turkmen`() {
        assertEquals(AppLanguage.TK, voice("Salam nahili", AppLanguage.RU))
        assertEquals(AppLanguage.TK, voice("Men oyde, ertir gelyarin", AppLanguage.RU))
        assertEquals(AppLanguage.EN, voice("See you at the bar tomorrow", AppLanguage.RU))
    }

    @Test
    fun `plain turkmen words are not given to the english voice`() {
        assertEquals(AppLanguage.TK, voice("Habary kime ibermeli?", AppLanguage.RU))
        assertEquals(AppLanguage.TK, voice("Bu birneme wagt alar.", AppLanguage.RU))
        assertEquals(AppLanguage.TK, voice("Ertir Maryda bulutly, otuz gradus.", AppLanguage.RU))
        for (english in listOf("Hello there", "Good morning", "Turn on the light", "Google Maps", "Spotify Premium")) {
            assertEquals(AppLanguage.EN, voice(english, AppLanguage.RU))
        }
    }

    @Test
    fun `certain language is null for names and numbers`() {
        assertEquals(null, SpeechLanguage.certainLanguage("Spotify"))
        assertEquals(null, SpeechLanguage.certainLanguage("12:30"))
        assertEquals(AppLanguage.RU, SpeechLanguage.certainLanguage("Ты где?"))
        assertEquals(AppLanguage.TK, SpeechLanguage.certainLanguage("Nirede sen?"))
    }

    @Test
    fun `text without letters or with mixed scripts keeps the interface language`() {
        assertEquals(AppLanguage.TK, voice("12:30", AppLanguage.TK))
        assertEquals(AppLanguage.RU, voice("OMNIX Омни", AppLanguage.RU))
    }
}
