package com.omnix.assistant.voice.conversation

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WaitingPhrasesTest {

    private val queue = Channel<ShortArray>(Channel.UNLIMITED)
    private val waiting = WaitingPhrases(queue, maxSamples = 10, shortSamples = 2)

    private fun say(size: Int, value: Int) {
        queue.trySend(ShortArray(size) { value.toShort() })
    }

    @Test
    fun `phrases that piled up go together in the order they were said`() = runTest {
        say(3, 1); say(4, 2)
        assertArrayEquals(shortArrayOf(1, 1, 1, 2, 2, 2, 2), waiting.next(join = true))
    }

    @Test
    fun `nothing is lost when the pile is longer than one request`() = runTest {
        say(4, 1); say(4, 2); say(4, 3)
        assertEquals(8, waiting.next(join = true)!!.size)
        assertArrayEquals(ShortArray(4) { 3 }, waiting.next(join = true))
    }

    /** «Стоп» посреди очереди должен дойти сам по себе, иначе переводчик его не узнает. */
    @Test
    fun `a short phrase always goes alone`() = runTest {
        say(3, 1); say(2, 2); say(3, 3)
        assertEquals(3, waiting.next(join = true)!!.size)
        assertArrayEquals(shortArrayOf(2, 2), waiting.next(join = true))
        assertArrayEquals(ShortArray(3) { 3 }, waiting.next(join = true))
    }

    @Test
    fun `phrases stay apart when each needs its own language`() = runTest {
        say(3, 1); say(3, 2)
        assertEquals(3, waiting.next(join = false)!!.size)
        assertEquals(3, waiting.next(join = false)!!.size)
    }

    @Test
    fun `the end of the talk ends the queue after the last phrase`() = runTest {
        say(3, 1)
        queue.close()
        assertEquals(3, waiting.next(join = true)!!.size)
        assertNull(waiting.next(join = true))
    }
}
