package com.omnix.assistant.voice.conversation

import com.omnix.assistant.voice.live.DualMicMixer
import com.omnix.assistant.voice.live.SyntheticSpeech.later
import com.omnix.assistant.voice.live.SyntheticSpeech.ms
import com.omnix.assistant.voice.live.SyntheticSpeech.noise
import com.omnix.assistant.voice.live.SyntheticSpeech.voice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Слушают оба микрофона: «стоп» владельца слышен, хотя из разговора его голос вырезан. */
class OwnerStopTest {

    private var clock = 0L
    private val stop = OwnerStop { clock }

    private class Heard(val conversation: List<ShortArray>, val commands: List<ShortArray>)

    /** Комната, потом [sound] с громкостью [inPhone] в телефоне и [inEarbud] в наушнике, потом снова тихо. */
    private fun listen(sound: ShortArray, inPhone: Double, inEarbud: Double, translating: Boolean = false): Heard {
        val size = (sound.size + ms(2_000)) / FRAME * FRAME
        val placed = ShortArray(size).also { sound.copyInto(it, ms(1_000)) }
        val phone = later(placed, 0, inPhone).with(noise(size, 40.0, seed = 5))
        val earbud = later(placed, 0, inEarbud).with(noise(size, 40.0, seed = 6))
        val mixer = DualMicMixer().apply { ttsActive = translating }
        val segmenter = UtteranceSegmenter(absoluteFloor = 120.0)
        val conversation = ArrayList<ShortArray>()
        val commands = ArrayList<ShortArray>()
        for (at in 0 until size step FRAME) {
            clock += FRAME_MS
            segmenter.accept(mixer.mix(phone.copyOfRange(at, at + FRAME), earbud.copyOfRange(at, at + FRAME)))?.let(conversation::add)
            stop.accept(mixer.heardByEarbud, mixer.ownerSpeaks)?.let(commands::add)
        }
        return Heard(conversation, commands)
    }

    private val word = voice(seconds = 0.6, pitch = 120.0, seed = 3)

    @Test
    fun `the owner's short word is cut from the conversation but heard as a command`() {
        val heard = listen(word, inPhone = 0.05, inEarbud = 1.0)
        assertEquals("в разговоре его голоса нет", 0, heard.conversation.size)
        assertEquals(1, heard.commands.size)
        assertTrue(heard.commands.single().size in word.size..ms(1_000) * OwnerStop.MAX_SECONDS)
    }

    @Test
    fun `the partner's word is not a command`() {
        val heard = listen(word, inPhone = 1.0, inEarbud = 0.8)
        assertEquals(1, heard.conversation.size)
        assertEquals(0, heard.commands.size)
    }

    @Test
    fun `the owner's long talk is not sent to recognition`() {
        assertEquals(0, listen(voice(seconds = 2.6, pitch = 120.0, seed = 3), inPhone = 0.05, inEarbud = 1.0).commands.size)
    }

    @Test
    fun `a translated stop sounding in the ear does not end the conversation`() {
        stop.translationStarts("Стоп.")
        assertEquals(0, listen(word, inPhone = 0.02, inEarbud = 0.5, translating = true).commands.size)
        stop.translationEnds()
        assertEquals("хвост из наушника", 0, listen(word.copyOf(ms(300)), 0.02, 0.5).commands.size)
        clock += 2_000
        assertEquals("а потом «стоп» снова команда", 1, listen(word, 0.05, 1.0).commands.size)
    }

    @Test
    fun `any other translation does not hide the command`() {
        stop.translationStarts("Поезд отходит в шесть")
        assertEquals(1, listen(word, inPhone = 0.05, inEarbud = 1.0, translating = true).commands.size)
    }

    private fun ShortArray.with(other: ShortArray) = ShortArray(size) { (this[it] + other[it]).toShort() }

    private companion object {
        const val FRAME = 320
        const val FRAME_MS = 20L
    }
}
