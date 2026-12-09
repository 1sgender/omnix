package com.omnix.assistant.voice.conversation

import org.junit.Assert.assertEquals
import org.junit.Test

/** A7-11: переводчик помнит пару языков, а без выбора начинает с языка приложения. */
class TranslatorLanguagePrefsTest {

    @Test
    fun `without a saved choice my language is the app language`() {
        val saved = TranslatorLanguagePrefs.resolve(null, null, null, appLanguage = "tk")
        assertEquals(TranslatorLanguagePrefs.Saved("tk", null, Ear.RIGHT), saved)
    }

    @Test
    fun `saved pair and ear are restored`() {
        val saved = TranslatorLanguagePrefs.resolve("tk", "en", "LEFT", appLanguage = "ru")
        assertEquals(TranslatorLanguagePrefs.Saved("tk", "en", Ear.LEFT), saved)
    }

    @Test
    fun `unknown codes fall back safely`() {
        val saved = TranslatorLanguagePrefs.resolve("xx", "yy", "UP", appLanguage = "ja")
        assertEquals(TranslatorLanguagePrefs.Saved("ru", null, Ear.RIGHT), saved)
    }

    @Test
    fun `partner language equal to mine means auto detect`() {
        val saved = TranslatorLanguagePrefs.resolve("tk", "tk", null, appLanguage = "tk")
        assertEquals(TranslatorLanguagePrefs.Saved("tk", null, Ear.RIGHT), saved)
    }
}
