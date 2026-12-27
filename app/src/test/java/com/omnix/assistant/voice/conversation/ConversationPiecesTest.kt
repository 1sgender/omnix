package com.omnix.assistant.voice.conversation

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class ConversationPiecesTest {

    // ---------------------------------------------------------------- WAV

    @Test
    fun `wav round trip keeps samples and rate`() {
        val samples = shortArrayOf(0, 1, -1, Short.MAX_VALUE, Short.MIN_VALUE, 1234)
        val decoded = PcmWav.decode(PcmWav.encode(samples, 16_000))!!
        assertEquals(16_000, decoded.sampleRate)
        assertEquals(1, decoded.channels)
        assertArrayEquals(samples, decoded.samples)
    }

    @Test
    fun `own voice float samples become clipped 16 bit pcm`() {
        val pcm = PcmWav.fromFloat(floatArrayOf(0f, 1f, -1f, 0.5f, 2f, -3f))
        assertArrayEquals(
            shortArrayOf(0, Short.MAX_VALUE, (-Short.MAX_VALUE).toShort(), 16_383, Short.MAX_VALUE, (-Short.MAX_VALUE).toShort()),
            pcm
        )
    }

    @Test
    fun `decode skips unknown chunks before data`() {
        val plain = PcmWav.encode(shortArrayOf(5, 6, 7), 22_050)
        // fmt (12..36) + LIST-чанк + data
        val list = "LIST".toByteArray() + byteArrayOf(4, 0, 0, 0) + "abcd".toByteArray()
        val withList = plain.copyOfRange(0, 36) + list + plain.copyOfRange(36, plain.size)
        val decoded = PcmWav.decode(withList)!!
        assertEquals(22_050, decoded.sampleRate)
        assertArrayEquals(shortArrayOf(5, 6, 7), decoded.samples)
    }

    @Test
    fun `not a wav decodes to null`() {
        assertNull(PcmWav.decode(ByteArray(100)))
    }

    @Test
    fun `single ear puts sound only in that channel`() {
        val left = PcmWav.toSingleEar(shortArrayOf(10, 20), Ear.LEFT)
        assertArrayEquals(shortArrayOf(10, 0, 20, 0), left)
        val right = PcmWav.toSingleEar(shortArrayOf(10, 20), Ear.RIGHT)
        assertArrayEquals(shortArrayOf(0, 10, 0, 20), right)
        assertEquals(Ear.RIGHT, Ear.LEFT.other)
        assertArrayEquals(shortArrayOf(10, 10, 20, 20), PcmWav.toBothEars(shortArrayOf(10, 20)))
    }

    @Test
    fun `stereo synthesis is mixed down to mono`() {
        assertArrayEquals(shortArrayOf(15, -5), PcmWav.toMono(shortArrayOf(10, 20, 0, -10), 2))
    }

    // ---------------------------------------------------------- segmenter

    private fun frames(ms: Int, amplitude: Int): List<ShortArray> = List(ms / 20) {
        ShortArray(320) { i -> (amplitude * sin(2 * PI * 440 * i / 16_000.0)).toInt().toShort() }
    }

    @Test
    fun `finishing by hand keeps the words said so far`() {
        val segmenter = UtteranceSegmenter()
        for (f in frames(400, 20)) assertNull(segmenter.accept(f))
        for (f in frames(1_000, 8_000)) assertNull(segmenter.accept(f))
        val phrase = segmenter.finish()
        assertNotNull(phrase)
        assertTrue("фраза ${phrase!!.size}", phrase.size in 16_000..21_000)
        assertNull("вторая фраза ещё не начиналась", segmenter.finish())
    }

    @Test
    fun `finishing in silence gives nothing`() {
        val segmenter = UtteranceSegmenter()
        for (f in frames(1_000, 20)) assertNull(segmenter.accept(f))
        assertNull(segmenter.finish())
    }

    private fun feed(segmenter: UtteranceSegmenter, frames: List<ShortArray>): List<ShortArray> =
        frames.mapNotNull { segmenter.accept(it) }

    @Test
    fun `speech between pauses becomes one utterance`() {
        val s = UtteranceSegmenter()
        val out = feed(s, frames(1000, 20) + frames(800, 6000) + frames(900, 20))
        assertEquals(1, out.size)
        // Речь 0.8 с + preroll до 0.3 с + 0.2 с хвоста.
        val seconds = out.single().size / 16_000.0
        assertTrue("utterance length $seconds", seconds in 0.9..1.4)
    }

    @Test
    fun `a click shorter than min speech is dropped`() {
        val s = UtteranceSegmenter()
        val out = feed(s, frames(1000, 20) + frames(100, 6000) + frames(900, 20))
        assertTrue(out.isEmpty())
    }

    @Test
    fun `endless talk is cut at the max length`() {
        val s = UtteranceSegmenter(maxUtteranceMs = 2_000)
        val out = feed(s, frames(500, 20) + frames(5_000, 6000))
        assertTrue(out.size >= 2)
        assertTrue(out.all { it.size <= 16_000 * 2 + 320 * 20 })
    }

    @Test
    fun `steady hum is not speech but a voice over it is`() {
        val s = UtteranceSegmenter()
        assertTrue("hum alone", feed(s, frames(3_000, 1500)).isEmpty())
        val out = feed(s, frames(800, 6000) + frames(900, 1500))
        assertEquals(1, out.size)
    }

    @Test
    fun `a quiet voice in a noisy cafe is still heard`() {
        val s = UtteranceSegmenter()
        // Голос в 3.2 раза громче фона (около 10 дБ): с порогом 3.0 такая фраза терялась.
        val out = feed(s, frames(1_000, 1500) + frames(900, 4800) + frames(900, 1500))
        assertEquals(1, out.size)
    }

    @Test
    fun `a voice fading at the end of a sentence is not cut off`() {
        val s = UtteranceSegmenter()
        // Фон 1500. Начало фразы громкое, конец тише порога начала (2.5×), но громче фона вдвое.
        val out = feed(s, frames(1_000, 1500) + frames(600, 6000) + frames(900, 3300) + frames(900, 1500))
        assertEquals(1, out.size)
        val seconds = out.single().size / 16_000.0
        assertTrue("utterance length $seconds", seconds >= 1.5)
    }

    @Test
    fun `talk without real pauses is cut at a breath once the phrase is long`() {
        val s = UtteranceSegmenter(endSilenceMs = 600, quickEndAfterMs = 3_000, quickEndSilenceMs = 250)
        // 4 с речи, вдох 300 мс, ещё 2 с речи, тишина.
        val out = feed(s, frames(1_000, 20) + frames(4_000, 6000) + frames(300, 20) + frames(2_000, 6000) + frames(900, 20))
        assertEquals(2, out.size)
    }

    @Test
    fun `a breath early in a phrase does not cut it`() {
        val s = UtteranceSegmenter(endSilenceMs = 600, quickEndAfterMs = 3_000, quickEndSilenceMs = 250)
        val out = feed(s, frames(1_000, 20) + frames(1_000, 6000) + frames(300, 20) + frames(1_000, 6000) + frames(900, 20))
        assertEquals(1, out.size)
    }

    @Test
    fun `without quick end a breath never cuts`() {
        val s = UtteranceSegmenter(endSilenceMs = 600)
        val out = feed(s, frames(1_000, 20) + frames(4_000, 6000) + frames(300, 20) + frames(2_000, 6000) + frames(900, 20))
        assertEquals(1, out.size)
    }

    /** Речь без пауз: слоги по 160 мс и щели между словами по 60 мс. */
    private fun talk(ms: Int, amplitude: Int): List<ShortArray> =
        List(ms / 220) { frames(160, amplitude) + frames(60, 30) }.flatten()

    private fun translatorSegmenter() = UtteranceSegmenter(
        endSilenceMs = 600,
        maxUtteranceMs = 7_000,
        absoluteFloor = 120.0,
        quickEndAfterMs = 3_000,
        quickEndSilenceMs = 220,
        floorWindowMs = 3_000
    )

    private fun seconds(phrases: List<ShortArray>) = phrases.sumOf { it.size } / 16_000.0

    @Test
    fun `quiet talk that began before the translator is heard`() {
        // Видео на компьютере уже идёт и звучит тихо: 25.12 переводчик принимал его за шум.
        val video = talk(20_000, 400)
        assertTrue("old way is deaf to it", seconds(feed(UtteranceSegmenter(), video)) < 2)
        assertTrue(seconds(feed(translatorSegmenter(), video)) > 12)
    }

    @Test
    fun `a steady hum is still not speech with the moving floor`() {
        assertTrue(feed(translatorSegmenter(), frames(10_000, 1500)).isEmpty())
        assertTrue(feed(translatorSegmenter(), frames(10_000, 20)).isEmpty())
    }

    @Test
    fun `talk without a breath is split between words and nothing is lost`() {
        val s = translatorSegmenter()
        val out = feed(s, frames(1_000, 30) + talk(16_000, 6000) + frames(900, 30))
        assertTrue("phrases ${out.size}", out.size >= 3)
        assertTrue("longest", out.all { it.size <= 7_000 * 16 + 320 })
        // Куски стыкуются без потерь: вместе они не короче самой речи.
        assertTrue("seconds ${seconds(out)}", seconds(out) >= 15.5)
        // Разрез — в щели между словами: последний кадр куска тихий.
        out.dropLast(1).forEach { assertTrue(UtteranceSegmenter.rms(it.copyOfRange(it.size - 320, it.size)) < 100) }
    }

    // ------------------------------------------------------------ speakers

    @Test
    fun `my language goes to them, theirs comes to me`() {
        val r = SpeakerResolver(mine = "ru", theirs = "en")
        assertEquals(SpeakerResolver.Resolution(Speaker.ME, "ru", "en"), r.resolve("ru"))
        assertEquals(SpeakerResolver.Resolution(Speaker.THEM, "en", "ru"), r.resolve("en"))
        assertNull("a third language is ignored", r.resolve("de"))
        assertNull(r.resolve(null))
    }

    @Test
    fun `their language is learned from their first phrase`() {
        val r = SpeakerResolver(mine = "tk")
        assertTrue(r.waitingForThem)
        assertNull("my phrase waits until their language is known", r.resolve("tk"))
        assertEquals(SpeakerResolver.Resolution(Speaker.THEM, "en", "tk"), r.resolve("en"))
        assertEquals("en", r.theirs)
        assertNotNull(r.resolve("tk"))
    }

    @Test
    fun `turkmen heard as turkish still counts as turkmen`() {
        val r = SpeakerResolver(mine = "tk", theirs = "en")
        assertEquals(SpeakerResolver.Resolution(Speaker.ME, "tk", "en"), r.resolve("tr"))
        assertEquals(SpeakerResolver.Resolution(Speaker.ME, "tk", "en"), r.resolve("az"))
        // Пока язык собеседника неизвестен, близкий к моему язык не становится его языком.
        val fresh = SpeakerResolver(mine = "tk")
        assertNull(fresh.resolve("tr"))
        assertNull(fresh.theirs)
    }

    @Test
    fun `a third language is asked again as the partner language`() {
        val r = SpeakerResolver(mine = "ru", theirs = "en")
        assertEquals("en", r.retryHint("hi"))
        assertEquals(null, r.retryHint("en"))
        assertEquals(null, r.retryHint("uk"))
        assertEquals(null, SpeakerResolver(mine = "ru").retryHint("hi"))
    }

    @Test
    fun `exact match wins inside one family`() {
        val r = SpeakerResolver(mine = "tk", theirs = "tr")
        assertEquals(Speaker.ME, r.resolve("tk")!!.speaker)
        assertEquals(Speaker.THEM, r.resolve("tr")!!.speaker)
        assertNull("ambiguous family member", r.resolve("az"))
    }
}
