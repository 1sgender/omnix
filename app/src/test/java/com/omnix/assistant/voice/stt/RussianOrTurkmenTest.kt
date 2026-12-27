package com.omnix.assistant.voice.stt

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Тексты — настоящие ответы двух моделей на одну и ту же запись (26.12). */
class RussianOrTurkmenTest {

    private val asked = mutableListOf<String>()

    private fun ear(russian: String, turkmen: String) = RussianOrTurkmen { _, language ->
        asked += language
        if (language == "ru") russian else turkmen
    }

    private fun seconds(value: Double) = ShortArray((value * 16_000).toInt())

    private fun language(russian: String, turkmen: String, expected: String = "ru"): String =
        RussianOrTurkmen.choose(russian, turkmen, expected).language

    @Test
    fun `turkmen is heard with the russian interface`() {
        assertEquals("tk", language("", "ilki başga tölegi adatça jaýyň umum bahasynyň belli bir göterimi"))
        assertEquals("tk", language("ипотека", "ipoteke bilen emläk almagy isleýän bolsaňyz"))
        assertEquals("tk", language("чуль хобанехли", "şu gün homani näh"))
        assertEquals("tk", language("мено адам сердар", "meniň adym serdar"))
        assertEquals("tk", language("коннсонар ин пестереджеда ишлеяр", "kondisonar iň pes derejede işleýär"))
    }

    @Test
    fun `russian stays russian whatever the interface language is`() {
        for (interfaceLanguage in listOf("ru", "tk")) {
            assertEquals("ru", language("громче", "brotje", interfaceLanguage))
            assertEquals("ru", language("который час", "katori çaz", interfaceLanguage))
            assertEquals("ru", language("напомни завтра в десять купить хлеб", "nopomizatra al dýes kupit", interfaceLanguage))
            assertEquals("ru", language("следующая неделя будет тяжелой", "sedişe nidilýä bu", interfaceLanguage))
        }
    }

    @Test
    fun `clear russian does not wait for the second model`() = runBlocking {
        val phrase = ear("открой галерею найди фото", "otkro gelereni difoto").read(seconds(2.2), "ru")
        assertEquals("открой галерею найди фото", phrase.text)
        assertTrue(phrase.sure)
        assertEquals(listOf("ru"), asked)
    }

    @Test
    fun `a stray russian word in a long phrase is checked by the second model`() = runBlocking {
        val phrase = ear("машина", "eger ulag satyn almak isleseňiz bize jaň ediň").read(seconds(4.0), "ru")
        assertEquals("tk", phrase.language)
        assertEquals("eger ulag satyn almak isleseňiz bize jaň ediň", phrase.text)
        assertEquals(listOf("ru", "tk"), asked)
    }

    @Test
    fun `a phrase that fits neither language is not certain`() = runBlocking {
        assertFalse(ear("", "tükübä otwel däz in deost deýris").read(seconds(3.0), "ru").sure)
        assertFalse(ear("", "").read(seconds(3.0), "ru").sure)
    }

    @Test
    fun `a knock or a hum is not taken for turkmen words`() = runBlocking {
        for (noise in listOf("e", "de", "eeeeeeeeee", "m m m m m m m m", "eýeýeýeýeýeý", "ehmememememem", "pap")) {
            for (interfaceLanguage in listOf("ru", "tk")) {
                assertEquals(noise, "", ear("", noise).read(seconds(1.7), interfaceLanguage).text)
            }
        }
        for (short in listOf("hawa", "sag bol", "bu näme")) {
            assertEquals(short, ear("", short).read(seconds(1.1), "ru").text)
        }
    }

    @Test
    fun `words on the screen do not wake the second model while russian is likely`() = runBlocking {
        assertEquals("включи", ear("включи", "wklýuçi").readSoFar(seconds(0.9), "ru")?.text)
        assertEquals(listOf("ru"), asked)
        assertNull("too early to tell", ear("", "ilki").readSoFar(seconds(1.0), "ru"))
        assertEquals("ilki başga tölegi", ear("", "ilki başga tölegi").readSoFar(seconds(2.0), "ru")?.text)
    }

    @Test
    fun `only languages the detector knows well are taken as a third one`() {
        assertEquals("en", RecognitionRouting.thirdLanguage("en", 1_200, heardWords = true))
        assertNull("a knock is called english too", RecognitionRouting.thirdLanguage("en", 1_200, heardWords = false))
        assertEquals("en", RecognitionRouting.thirdLanguage("en", 4_000, heardWords = false))
        assertEquals("kk", RecognitionRouting.thirdLanguage("kk", 4_000, heardWords = true))
        assertNull(RecognitionRouting.thirdLanguage("kk", 1_200, heardWords = true))
        // Так определитель называет туркменский: в облако он не уходит.
        for (code in listOf("tr", "az", "uz", "ar", "mn", null)) assertNull(RecognitionRouting.thirdLanguage(code, 8_000, heardWords = true))
    }
}
