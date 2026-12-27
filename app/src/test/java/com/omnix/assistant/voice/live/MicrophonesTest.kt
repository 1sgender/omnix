package com.omnix.assistant.voice.live

import com.omnix.assistant.voice.live.LiveMicMode.BOTH
import com.omnix.assistant.voice.live.LiveMicMode.EARBUD
import com.omnix.assistant.voice.live.LiveMicMode.PHONE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Слушает не выбранный микрофон — экран называет настоящую причину, а не винит телефон. */
class MicrophonesTest {

    /** [earbudFrom] — с какой попытки включается микрофон наушника, [together] — пишет ли телефон с двух сразу. */
    private class Phone(
        var headset: Boolean = true,
        val phoneWorks: Boolean = true,
        val earbudFrom: Int = 1,
        val together: Boolean = true,
        val leavesWhileOpening: Boolean = false
    ) : Microphones {
        var phoneOpen = false
        var earbudOpen = false
        var inHeadsetMode = false
        private var tries = 0

        override fun hasHeadset() = headset
        override fun headsetMode(on: Boolean) {
            inHeadsetMode = on
        }

        override fun openPhone(): Boolean {
            phoneOpen = phoneWorks
            return phoneOpen
        }

        override fun openEarbud(): Boolean {
            if (leavesWhileOpening) headset = false
            earbudOpen = headset && ++tries >= earbudFrom
            return earbudOpen
        }

        override fun eachOnItsOwn() = phoneOpen && earbudOpen && together
        override fun close() {
            phoneOpen = false
            earbudOpen = false
        }
    }

    private fun started(mode: LiveMicMode, notice: MicNotice? = null) = LiveAudioCapture.Started(mode, notice)

    @Test
    fun `the chosen microphone listens without a word`() {
        for (mode in LiveMicMode.entries) assertEquals(started(mode), Phone().open(mode))
    }

    @Test
    fun `without an earbud the phone listens and says so`() {
        for (mode in listOf(EARBUD, BOTH)) assertEquals(started(PHONE, MicNotice.NO_HEADSET), Phone(headset = false).open(mode))
    }

    @Test
    fun `a silent earbud is not blamed on the phone`() {
        for (mode in listOf(EARBUD, BOTH)) {
            val phone = Phone(earbudFrom = 99)
            assertEquals("$mode", started(PHONE, MicNotice.EARBUD_SILENT), phone.open(mode))
            assertTrue(phone.phoneOpen)
            assertFalse("гарнитура выключена, музыка снова в полном качестве", phone.inHeadsetMode)
        }
    }

    @Test
    fun `an earbud gone while opening is a missing earbud`() {
        for (mode in listOf(EARBUD, BOTH)) {
            assertEquals("$mode", started(PHONE, MicNotice.NO_HEADSET), Phone(leavesWhileOpening = true).open(mode))
        }
    }

    @Test
    fun `one microphone at a time is said only when each of them works alone`() {
        val phone = Phone(together = false)
        assertEquals(started(PHONE, MicNotice.ONE_AT_A_TIME), phone.open(BOTH))
        assertFalse(phone.earbudOpen)
    }

    @Test
    fun `an earbud slow to wake up still joins`() {
        assertEquals(started(BOTH), Phone(earbudFrom = 2).open(BOTH))
    }

    @Test
    fun `nothing to listen with is not a fallback`() {
        assertNull(Phone(phoneWorks = false).open(PHONE))
        assertNull(Phone(phoneWorks = false, earbudFrom = 99).open(BOTH))
    }

    @Test
    fun `an earbud that went quiet in the middle is named too`() {
        assertEquals(MicNotice.EARBUD_SILENT, Phone().whyEarbudSilent())
        assertEquals(MicNotice.NO_HEADSET, Phone(headset = false).whyEarbudSilent())
    }

    @Test
    fun `every reason has its own words`() {
        assertEquals(MicNotice.entries.size, MicNotice.entries.map { it.text }.toSet().size)
    }
}
