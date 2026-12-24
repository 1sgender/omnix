package com.omnix.assistant.core.privacy

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Память и историю стирают всем, но только с разрешения админа (владелец, 23.12.2026). */
class DeletionApprovalsTest {
    private val stored = mutableMapOf<String, Any?>()
    private val erased = mutableListOf<DeletionKind>()
    private val server = FakeServer()
    private var eraseFails = false

    private class FakeServer : DeletionApi {
        val tickets = linkedMapOf<String, DeletionTicket>()
        var online = true
        var calls = 0

        override suspend fun create(kind: DeletionKind): DeletionTicket? {
            if (!online) return null
            return DeletionTicket("id-${tickets.size + 1}", kind.name, DeletionTicket.PENDING).also { tickets[it.id] = it }
        }

        override suspend fun sync(ids: Set<String>, done: Set<String>, canceled: Set<String>): List<DeletionTicket>? {
            calls++
            if (!online) return null
            done.forEach { answer(it, DeletionTicket.DONE) }
            canceled.forEach { answer(it, "CANCELED") }
            return ids.mapNotNull { tickets[it] }
        }

        fun answer(id: String, status: String) {
            tickets[id] = tickets.getValue(id).copy(status = status)
        }
    }

    private fun approvals(): DeletionApprovals {
        val editor = mockk<SharedPreferences.Editor>()
        every { editor.putString(any(), any()) } answers { stored[firstArg()] = secondArg<String?>(); editor }
        every { editor.putStringSet(any(), any()) } answers { stored[firstArg()] = secondArg<Set<String>?>(); editor }
        every { editor.commit() } returns true
        every { editor.apply() } returns Unit
        val prefs = mockk<SharedPreferences>()
        every { prefs.edit() } returns editor
        every { prefs.getString(any(), any()) } answers { stored[firstArg()] as? String }
        every { prefs.getStringSet(any(), any()) } answers {
            @Suppress("UNCHECKED_CAST")
            stored[firstArg()] as? Set<String>
        }
        val context = mockk<Context>()
        every { context.getSharedPreferences(any(), any()) } returns prefs
        val eraser = object : DataEraser {
            override suspend fun erase(kind: DeletionKind) {
                check(!eraseFails) { "disk" }
                erased += kind
            }
        }
        return DeletionApprovals(context, server, eraser)
    }

    private fun DeletionApprovals.memory() = states.value.getValue(DeletionKind.MEMORY)

    @Test
    fun `nothing is erased before the admin approves`(): Unit = runBlocking {
        val approvals = approvals()
        assertTrue(approvals.request(DeletionKind.MEMORY))
        approvals.sync()
        assertEquals(DeletionState.WAITING, approvals.memory())
        assertEquals(emptyList<DeletionKind>(), erased)

        server.answer("id-1", DeletionTicket.APPROVED)
        approvals.sync()
        assertEquals(listOf(DeletionKind.MEMORY), erased)
        assertEquals(DeletionState.DONE, approvals.memory())
        assertEquals(DeletionTicket.DONE, server.tickets.getValue("id-1").status)
        approvals.sync()
        assertEquals("стирается один раз", 1, erased.size)
    }

    @Test
    fun `a refusal keeps the data and allows asking again`(): Unit = runBlocking {
        val approvals = approvals()
        approvals.request(DeletionKind.MEMORY)
        server.answer("id-1", DeletionTicket.REJECTED)
        approvals.sync()
        assertEquals(DeletionState.REJECTED, approvals.memory())
        assertTrue(erased.isEmpty())
        assertTrue(approvals.request(DeletionKind.MEMORY))
        assertEquals(DeletionState.WAITING, approvals.memory())
    }

    @Test
    fun `a request taken back offline is never executed`(): Unit = runBlocking {
        val approvals = approvals()
        approvals.request(DeletionKind.MEMORY)
        server.online = false
        approvals.cancel(DeletionKind.MEMORY)
        assertEquals(DeletionState.NONE, approvals.memory())
        server.online = true
        server.answer("id-1", DeletionTicket.APPROVED)
        approvals.sync()
        assertTrue(erased.isEmpty())
        assertEquals("CANCELED", server.tickets.getValue("id-1").status)
    }

    @Test
    fun `without a connection the request is not shown as sent`(): Unit = runBlocking {
        val approvals = approvals()
        server.online = false
        assertFalse(approvals.request(DeletionKind.CHAT_HISTORY))
        assertEquals(DeletionState.NONE, approvals.states.value.getValue(DeletionKind.CHAT_HISTORY))
    }

    @Test
    fun `the answer survives a restart and only its own kind is erased`(): Unit = runBlocking {
        approvals().request(DeletionKind.CHAT_HISTORY)
        server.answer("id-1", DeletionTicket.APPROVED)
        val restarted = approvals()
        assertEquals(DeletionState.WAITING, restarted.states.value.getValue(DeletionKind.CHAT_HISTORY))
        restarted.sync()
        assertEquals(listOf(DeletionKind.CHAT_HISTORY), erased)
    }

    @Test
    fun `an unknown or mismatched ticket erases nothing`(): Unit = runBlocking {
        val approvals = approvals()
        approvals.request(DeletionKind.MEMORY)
        server.tickets["id-1"] = DeletionTicket("id-1", DeletionKind.CHAT_HISTORY.name, DeletionTicket.APPROVED)
        approvals.sync()
        assertTrue(erased.isEmpty())
        assertEquals(DeletionState.NONE, approvals.memory())
    }

    @Test
    fun `a failed erase is tried again and not reported as done`(): Unit = runBlocking {
        val approvals = approvals()
        approvals.request(DeletionKind.MEMORY)
        server.answer("id-1", DeletionTicket.APPROVED)
        eraseFails = true
        approvals.sync()
        assertEquals(DeletionState.WAITING, approvals.memory())
        assertEquals(DeletionTicket.APPROVED, server.tickets.getValue("id-1").status)
        eraseFails = false
        approvals.sync()
        assertEquals(DeletionState.DONE, approvals.memory())
    }

    @Test
    fun `the phone stays silent when nobody asked for anything`(): Unit = runBlocking {
        approvals().sync()
        assertEquals(0, server.calls)
    }
}
