package com.omnix.assistant.voice.conversation

import com.omnix.assistant.voice.live.LiveMicMode
import com.omnix.assistant.voice.live.LiveMicMode.BOTH
import com.omnix.assistant.voice.live.LiveMicMode.EARBUD
import com.omnix.assistant.voice.live.LiveMicMode.PHONE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Переключатели переводчика (владелец 25.12): с интернетом или без, и какой микрофон слушает. */
class TranslatorSwitchesTest {

    private fun gap(theirs: String?, speech: SpeechPackStatus, translates: Boolean = true, ready: Boolean = true) =
        OfflineGap.of(theirs, speech, translates, ready)

    @Test
    fun `offline asks to pick the language first`() {
        assertEquals(OfflineGap.PICK_LANGUAGE, gap(null, SpeechPackStatus.UNKNOWN, translates = false, ready = false))
    }

    @Test
    fun `a language the phone cannot handle is online only`() {
        assertEquals(OfflineGap.ONLINE_ONLY, gap("tk", SpeechPackStatus.INSTALLED, translates = false))
        assertEquals(OfflineGap.ONLINE_ONLY, gap("en", SpeechPackStatus.UNSUPPORTED))
    }

    @Test
    fun `a missing part is offered for download`() {
        assertEquals(OfflineGap.DOWNLOAD, gap("en", SpeechPackStatus.INSTALLED, ready = false))
        for (speech in SpeechPackStatus.entries - setOf(SpeechPackStatus.INSTALLED, SpeechPackStatus.UNSUPPORTED)) {
            assertEquals("$speech", OfflineGap.DOWNLOAD, gap("en", speech))
        }
    }

    @Test
    fun `nothing is missing when the phone hears and translates`() {
        assertNull(gap("en", SpeechPackStatus.INSTALLED))
    }

    @Test
    fun `the notice names why another microphone listens`() {
        for (mode in LiveMicMode.entries) assertNull("$mode", MicNotice.of(mode, mode, headset = true))
        assertEquals(MicNotice.NO_HEADSET, MicNotice.of(EARBUD, PHONE, headset = false))
        assertEquals(MicNotice.NO_HEADSET, MicNotice.of(BOTH, PHONE, headset = false))
        assertEquals(MicNotice.ONE_AT_A_TIME, MicNotice.of(BOTH, PHONE, headset = true))
        assertEquals(MicNotice.EARBUD_SILENT, MicNotice.of(EARBUD, PHONE, headset = true))
    }

    @Test
    fun `without internet only my own language is skipped`() {
        assertEquals(PhraseRoute.MINE, PhraseRoute.offline("ru", "ru"))
        for (heard in listOf("en", "tk", null)) assertEquals("услышано $heard", PhraseRoute.PHONE, PhraseRoute.offline("ru", heard))
    }

    @Test
    fun `an unknown saved microphone becomes the phone`() {
        for (mode in LiveMicMode.entries) assertEquals(mode, TranslatorLanguagePrefs.micOf(mode.name))
        assertEquals(PHONE, TranslatorLanguagePrefs.micOf(null))
        assertEquals(PHONE, TranslatorLanguagePrefs.micOf("SOMETHING"))
    }
}
