package com.omnix.server.station

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SidecarStationVoiceTest {
    private var status = 200
    private var sound = byteArrayOf(1, 0, 2, 0)
    private var asked = ""
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/speak") { exchange ->
            asked = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            exchange.sendResponseHeaders(status, if (sound.isEmpty()) -1 else sound.size.toLong())
            exchange.responseBody.use { it.write(sound) }
        }
        start()
    }
    private val voice = SidecarStationVoice("http://127.0.0.1:${server.address.port}/")

    @After
    fun stop() = server.stop(0)

    private fun speak(text: String = "Привет") = runBlocking { voice.speak(text) }

    @Test
    fun `returns the sound as it came`() {
        assertArrayEquals(sound, (speak("Скажи «да»\nи \"нет\"") as VoiceOutcome.Sound).pcm)
        assertEquals("""{"text":"Скажи «да»\nи \"нет\""}""", asked)
    }

    @Test
    fun `explains why there is no sound`() {
        status = 422
        assertEquals(VoiceOutcome.Silent, speak())
        status = 503
        assertEquals(VoiceOutcome.Busy, speak())
        status = 500
        assertEquals(VoiceOutcome.Unavailable, speak())
    }

    @Test
    fun `broken sound is not passed to the speaker`() {
        sound = byteArrayOf(1, 0, 2)
        assertEquals(VoiceOutcome.Unavailable, speak())
        sound = ByteArray(0)
        assertEquals(VoiceOutcome.Unavailable, speak())
    }

    @Test
    fun `a stopped service is not a failure of the server`() {
        server.stop(0)
        assertEquals(VoiceOutcome.Unavailable, speak())
    }

    @Test
    fun `text goes only to an internal address`() {
        fun url(raw: String) = SidecarStationVoice.internalUrl(raw)
        assertEquals("http://omnix-voice:8091", url(" http://omnix-voice:8091/ "))
        assertEquals("http://localhost:8091", url("http://localhost:8091"))
        listOf(
            "", "omnix-voice", "https://omnix-voice:8091", "http://voice.example.com", "http://8.8.8.8:8091",
            "http://user:pass@omnix-voice", "http://omnix-voice/other", "http://[2001:db8::1]:8091"
        ).forEach { assertNull(it, url(it)) }
        assertTrue(runCatching { SidecarStationVoice("http://voice.example.com") }.isFailure)
    }
}
