package com.omnix.assistant.voice.live

import com.omnix.assistant.voice.live.SyntheticSpeech.later
import com.omnix.assistant.voice.live.SyntheticSpeech.ms
import com.omnix.assistant.voice.live.SyntheticSpeech.noise
import com.omnix.assistant.voice.live.SyntheticSpeech.voice
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Наушник приходит по Bluetooth позже телефона: собеседник не должен двоиться и пропадать кусками. */
class LateEarbudTest {

    private val partner = voice(seconds = 9.0, pitch = 130.0, seed = 7)

    private class Mixed(val sound: ShortArray, val delay: Int, val cutLater: Long)

    /** [Mixed.cutLater] — сколько кадров вырезано после первых четырёх секунд: к тому времени сдвиг уже известен. */
    private fun mix(phone: ShortArray, earbud: ShortArray): Mixed {
        val mixer = DualMicMixer()
        val out = ShortArray(phone.size / FRAME * FRAME)
        var cutBefore = 0L
        for (at in out.indices step FRAME) {
            if (at == SETTLED) cutBefore = mixer.gatedFrames
            mixer.mix(phone.copyOfRange(at, at + FRAME), earbud.copyOfRange(at, at + FRAME)).copyInto(out, at)
        }
        return Mixed(out, mixer.delay, mixer.gatedFrames - cutBefore)
    }

    /** Похожесть двух звуков после [SETTLED]: 1 — тот же самый. */
    private fun likeness(a: ShortArray, b: ShortArray): Double {
        var ab = 0.0
        var aa = 0.0
        var bb = 0.0
        for (i in SETTLED until minOf(a.size, b.size)) {
            ab += a[i].toDouble() * b[i]
            aa += a[i].toDouble() * a[i]
            bb += b[i].toDouble() * b[i]
        }
        return ab / sqrt(aa * bb)
    }

    @Test
    fun `partner stays whole however late the earbud is`() {
        for (late in listOf(ms(60), ms(150), ms(280), -ms(100))) {
            val mixed = mix(partner, later(partner, late, gain = 0.8))
            assertTrue("сдвиг $late, измерено ${mixed.delay}", abs(mixed.delay - late) <= 2)
            assertEquals("вырезано при сдвиге $late", 0L, mixed.cutLater)
            val asHeard = later(partner, maxOf(late, 0))
            assertTrue("сдвиг $late: ${likeness(mixed.sound, asHeard)}", likeness(mixed.sound, asHeard) > 0.98)
        }
    }

    @Test
    fun `noise of each microphone does not hide the shift`() {
        val late = ms(150)
        val phone = partner.plusNoise(noise(partner.size, 900.0, seed = 1))
        val earbud = later(partner, late, gain = 0.8).plusNoise(noise(partner.size, 700.0, seed = 2))
        assertTrue(abs(mix(phone, earbud).delay - late) <= 2)
    }

    @Test
    fun `silence leaves everything as it was`() {
        val mixed = mix(ShortArray(partner.size), ShortArray(partner.size))
        assertEquals(0, mixed.delay)
        assertTrue(mixed.sound.all { it.toInt() == 0 })
        assertEquals(0, mix(noise(partner.size, 30.0, seed = 3), noise(partner.size, 30.0, seed = 4)).delay)
    }

    @Test
    fun `two different voices are not taken for one`() {
        assertEquals(0, mix(partner, voice(seconds = 9.0, pitch = 210.0, seed = 21)).delay)
        assertEquals(0, mix(partner, voice(seconds = 9.0, pitch = 130.0, seed = 22)).delay)
    }

    @Test
    fun `a steady tone says nothing about the shift`() {
        val tone = ShortArray(partner.size) { (4_000 * sin(2 * PI * 300 * it / SyntheticSpeech.SAMPLE_RATE)).toInt().toShort() }
        assertEquals(0, mix(tone, later(tone, ms(150))).delay)
    }

    private fun ShortArray.plusNoise(noise: ShortArray) = ShortArray(size) { (this[it] + noise[it]).toShort() }

    private companion object {
        const val FRAME = 320
        const val SETTLED = 4 * SyntheticSpeech.SAMPLE_RATE
    }
}
