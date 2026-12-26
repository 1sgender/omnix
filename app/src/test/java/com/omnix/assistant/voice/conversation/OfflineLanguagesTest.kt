package com.omnix.assistant.voice.conversation

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import com.omnix.assistant.voice.offline.LocalSpeechRecognizer
import com.omnix.assistant.voice.offline.OfflineSpeechModelStore
import com.omnix.assistant.voice.offline.OfflineSpeechModels
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.util.Locale
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Без интернета»: экран честно говорит, чего не хватает, и ничего не качает сам. */
class OfflineLanguagesTest {

    private val context = mockk<Context>(relaxed = true)
    private val localSpeech = mockk<LocalSpeechRecognizer> { every { isReady(any()) } answers { firstArg<String>() in setOf("ru", "tk") } }
    private val store = mockk<OfflineSpeechModelStore> { every { isInstalled(any()) } returns false }
    private val voices = mockk<SystemVoices>()

    private fun languages(words: OnDeviceTranslator = OnDeviceTranslator()) = OfflineLanguages(context, localSpeech, store, words, voices)

    @Test
    fun `the card names the language the phone cannot translate`() = runTest {
        assertEquals(OfflineCheck(OfflineGap.ONLINE_ONLY, listOf("tk")), languages().check(theirs = "ru", mine = "tk"))
        assertEquals(OfflineCheck(OfflineGap.ONLINE_ONLY, listOf("tk")), languages().check(theirs = "tk", mine = "ru"))
        assertEquals(OfflineCheck(OfflineGap.ONLINE_ONLY, listOf("uz", "tk")), languages().check(theirs = "uz", mine = "tk"))
    }

    @Test
    fun `a language the phone translates but cannot hear is named too`() = runTest {
        val words = mockk<OnDeviceTranslator> {
            every { supports(any(), any()) } returns true
            every { knows(any()) } returns true
            coEvery { isDownloaded(any(), any()) } returns true
        }
        assertEquals(OfflineCheck(OfflineGap.ONLINE_ONLY, listOf("en")), languages(words).check(theirs = "en", mine = "ru"))
        assertEquals(OfflineCheck(null, emptyList()), languages(words).check(theirs = "ru", mine = "en"))
    }

    private fun words(downloaded: Boolean) = mockk<OnDeviceTranslator> {
        every { supports(any(), any()) } returns true
        coEvery { isDownloaded(any(), any()) } returns downloaded
        coEvery { prepare(any(), any()) } returns true
    }

    @Test
    fun `without internet a missing model waits for the button`() = runTest {
        val missing = words(downloaded = false)
        languages(missing).warmUp("ru", "en", mayDownload = false)
        coVerify(exactly = 0) { missing.prepare(any(), any()) }
        languages(missing).warmUp("ru", "en", mayDownload = true)
        coVerify(exactly = 1) { missing.prepare("ru", "en") }
    }

    @Test
    fun `a model already on the phone opens in advance`() = runTest {
        val ready = words(downloaded = true)
        languages(ready).warmUp("ru", "en", mayDownload = false)
        coVerify(exactly = 1) { ready.prepare("ru", "en") }
    }

    @Test
    fun `a missing voice is known before the talk`() = runTest {
        coEvery { voices.speakOffline("en") } returns false
        assertFalse(languages().speaks("en"))
        coEvery { voices.speakOffline("en") } returns true
        assertTrue(languages().speaks("en"))
        coEvery { voices.speakOffline("en") } returns null
        assertTrue("не узнали — не пугаем", languages().speaks("en"))
    }

    @Test
    fun `OMNIX's own voice needs no other`() = runTest {
        every { store.isInstalled(OfflineSpeechModels.RU_VOICE) } returns true
        assertTrue(languages().speaks("ru"))
        coVerify(exactly = 0) { voices.speakOffline(any()) }
    }

    private fun voice(locale: Locale, online: Boolean = false, installed: Boolean = true) = mockk<Voice> {
        every { this@mockk.locale } returns locale
        every { isNetworkConnectionRequired } returns online
        every { features } returns if (installed) emptySet() else setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
    }

    @Test
    fun `only a downloaded voice that needs no network counts`() {
        assertFalse(SystemVoices.hasOffline(emptyList(), "en"))
        assertFalse(SystemVoices.hasOffline(listOf(voice(Locale.US, online = true), voice(Locale.US, installed = false)), "en"))
        assertFalse(SystemVoices.hasOffline(listOf(voice(Locale("ru", "RU"))), "en"))
        assertTrue(SystemVoices.hasOffline(listOf(voice(Locale.US, online = true), voice(Locale.UK)), "en"))
        assertTrue("Samsung подписывает голоса тремя буквами", SystemVoices.hasOffline(listOf(voice(Locale("eng", "USA"))), "en"))
    }
}
