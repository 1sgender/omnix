package com.omnix.assistant.domain.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmallTalkTest {

    @Test
    fun `greetings thanks and goodbyes in every language are small talk`() {
        val phrases = listOf(
            "привет", "Привет!", "Омни, привет", "привет, как дела?", "Здравствуйте", "ассаламу алейкум", "добрый вечер", "как ты?",
            "спасибо большое", "пока", "до завтра", "hello", "Hi, how are you?", "thank you", "bye",
            "salam", "Salam aleýkum", "ýagdaýlaryň nähili?", "sag boluň", "merhaba, nasılsın?", "günaydın", "teşekkür ederim",
            "assalomu alaykum", "salom, qandaysiz?", "rahmat", "сәлеметсіз бе", "қалайсың?", "рахмет"
        )
        for (phrase in phrases) assertTrue(phrase, SmallTalk.isOnly(phrase))
    }

    @Test
    fun `a request with a greeting is still a request`() {
        for (phrase in listOf("привет, где живёт мой брат", "как дела у мамы", "пока не забыл, запиши адрес", "как ты думаешь, кто прав", "до завтра успеем?", "2+2", "")) {
            assertFalse(phrase, SmallTalk.isOnly(phrase))
        }
        assertEquals(", где живёт мой брат", SmallTalk.strip("привет, где живёт мой брат"))
    }

    @Test
    fun `words that only look like greetings stay`() {
        assertEquals("приветливый человек", SmallTalk.strip("приветливый человек"))
        assertEquals("high hills", SmallTalk.strip("high hills"))
    }
}
