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
import java.io.IOException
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
        override var account: String? = null
        override val phoneId = "phone"
        override var accountFailed = false
        override var opened: Set<String> = emptySet()
        override var phoneAt = 0L
        override var accountAt = 0L
        override var phonePrint: String? = null
        override var accountPrint: String? = null
        override var eraseDue = false
    }

    private class Place(var works: Boolean = true) : CopyPlace {
        val files = ArrayList<ByteArray>()
        override suspend fun put(file: File): Boolean {
            if (works) files += file.readBytes()
            return works
        }
        override suspend fun erase(): Boolean = works.also { if (it) files.clear() }
    }

    /** Скрытая папка одного аккаунта, общая для всех его телефонов. */
    private class Account {
        val files = LinkedHashMap<String, ByteArray>()
        var key: String? = null
        var online = true
        fun checked() { if (!online) throw IOException("offline") }

        fun seenFrom(phone: String) = object : AccountFolder {
            override suspend fun key(): String? { checked(); return key }
            override suspend fun putKey(key: String) { checked(); this@Account.key = key }
            override suspend fun others(): List<PhoneMemory> {
                checked()
                return files.filterKeys { it != phone }.map { (name, bytes) -> PhoneMemory(name) { bytes } }
            }
            override suspend fun kept() = !online || phone in files
            override suspend fun put(file: File): Boolean = online.also { if (it) files[phone] = file.readBytes() }
            override suspend fun erase(): Boolean = online.also { if (it) files.clear() }
        }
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
    private class Phone(vararg said: CopiedMessage, val google: Account = Account(), val name: String = "S24") : CopySource {
        val store = InMemoryMemoryStore()
        val chat = Chat(*said)
        val hidden = HiddenMemory(Storage())
        val notes = Notes()
        val downloads = Place()
        var now = 1_000L
        val copies = MemoryCopies(this, notes, downloads, { google.seenFrom(name) }, { dir }, ITERATIONS) { now }
        val past = SaidMemory(chat, hidden)
        override suspend fun content(): BackupPayload? = MemoryBackupService(store, chat)
            .snapshot(null, MemoryPreferences(), null, hidden.factsToCopy()!!, hidden.talksToCopy()!!)
        override suspend fun restore(payload: BackupPayload) = MemoryBackupService(store, chat).restore(payload, hidden)
        suspend fun restore(file: ByteArray, typed: String? = null) = copies.restore("file", { file.inputStream() }, typed)
    }

    private fun user(id: Long, text: String) = CopiedMessage(id, "user", id * 10, 1, text)

    @Test
    fun `a new phone knows the person as soon as they sign in`() = runBlocking {
        val google = Account()
        val old = Phone(user(1, "мою собаку зовут Рекс"), user(2, "я живу на улице Навои дом пять"), google = google)
        assertEquals(MemoryCopies.Welcome(0, 0, 0), old.copies.signIn(ME))
        assertEquals(MemoryCopies.Outcome.DONE, old.copies.make())
        assertEquals(ME, old.copies.state.value.account)

        val fresh = Phone(google = google, name = "новый")
        assertNull(fresh.copies.state.value.account)
        assertEquals(2, fresh.copies.signIn(ME)!!.messages)
        assertEquals(old.chat.list.map { it.text }, fresh.chat.list.map { it.text })
        // Ключ один на аккаунт: копию нового телефона открывает и старый.
        assertEquals(old.notes.code, fresh.notes.code)
    }

    @Test
    fun `two phones of one person never overwrite each other`() = runBlocking {
        val google = Account()
        val first = Phone(user(1, "мою собаку зовут Рекс"), google = google, name = "первый")
        val second = Phone(user(1, "ключи у соседа"), google = google, name = "второй")
        for (phone in listOf(first, second)) {
            phone.copies.signIn(ME)
            phone.copies.make()
        }
        assertEquals(setOf("первый", "второй"), google.files.keys)
        val third = Phone(google = google, name = "третий")
        third.copies.signIn(ME)
        assertEquals(setOf("мою собаку зовут Рекс", "ключи у соседа"), third.chat.list.map { it.text }.toSet())
    }

    @Test
    fun `without google nobody is signed in and nothing is lost`() = runBlocking {
        val google = Account().apply { online = false }
        val phone = Phone(user(1, "мою собаку зовут Рекс"), google = google)
        assertTrue(runCatching { phone.copies.signIn(ME) }.exceptionOrNull() is IOException)
        assertNull(phone.copies.state.value.account)
        assertEquals(1, phone.chat.list.size)
        google.online = true
        phone.copies.signIn(ME)
        assertEquals(MemoryCopies.Outcome.DONE, phone.copies.make())
        assertEquals(1, google.files.size)
    }

    @Test
    fun `one broken copy does not close the door`() = runBlocking {
        val google = Account()
        Phone(user(1, "мою собаку зовут Рекс"), google = google, name = "целый").copies.run { signIn(ME); make() }
        google.files["испорченный"] = ByteArray(200) { 7 }
        val welcome = Phone(google = google, name = "новый").copies.signIn(ME)!!
        assertEquals(1, welcome.messages)
        assertEquals(1, welcome.unread)
    }

    @Test
    fun `signing in again does not bring back what was deleted since the last copy`() = runBlocking {
        val phone = Phone(user(1, "мою собаку зовут Рекс"), user(2, "лишнее"))
        phone.copies.signIn(ME)
        phone.copies.make()
        phone.chat.list.removeAll { it.text == "лишнее" }
        phone.copies.signIn(ME)
        assertEquals(listOf("мою собаку зовут Рекс"), phone.chat.list.map { it.text })
    }

    @Test
    fun `a copy wiped from another phone is put back together with the key`() = runBlocking {
        val google = Account()
        val phone = Phone(user(1, "мою собаку зовут Рекс"), google = google)
        phone.copies.signIn(ME)
        phone.copies.make()
        google.files.clear()
        google.key = null
        assertEquals(MemoryCopies.Outcome.DONE, phone.copies.make())
        assertEquals(1, Phone(google = google, name = "новый").copies.signIn(ME)!!.messages)
    }

    @Test
    fun `one night offline is not a problem, several days are`() = runBlocking {
        val google = Account()
        val phone = Phone(user(1, "мою собаку зовут Рекс"), google = google)
        phone.copies.signIn(ME)
        phone.copies.make()
        google.online = false
        phone.chat.list += user(2, "ещё у меня есть кот")
        phone.now += Duration.ofHours(24).toMillis()
        assertEquals(MemoryCopies.Outcome.FAILED, phone.copies.make())
        assertFalse(phone.copies.state.value.accountLate)
        phone.now += Duration.ofHours(48).toMillis()
        phone.copies.make()
        assertTrue(phone.copies.state.value.accountLate)
        google.online = true
        phone.copies.make()
        assertFalse(phone.copies.state.value.accountLate)
    }

    @Test
    fun `a file from the phone opens with the account key or with its old code`() = runBlocking {
        val google = Account()
        val before = Phone(user(1, "мою собаку зовут Рекс"))
        before.copies.make()
        val old = before.downloads.files.single()
        val phone = Phone(google = google, name = "новый")
        phone.copies.signIn(ME)
        val wrong = runCatching { phone.restore(old) }.exceptionOrNull()
        assertEquals(MemoryBackupException.Kind.WRONG_PASSWORD, (wrong as MemoryBackupException).kind)
        assertEquals(1, phone.restore(old, before.notes.code!!.lowercase().replace("-", " "))!!.messages)
        phone.copies.make()
        assertEquals(0, phone.restore(phone.downloads.files.last())!!.messages)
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
    fun `erased memory disappears from every copy, even if google was unreachable`() = runBlocking {
        val google = Account()
        Phone(user(1, "мою собаку зовут Рекс"), google = google, name = "второй").copies.run { signIn(ME); make() }
        val phone = Phone(user(1, "мою собаку зовут Рекс"), google = google)
        phone.copies.signIn(ME)
        phone.copies.make()

        phone.chat.list.clear()
        google.online = false
        phone.copies.eraseOld()
        assertTrue(phone.downloads.files.isEmpty())
        assertTrue(phone.notes.eraseDue)

        google.online = true
        assertEquals(MemoryCopies.Outcome.DONE, phone.copies.make())
        assertFalse(phone.notes.eraseDue)
        val left = MemoryBackupCodec.read(google.files.values.single().inputStream(), phone.notes.code!!.toCharArray())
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
        const val ME = "mergen@example.com"

        /** Меньше кодек не принимает; с рабочими 600 000 прогон шёл бы минуты. */
        const val ITERATIONS = 100_000
        val dir: File = Files.createTempDirectory("omnix-copy").toFile().apply { deleteOnExit() }
    }
}
