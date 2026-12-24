package com.omnix.assistant.agent.memory.v2

import com.omnix.assistant.agent.memory.v2.recall.HiddenMemory
import com.omnix.assistant.agent.memory.v2.recall.HiddenSpan
import com.omnix.assistant.agent.memory.v2.recall.HiddenStorage
import com.omnix.assistant.agent.memory.v2.recall.RequestKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Просили забыть на старом телефоне — новый, загрузив копию, тоже не вспоминает. */
class HiddenInBackupTest {

    private class Storage(var spans: List<HiddenSpan>? = emptyList()) : HiddenStorage {
        override fun load(): List<HiddenSpan>? = spans
        override fun save(spans: List<HiddenSpan>) { this.spans = spans }
    }

    private val password = "correct horse battery".toCharArray()

    private fun phone(hidden: HiddenMemory) = OmniMemory2(InMemoryMemoryStore(), hiddenFacts = hidden::facts)

    private fun file(payload: BackupPayload): ByteArray =
        ByteArrayOutputStream().also { MemoryBackupCodec.write(payload, password, it, 100_000) }.toByteArray()

    private suspend fun OmniMemory2.tell(vararg facts: Pair<String, String>): List<Long> = facts.map { (predicate, value) ->
        store.insert(
            MemoryFact(
                id = 0, subject = "user", predicate = predicate, obj = value, text = value, category = FactCategory.LOCATION,
                confidence = 1f, importance = 0.5f, source = FactSource.USER_STATEMENT, language = "ru",
                sensitivity = Sensitivity.PERSONAL, status = FactStatus.ACTIVE, createdAt = 1, updatedAt = 1,
                validFrom = null, validUntil = null, accessCount = 0, lastAccessedAt = 0
            )
        )
    }

    @Test
    fun `what was hidden stays hidden on the new phone and can be brought back`() = runBlocking {
        val oldHidden = HiddenMemory(Storage())
        val old = phone(oldHidden)
        // Лишняя запись сдвигает номера: на новом телефоне они другие.
        val (name, street, office) = old.tell("name" to "Аман", "address" to "улица Навои", "office" to "дом 5")
        assertTrue(name < street)
        oldHidden.update {
            listOf(street, office).mapIndexed { i, id -> HiddenSpan(i + 1L, RequestKind.FORGET, -id, "", "забудь мои адреса", 7, requestTurnId = 40) }
        }

        val bytes = file(MemoryBackupService(old.store).snapshot(null, MemoryPreferences(), null, oldHidden.factsToCopy()!!))
        val newHidden = HiddenMemory(Storage())
        val new = phone(newHidden)
        new.tell("city" to "Мары", "work" to "школа")
        MemoryBackupService(new.store).restore(MemoryBackupCodec.read(ByteArrayInputStream(bytes), password), newHidden::hideCopied)

        fun usable() = runBlocking { VisibleMemoryStore(new.store, newHidden::facts).find(null, null, MemoryStore.CURRENT).map { it.obj }.toSet() }
        assertTrue(usable().none { it == "улица Навои" || it == "дом 5" })
        assertTrue("Мары" in usable())

        val request = newHidden.requests().single()
        assertEquals("забудь мои адреса", request.topic)
        assertEquals(2, request.places)
        newHidden.restore(request.requestTurnId)
        assertTrue(usable().containsAll(listOf("улица Навои", "дом 5")))
    }

    @Test
    fun `a copy without hidden facts still opens in the previous version`() = runBlocking {
        val memory = phone(HiddenMemory(Storage()))
        memory.tell("name" to "Аман")
        val payload = MemoryBackupService(memory.store).snapshot(null, MemoryPreferences(), null, emptyList())
        assertEquals(1, payload.schemaVersion)
        assertEquals(1, file(payload)[11].toInt())
    }

    @Test
    fun `an unreadable hidden list stops the copy`() {
        assertNull(HiddenMemory(Storage(null)).factsToCopy())
    }
}
