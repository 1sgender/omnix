package com.omnix.assistant.agent.calls

import com.omnix.assistant.agent.contacts.ContactBook
import com.omnix.assistant.agent.messages.sms.FakeSmsSource
import com.omnix.assistant.agent.messages.sms.SmsEntry
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.model.ToolExecutionStatus
import com.omnix.assistant.agent.tools.communication.MessageArgs
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Журнал звонков для тестов: новые первыми. */
class FakeCallLog(private val access: Boolean = true, private val calls: List<CallEntry> = emptyList()) : CallLogSource {
    override fun hasAccess(): Boolean = access
    override fun latest(limit: Int): List<CallEntry> = calls.sortedByDescending { it.atMs }.take(limit)
}

/** Телефонная книга для тестов. */
class FakeContactBook(private val access: Boolean = true, known: Map<String, String> = emptyMap()) : ContactBook {
    val saved = LinkedHashMap(known)
    override fun canWrite(): Boolean = access
    override fun nameOf(number: String): String? = saved[number]
    override fun add(name: String, number: String): Boolean {
        saved[number] = name
        return true
    }
}

class SpokenPeopleTest {

    private val now = 1_798_000_000_000L
    private val calls = listOf(
        CallEntry("+993 65 11-11-11", null, CallKind.INCOMING, now - 1_000),
        CallEntry("+99365222222", "Мерет", CallKind.OUTGOING, now - 500),
        CallEntry("+99365333333", "Мама", CallKind.MISSED, now - 9_000)
    )
    private val sms = listOf(
        SmsEntry(1, "TMCELL", "TMCELL", "Баланс", now - 10, read = true),
        SmsEntry(2, "+99365444444", "Сердар", "Буду", now - 20, read = true)
    )

    private fun people(log: CallLogSource = FakeCallLog(calls = calls), smsAccess: Boolean = true) =
        SpokenPeople(log, FakeSmsSource(smsAccess, sms), FakeContactBook(known = mapOf("+99365111111" to "Давут")))

    private fun call(tool: String, recipient: String, vararg more: Pair<String, String>) = ToolCall(
        tool,
        buildJsonObject {
            put("recipient", recipient)
            more.forEach { (key, value) -> put(key, value) }
        }
    )

    @Test
    fun `a person can be named by what happened on the phone`() {
        val expected = mapOf(
            "последнего позвонившего мне человека" to PhoneReference.LAST_CALLER,
            "последний звонивший" to PhoneReference.LAST_CALLER,
            "последнему звонившему" to PhoneReference.LAST_CALLER,
            "тот, кто мне последний звонил" to PhoneReference.LAST_CALLER,
            "кто мне только что звонил" to PhoneReference.LAST_CALLER,
            "last caller" to PhoneReference.LAST_CALLER,
            "last_caller" to PhoneReference.LAST_CALLER,
            "последний пропущенный" to PhoneReference.LAST_MISSED,
            "последний набранный" to PhoneReference.LAST_DIALED,
            "тому, кому я последний раз звонил" to PhoneReference.LAST_DIALED,
            "автор последней смс" to PhoneReference.LAST_SMS_SENDER,
            "тому кто написал последнюю смс" to PhoneReference.LAST_SMS_SENDER
        )
        expected.forEach { (words, reference) -> assertEquals(words, reference, PhoneReference.parse(words)) }
        listOf("Давут", "мама", "последний герой", "Сергей Последнев", "+99365111111", "звонарь", "").forEach {
            assertNull(it, PhoneReference.parse(it))
        }
    }

    @Test
    fun `the number is taken from the phone and named from contacts`() {
        assertEquals("+99365111111" to "Давут", found(PhoneReference.LAST_CALLER))
        assertEquals("+99365333333" to "Мама", found(PhoneReference.LAST_MISSED))
        assertEquals("+99365222222" to "Мерет", found(PhoneReference.LAST_DIALED))
        // Служба с именем вместо номера — не человек, которому пишут.
        assertEquals("+99365444444" to "Сердар", found(PhoneReference.LAST_SMS_SENDER))
    }

    private fun found(reference: PhoneReference): Pair<String, String?> =
        (people().find(reference, now) as SpokenPeople.Found.Person).let { it.number to it.name }

    @Test
    fun `the call goes to the number and the question names the person`() {
        val filled = people().fill(call("communication.call", "последний звонивший")) as SpokenPeople.Filled.Call
        assertEquals("+99365111111", MessageArgs.recipient(filled.call.arguments))
        assertTrue(MessageArgs.label(filled.call.arguments).contains("Давут"))
    }

    @Test
    fun `a name put next to the number by someone else is thrown away`() {
        val forged = call("communication.call", "+99365999999", MessageArgs.PHONE_NAME to "Мама")
        val filled = people().fill(forged) as SpokenPeople.Filled.Call
        assertFalse(MessageArgs.PHONE_NAME in filled.call.arguments)
        assertFalse(MessageArgs.label(filled.call.arguments).contains("Мама"))
    }

    @Test
    fun `ordinary names and other tools are left alone`() {
        val byName = call("communication.call", "Давут")
        assertSame(byName, (people().fill(byName) as SpokenPeople.Filled.Call).call)
        val other = call("device.open_app", "последний звонивший")
        assertSame(other, (people().fill(other) as SpokenPeople.Filled.Call).call)
    }

    @Test
    fun `without access the phone asks for it, and an empty log is a plain answer`() {
        val closed = people(FakeCallLog(access = false)).fill(call("communication.call", "последний звонивший"))
        assertEquals(ToolExecutionStatus.PERMISSION_REQUIRED, (closed as SpokenPeople.Filled.Stop).result.status)
        assertEquals(listOf("android.permission.READ_CALL_LOG"), closed.result.missingPermissions)

        val empty = people(FakeCallLog()).fill(call("communication.sms", "последний звонивший")) as SpokenPeople.Filled.Stop
        assertEquals(SpokenPeople.NOBODY, empty.result.error)
    }

    @Test
    fun `a hidden number is said to be hidden`() {
        val hidden = people(FakeCallLog(calls = listOf(CallEntry("", null, CallKind.INCOMING, now - 1_000))))
        val why = (hidden.find(PhoneReference.LAST_CALLER, now) as SpokenPeople.Found.Nobody).why
        assertTrue(why, why.contains("номер скрыт"))
    }
}
