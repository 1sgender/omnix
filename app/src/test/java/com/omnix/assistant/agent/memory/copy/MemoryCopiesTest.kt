package com.omnix.assistant.agent.memory.copy

import com.omnix.assistant.agent.memory.v2.BackupPayload
import com.omnix.assistant.agent.memory.v2.ChatCopy
import com.omnix.assistant.agent.memory.v2.CopiedMessage
import com.omnix.assistant.agent.memory.v2.InMemoryMemoryStore
import com.omnix.assistant.agent.memory.v2.MemoryBackupCodec
import com.omnix.assistant.agent.memory.v2.MemoryBackupException
import com.omnix.assistant.agent.memory.v2.MemoryBackupService
import com.omnix.assistant.agent.memory.v2.MemoryPreferences
import com.omnix.assistant.agent.memory.v2.recall.HiddenMemory
import com.omnix.assistant.agent.memory.v2.recall.HiddenSpan
import com.omnix.assistant.agent.memory.v2.recall.HiddenStorage
import com.omnix.assistant.agent.memory.v2.recall.RequestKind
import com.omnix.assistant.agent.memory.v2.recall.SaidLog
import com.omnix.assistant.agent.memory.v2.recall.SaidMemory
import com.omnix.assistant.agent.memory.v2.recall.SaidTurn
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.LocalDateTime

/** Копия памяти, которая делается сама: переустановка ничего не стирает, скрытое и стёртое не возвращается. */
class MemoryCopiesTest {

    private class Notes : CopyNotes {
        override var enabled = true
        override var code: String? = null
        override var codeSaved = false
        override var cloud: String? = null
        override var cloudFailed = false
        override var opened: Set<String> = emptySet()
        override var phoneAt = 0L
        override var cloudAt = 0L
        override var phonePrint: String? = null
        override var cloudPrint: String? = null
        override var eraseDue = false
        override var offerClosed = false
    }

    private class Place(var works: Boolean = true) : CopyPlace {
        val files = ArrayList<ByteArray>()
        override suspend fun put(file: File): Boolean {
            if (works) files += file.readBytes()
            return works
        }
        override suspend fun erase(): Boolean = works.also { if (it) files.clear() }
    }

    private class Storage : HiddenStorage {
        var spans: List<HiddenSpan> = emptyList()
        override fun load(): List<HiddenSpan> = spans
        override fun save(spans: List<HiddenSpan>) { this.spans = spans }
    }

    private class Chat(vararg said: CopiedMessage) : ChatCopy, SaidLog {
        val list = said.toMutableList()
        var onAdded: suspend () -> Unit = {}
        override suspend fun all(): List<CopiedMessage> = list.toList()
        override suspend fun add(messages: List<CopiedMessage>): ChatCopy.Added {
            val ids = HashMap<Long, Long>()
            val before = list.size
            for (m in messages) {
                val here = list.firstOrNull { it.atMs == m.atMs && it.text == m.text }
                ids[m.id] = here?.id ?: ((list.maxOfOrNull { it.id } ?: 0) + 1).also { list += m.copy(id = it) }
            }
            onAdded()
            return ChatCopy.Added(ids, list.size - before)
        }
        override suspend fun turns() = list.sortedBy { it.atMs }.map { SaidTurn(it.id, it.conversation, it.atMs, it.text, it.role == "user") }
        override suspend fun stamp() = "${list.size}:${list.maxOfOrNull { it.id }}"
        override suspend fun existing(ids: Set<Long>) = list.map { it.id }.filter { it in ids }.toSet()
    }

    /** Телефон: память, чат, скрытое и копии. */
    private class Phone(vararg said: CopiedMessage) : CopySource {
        val store = InMemoryMemoryStore()
        val chat = Chat(*said)
        val hidden = HiddenMemory(Storage())
        val notes = Notes()
        val downloads = Place()
        val drive = Place()
        var now = 1_000L
        val copies = MemoryCopies(this, notes, downloads, drive, { dir }, ITERATIONS) { now }
        val past = SaidMemory(chat, hidden)
        override suspend fun content(): BackupPayload? = MemoryBackupService(store, chat)
            .snapshot(null, MemoryPreferences(), null, hidden.factsToCopy()!!, hidden.talksToCopy()!!)
        override suspend fun restore(payload: BackupPayload) = MemoryBackupService(store, chat).restore(payload, hidden)
        override suspend fun isNew() = chat.list.isEmpty()
        suspend fun restore(file: ByteArray, typed: String) = copies.restore("file", { file.inputStream() }, typed)
    }

    private fun user(id: Long, text: String) = CopiedMessage(id, "user", id * 10, 1, text)

    @Test
    fun `a new install works by itself and the code opens the copy on another phone`() = runBlocking {
        val old = Phone(user(1, "мою собаку зовут Рекс"), user(2, "я живу на улице Навои дом пять"))
        assertEquals(MemoryCopies.Outcome.DONE, old.copies.make())
        val code = old.notes.code!!
        assertTrue(old.copies.state.value.askToSaveCode)
        old.copies.codeWrittenDown()
        assertFalse(old.copies.state.value.askToSaveCode)

        val fresh = Phone()
        fresh.copies.refresh()
        assertTrue(fresh.copies.state.value.offerRestore)
        val typed = code.lowercase().replace("-", " ")
        assertEquals(2, fresh.restore(old.downloads.files.single(), typed)!!.messages)
        assertEquals(old.chat.list.map { it.text }, fresh.chat.list.map { it.text })
        assertFalse(fresh.copies.state.value.offerRestore)
        // Второй раз записывать код не нужно: новые копии открываются тем же.
        assertEquals(code, fresh.notes.code)
        assertTrue(fresh.notes.codeSaved)
        assertEquals(0, fresh.restore(old.downloads.files.single(), code)!!.messages)
    }

    @Test
    fun `what was hidden in talks stays hidden and is never usable while restoring`() = runBlocking {
        val old = Phone(user(1, "мою собаку зовут Рекс"), user(2, "мой адрес улица Навои дом пять"), user(3, "забудь мой адрес"))
        old.hidden.update { listOf(HiddenSpan(1, RequestKind.FORGET, 2, "", "забудь мой адрес", 7, requestTurnId = 3)) }
        old.copies.make()

        val fresh = Phone(user(1, "привет"), user(2, "какая погода"))
        var duringRestore: List<SaidTurn>? = null
        fresh.chat.onAdded = { duringRestore = fresh.past.turns() }
        fresh.restore(old.downloads.files.single(), old.notes.code!!)

        assertEquals(emptyList<SaidTurn>(), duringRestore)
        val usable = fresh.past.turns().map { it.text }
        assertTrue("мою собаку зовут Рекс" in usable)
        assertTrue(usable.none { "Навои" in it })
        val request = fresh.hidden.requests().single()
        assertEquals("забудь мой адрес", request.topic)
        // Та же копия второй раз ничего не удваивает.
        fresh.restore(old.downloads.files.single(), old.notes.code!!)
        assertEquals(1, fresh.hidden.spans.value.size)
        fresh.hidden.restore(request.requestTurnId)
        assertTrue(fresh.past.turns().any { "Навои" in it.text })
    }

    @Test
    fun `messages left by a broken restore are still hidden the next time`() = runBlocking {
        val old = Phone(user(1, "мой адрес улица Навои дом пять"), user(2, "забудь мой адрес"))
        old.hidden.update { listOf(HiddenSpan(1, RequestKind.FORGET, 1, "", "забудь мой адрес", 7, requestTurnId = 2)) }
        old.copies.make()
        val fresh = Phone(*old.chat.list.toTypedArray())
        fresh.restore(old.downloads.files.single(), old.notes.code!!)
        assertTrue(fresh.past.turns().none { "Навои" in it.text })
    }

    @Test
    fun `erased memory disappears from the copies too, even if the cloud was unreachable`() = runBlocking {
        val phone = Phone(user(1, "мою собаку зовут Рекс"))
        phone.copies.setCloud("drive")
        assertEquals(1, phone.drive.files.size)

        phone.chat.list.clear()
        phone.drive.works = false
        phone.copies.eraseOld()
        assertTrue(phone.downloads.files.isEmpty())
        assertTrue(phone.notes.eraseDue)

        phone.drive.works = true
        assertEquals(MemoryCopies.Outcome.DONE, phone.copies.make())
        assertFalse(phone.notes.eraseDue)
        val left = MemoryBackupCodec.read(phone.drive.files.last().inputStream(), phone.notes.code!!.toCharArray())
        assertTrue(left.isEmpty)
    }

    @Test
    fun `an empty memory never replaces a good copy`() = runBlocking {
        val phone = Phone(user(1, "мою собаку зовут Рекс"))
        phone.copies.make()
        phone.chat.list.clear()
        assertEquals(MemoryCopies.Outcome.NOTHING_TO_SAVE, phone.copies.make())
        assertEquals(1, phone.downloads.files.size)
    }

    @Test
    fun `nothing is written when it is off or nothing changed`() = runBlocking {
        val phone = Phone(user(1, "мою собаку зовут Рекс"))
        phone.copies.make()
        phone.copies.make()
        assertEquals(1, phone.downloads.files.size)
        phone.chat.list += user(2, "ещё у меня есть кот")
        phone.copies.setEnabled(false)
        assertEquals(MemoryCopies.Outcome.OFF, phone.copies.make())
        assertEquals(1, phone.downloads.files.size)
    }

    @Test
    fun `an own password replaces the code for new copies`() = runBlocking {
        val phone = Phone(user(1, "мою собаку зовут Рекс"))
        phone.copies.make()
        phone.copies.setPassword("моя собака 2026")
        assertEquals(2, phone.downloads.files.size)
        assertFalse(phone.copies.state.value.askToSaveCode)
        assertEquals(1, Phone().restore(phone.downloads.files.last(), "моя собака 2026")!!.messages)
        val wrong = runCatching { Phone().restore(phone.downloads.files.last(), "не тот пароль") }.exceptionOrNull()
        assertEquals(MemoryBackupException.Kind.WRONG_PASSWORD, (wrong as MemoryBackupException).kind)
    }

    @Test
    fun `a code is read however it is typed and an own password is left alone`() {
        val code = CopyCode.create()
        assertEquals(code, CopyCode.normalize(" " + code.lowercase().replace("-", "") + " "))
        assertNull(CopyCode.normalize("моя собака 2026"))
        assertEquals(100, (1..100).map { CopyCode.create() }.toSet().size)
    }

    @Test
    fun `the copy waits for the night`() {
        assertEquals(Duration.ofHours(2), MemoryCopyWorker.untilNight(LocalDateTime.of(2026, 12, 25, 1, 0)))
        assertEquals(Duration.ofHours(9), MemoryCopyWorker.untilNight(LocalDateTime.of(2026, 12, 24, 18, 0)))
    }

    private companion object {
        /** Меньше кодек не принимает; с рабочими 600 000 прогон шёл бы минуты. */
        const val ITERATIONS = 100_000
        val dir: File = Files.createTempDirectory("omnix-copy").toFile().apply { deleteOnExit() }
    }
}
