package com.omnix.assistant.presentation.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Всплывают только сообщения, пришедшие на глазах; открытая переписка стоит на месте. */
class FreshMessagesTest {

    private val fresh = FreshMessages()

    @Test
    fun `an opened conversation stands still`() {
        fresh.observe(threadId = 7, lastId = 40, sending = false)
        assertFalse(fresh.claim(40))
        assertFalse(fresh.claim(12))
    }

    @Test
    fun `a new message rises once`() {
        fresh.observe(threadId = 7, lastId = 40, sending = false)
        assertTrue(fresh.claim(41))
        assertFalse(fresh.claim(41))
        assertTrue(fresh.claim(42))
    }

    @Test
    fun `earlier messages loaded later stand still`() {
        fresh.observe(threadId = 7, lastId = 40, sending = false)
        assertTrue(fresh.claim(41))
        fresh.observe(threadId = 7, lastId = 41, sending = true)
        assertFalse(fresh.claim(3))
    }

    @Test
    fun `the first question of a new chat rises`() {
        fresh.observe(threadId = null, lastId = 0, sending = false)
        fresh.observe(threadId = 50, lastId = 50, sending = true)
        assertTrue(fresh.claim(50))
    }

    @Test
    fun `switching to another conversation moves nothing`() {
        fresh.observe(threadId = 7, lastId = 40, sending = false)
        fresh.observe(threadId = 50, lastId = 90, sending = false)
        assertFalse(fresh.claim(90))
    }

    @Test
    fun `an answer that was read as it was written does not rise again`() {
        fresh.observe(threadId = 7, lastId = 40, sending = false)
        assertTrue(fresh.claimLive())
        assertFalse(fresh.claimLive())
        assertFalse(fresh.claim(41, answer = true))
        assertTrue("следующий ответ", fresh.claim(42, answer = true))

        fresh.claimLive()
        assertTrue("ответ остановили, это новый вопрос", fresh.claim(43))
        assertTrue(fresh.claim(44, answer = true))
    }

    @Test
    fun `an answer kept out of history rises once per text`() {
        assertTrue(fresh.claimNote("На экране открыт чат"))
        assertFalse(fresh.claimNote("На экране открыт чат"))
        assertTrue(fresh.claimNote("На экране карта"))
    }
}
