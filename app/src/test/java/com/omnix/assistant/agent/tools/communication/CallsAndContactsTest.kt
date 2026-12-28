package com.omnix.assistant.agent.tools.communication

import com.omnix.assistant.agent.calls.CallEntry
import com.omnix.assistant.agent.calls.CallKind
import com.omnix.assistant.agent.calls.CallLogSource
import com.omnix.assistant.agent.calls.FakeCallLog
import com.omnix.assistant.agent.calls.FakeContactBook
import com.omnix.assistant.agent.calls.PhoneLine
import com.omnix.assistant.agent.calls.SpokenPeople
import com.omnix.assistant.agent.contacts.NewContactDialog
import com.omnix.assistant.agent.messages.sms.FakeSmsSource
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolExecutionStatus
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Добавь в контакты последнего позвонившего»: раньше OMNIX просил номер, который знает сам телефон (28.12). */
class CallsAndContactsTest {

    private val now = System.currentTimeMillis()
    private val dialog = NewContactDialog()
    private val book = FakeContactBook(known = mapOf("+99365222222" to "Мама"))
    private val log = FakeCallLog(
        calls = listOf(
            CallEntry("+99365111111", null, CallKind.INCOMING, now - 60_000),
            CallEntry("+99365222222", null, CallKind.MISSED, now - 120_000),
            CallEntry("+99365333333", "Сердар", CallKind.MISSED, now - 180_000),
            CallEntry("+99365333333", "Сердар", CallKind.OUTGOING, now - 150_000),
            CallEntry("+99365222222", null, CallKind.MISSED, now - 240_000)
        )
    )

    private fun contacts(book: FakeContactBook = this.book, log: CallLogSource = this.log) =
        ContactsTool(mockk(), mockk(), SpokenPeople(log, FakeSmsSource(), book), book, dialog)

    private fun ContactsTool.add(number: String, name: String? = null): ToolExecutionResult = runBlocking {
        execute(
            buildJsonObject {
                put(ContactsTool.ARG_ACTION, ContactsTool.ACTION_ADD)
                put(ContactsTool.ARG_NUMBER, number)
                name?.let { put(ContactsTool.ARG_NAME, it) }
            }
        )
    }

    @Test
    fun `the last caller is saved without asking for the number`() {
        val result = contacts().add("последний звонивший", "Давут")
        assertTrue(result.summary, result.isSuccess)
        assertEquals("Давут", book.saved["+99365111111"])
        assertTrue("номер не должен уйти в облако с историей", result.staysOnPhone)
    }

    @Test
    fun `only the name is asked, and the next phrase answers it`() {
        val result = contacts().add("последний звонивший")
        assertEquals(ContactsTool.NEED_NAME, result.error)
        assertTrue(result.summary, result.summary.contains("+99365111111") && result.summary.endsWith("Как записать этот номер?"))
        assertNull("без имени ничего не записано", book.saved["+99365111111"])

        assertTrue(dialog.isWaiting())
        assertEquals(NewContactDialog.Answer.Name("+99365111111", "Давут Сантехник"), dialog.take("запиши как Давут сантехник.", false))
        assertFalse("вопрос закрыт", dialog.isWaiting())
    }

    @Test
    fun `the question about the name can be refused or left`() {
        contacts().add("последний звонивший")
        assertEquals(NewContactDialog.Answer.Cancelled, dialog.take("не надо", false))
        contacts().add("последний звонивший")
        assertNull("другая команда — не имя", dialog.take("включи музыку", true))
        contacts().add("последний звонивший")
        assertNull(dialog.take("А кто это вообще такой и откуда звонил?", false))
        dialog.ask("+99365111111", nowMs = 0)
        assertNull("через минуту вопрос забыт", dialog.take("Давут", false, nowMs = 61_000))
    }

    @Test
    fun `a dictated number is saved and a known one is not saved twice`() {
        assertTrue(contacts().add("+993 65 55-55-55", "Мерет").isSuccess)
        assertEquals("Мерет", book.saved["+99365555555"])
        val known = contacts().add("+99365222222", "Мамочка")
        assertTrue(known.summary, known.summary.contains("Мама"))
        assertEquals("Мама", book.saved["+99365222222"])
    }

    @Test
    fun `without access both permissions are asked at once`() {
        val result = contacts(FakeContactBook(access = false), FakeCallLog(access = false)).add("последний звонивший")
        assertEquals(ToolExecutionStatus.PERMISSION_REQUIRED, result.status)
        assertEquals(
            setOf("android.permission.READ_CALL_LOG", "android.permission.WRITE_CONTACTS"), result.missingPermissions.toSet()
        )
    }

    private class Line(val ringing: Boolean = false, val allowed: Boolean = true) : PhoneLine {
        val done = ArrayList<String>()
        override fun canControl() = allowed
        override fun isRinging() = ringing
        override fun answer() = done.add("answer")
        override fun hangUp() = ringing && done.add("hang up")
    }

    private fun ask(action: String, line: PhoneLine = Line(), log: CallLogSource = this.log) = runBlocking {
        CallsTool(log, line, book).execute(buildJsonObject { put(CallsTool.ARG_ACTION, action) })
    }

    @Test
    fun `who called is answered from the phone`() {
        val last = ask(CallsTool.LAST)
        assertTrue(last.summary, last.summary.startsWith("Последним звонил +99365111111"))
        assertTrue(last.staysOnPhone)
        val recent = ask(CallsTool.RECENT).summary
        assertTrue(recent, recent.contains("Мама") && recent.contains("раз: 2") && recent.contains("Сердар"))
    }

    @Test
    fun `a missed call that was already returned is not reminded about`() {
        val missed = ask(CallsTool.MISSED).summary
        assertTrue(missed, missed.contains("Мама"))
        assertFalse("Сердару уже перезвонили", missed.contains("Сердар"))
        assertEquals("Пропущенных звонков нет.", ask(CallsTool.MISSED, log = FakeCallLog()).summary)
    }

    @Test
    fun `a ringing call is taken or dropped, and silence is not an error of the app`() {
        val ringing = Line(ringing = true)
        assertTrue(ask(CallsTool.ANSWER, ringing).isSuccess)
        assertTrue(ask(CallsTool.HANG_UP, ringing).isSuccess)
        assertEquals(listOf("answer", "hang up"), ringing.done)
        assertEquals(CallsTool.NO_CALL, ask(CallsTool.ANSWER).error)
        assertEquals(ToolExecutionStatus.PERMISSION_REQUIRED, ask(CallsTool.ANSWER, Line(ringing = true, allowed = false)).status)
        assertEquals(ToolExecutionStatus.PERMISSION_REQUIRED, ask(CallsTool.RECENT, log = FakeCallLog(access = false)).status)
    }
}
