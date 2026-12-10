package com.omnix.assistant.voice.orchestrator

import android.speech.SpeechRecognizer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowUpWindowTest {

    @Test
    fun `silence and noise keep the window open`() {
        assertTrue(FollowUpWindow.isQuietError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertTrue(FollowUpWindow.isQuietError(SpeechRecognizer.ERROR_NO_MATCH))
    }

    @Test
    fun `real failures close the window`() {
        assertFalse(FollowUpWindow.isQuietError(SpeechRecognizer.ERROR_NETWORK))
        assertFalse(FollowUpWindow.isQuietError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
        assertFalse(FollowUpWindow.isQuietError(SpeechRecognizer.ERROR_AUDIO))
    }

    @Test
    fun `late cancel of the previous recognizer session does not end the conversation`() {
        assertTrue(FollowUpWindow.isRestartable(SpeechRecognizer.ERROR_CLIENT))
        assertTrue(FollowUpWindow.isRestartable(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertTrue(FollowUpWindow.isRestartable(SpeechRecognizer.ERROR_NO_MATCH))
        assertFalse(FollowUpWindow.isRestartable(SpeechRecognizer.ERROR_NETWORK))
        assertFalse(FollowUpWindow.isRestartable(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
        // Метка «ложное срабатывание» после «Омни» ставится только по тишине, не по ERROR_CLIENT.
        assertFalse(FollowUpWindow.isQuietError(SpeechRecognizer.ERROR_CLIENT))
    }

    @Test
    fun `broken network mic permission or language model is announced, silence is not`() {
        assertTrue(FollowUpWindow.shouldAnnounce(SpeechRecognizer.ERROR_NETWORK))
        assertTrue(FollowUpWindow.shouldAnnounce(SpeechRecognizer.ERROR_NETWORK_TIMEOUT))
        assertTrue(FollowUpWindow.shouldAnnounce(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
        assertTrue(FollowUpWindow.shouldAnnounce(SpeechRecognizer.ERROR_AUDIO))
        assertTrue(FollowUpWindow.shouldAnnounce(SpeechRecognizer.ERROR_SERVER))
        // Нет микрофона / туркменская модель скачивается — ошибка приложения без кода Android.
        assertTrue(FollowUpWindow.shouldAnnounce(-1))
        // ERROR_LANGUAGE_NOT_SUPPORTED / ERROR_LANGUAGE_UNAVAILABLE (API 31).
        assertTrue(FollowUpWindow.shouldAnnounce(12))
        assertTrue(FollowUpWindow.shouldAnnounce(13))

        assertFalse(FollowUpWindow.shouldAnnounce(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertFalse(FollowUpWindow.shouldAnnounce(SpeechRecognizer.ERROR_NO_MATCH))
        assertFalse(FollowUpWindow.shouldAnnounce(SpeechRecognizer.ERROR_CLIENT))
        assertFalse(FollowUpWindow.shouldAnnounce(SpeechRecognizer.ERROR_RECOGNIZER_BUSY))
    }

    @Test
    fun `questions commands and continuations are for the assistant`() {
        listOf(
            "сколько времени",
            "позвони маме",
            "а завтра какая погода",
            "ещё напомни про хлеб",
            "открой ютуб",
            "what time is it",
            "and tomorrow",
            "call mom",
            "näçe sagat boldy",
            "jaň et ejeme",
            "hava nasıl",
            "Ты меня слышишь?"
        ).forEach { assertTrue(it, FollowUpAddressee.isForAssistant(it)) }
    }

    @Test
    fun `talk to other people is ignored`() {
        listOf(
            "я сейчас приду",
            "передай соль",
            "спасибо",
            "ладно давай",
            "yes I'll be there in five minutes",
            "men häzir gelýärin",
            ""
        ).forEach { assertFalse(it, FollowUpAddressee.isForAssistant(it)) }
    }

    @Test
    fun `answer to the assistant's own question is for the assistant`() {
        assertFalse(FollowUpAddressee.isForAssistant("Мамедову"))
        assertTrue(FollowUpAddressee.isForAssistant("Мамедову", assistantAsked = true))
        assertTrue(FollowUpAddressee.isForAssistant("Ашхабад", assistantAsked = true))
        assertFalse(FollowUpAddressee.isForAssistant("", assistantAsked = true))
        assertFalse(FollowUpAddressee.isForAssistant("   ", assistantAsked = true))
    }
}
