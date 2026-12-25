package com.omnix.assistant.voice.conversation

import com.omnix.assistant.voice.conversation.PhraseRoute.MINE
import com.omnix.assistant.voice.conversation.PhraseRoute.SERVER
import com.omnix.assistant.voice.conversation.PhraseRoute.TURKMEN_ON_PHONE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Решение владельца 27.11: туркменская речь распознаётся только на телефоне. */
class PhraseRouteTest {

    @Test
    fun `turkmen speech of the other person never goes to the server`() {
        // Маленькая модель слышит туркменский по-разному, а короткую фразу не определяет вовсе.
        for (heard in listOf("tk", "tr", "az", "uz", "tt", "fa", "en", null)) {
            assertEquals("услышано $heard", TURKMEN_ON_PHONE, PhraseRoute.of("ru", "tk", heard))
        }
    }

    @Test
    fun `my own speech is not translated`() {
        for (heard in listOf("ru", "uk", "be")) assertEquals(MINE, PhraseRoute.of("ru", "tk", heard))
        assertEquals(MINE, PhraseRoute.of("en", "tk", "en"))
        assertEquals(MINE, PhraseRoute.of("tr", "tk", "tr"))
        assertEquals(TURKMEN_ON_PHONE, PhraseRoute.of("tr", "tk", "tk"))
    }

    @Test
    fun `when my language is turkmen my voice stays on the phone`() {
        for (heard in listOf("tk", "az", "tr", null)) assertEquals("услышано $heard", MINE, PhraseRoute.of("tk", "ru", heard))
        assertEquals(SERVER, PhraseRoute.of("tk", "ru", "ru"))
        assertEquals(SERVER, PhraseRoute.of("tk", "tr", "tr"))
        assertEquals(SERVER, PhraseRoute.of("tk", null, "ru"))
    }

    @Test
    fun `an unknown language is turkmen only when it sounds like it`() {
        assertEquals(TURKMEN_ON_PHONE, PhraseRoute.of("ru", null, "tk"))
        assertEquals(TURKMEN_ON_PHONE, PhraseRoute.of("ru", null, "az"))
        for (heard in listOf("tr", "en", "ru", null)) assertEquals("услышано $heard", SERVER, PhraseRoute.of("ru", null, heard))
    }

    @Test
    fun `a pair without turkmen skips the language check`() {
        assertFalse(PhraseRoute.needsLanguage("ru", "en"))
        assertTrue(PhraseRoute.needsLanguage("ru", "tk"))
        assertTrue(PhraseRoute.needsLanguage("ru", null))
        assertEquals(SERVER, PhraseRoute.of("ru", "en", "ru"))
    }
}
