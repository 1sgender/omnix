package com.omnix.assistant.voice.stt

import com.omnix.assistant.voice.live.PcmPipeFeeder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class PcmFrameReaderTest {

    @Test
    fun `frames written by the barge-in feeder are read back unchanged`() {
        val first = shortArrayOf(0, 1, -1, Short.MAX_VALUE)
        val second = shortArrayOf(Short.MIN_VALUE, 300, -300, 12_345)
        val reader = PcmFrameReader(
            ByteArrayInputStream(PcmPipeFeeder.toBytes(first) + PcmPipeFeeder.toBytes(second))
        )
        val frame = ShortArray(4)

        assertEquals(4, reader.read(frame))
        assertArrayEquals(first, frame)
        assertEquals(4, reader.read(frame))
        assertArrayEquals(second, frame)
    }

    @Test
    fun `frame split across pipe reads is assembled whole`() {
        val samples = shortArrayOf(10, -20, 30, -40)
        val reader = PcmFrameReader(OneByteAtATime(PcmPipeFeeder.toBytes(samples)))
        val frame = ShortArray(4)

        assertEquals(4, reader.read(frame))
        assertArrayEquals(samples, frame)
    }

    @Test
    fun `closed pipe ends the stream, a short tail is still returned`() {
        val reader = PcmFrameReader(ByteArrayInputStream(PcmPipeFeeder.toBytes(shortArrayOf(7, 8))))
        val frame = ShortArray(4)

        assertEquals(2, reader.read(frame))
        assertEquals(7.toShort(), frame[0])
        assertEquals(8.toShort(), frame[1])
        assertEquals(-1, reader.read(frame))
    }

    /** Канал отдаёт байты по одному, как при медленной записи. */
    private class OneByteAtATime(private val bytes: ByteArray) : InputStream() {
        private var position = 0

        override fun read(): Int = if (position < bytes.size) bytes[position++].toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val next = read()
            if (next < 0) return -1
            b[off] = next.toByte()
            return 1
        }
    }
}
