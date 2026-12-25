package com.omnix.assistant.agent.memory.copy

import com.omnix.assistant.agent.memory.v2.BackupPayload
import com.omnix.assistant.agent.memory.v2.MemoryBackupCodec
import com.omnix.assistant.agent.memory.v2.MemoryBackupException
import com.omnix.assistant.agent.memory.v2.MemoryBackupService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** Что показать на экране «Сохранение памяти» и в списке «Я». */
data class MemoryCopyState(
    val enabled: Boolean = true,
    /** Google-аккаунт, в котором лежит память; null — человек ещё не вошёл. */
    val account: String? = null,
    val phoneAt: Long = 0,
    val accountAt: Long = 0,
    /** В аккаунт давно не сохраняется: пора позвать человека. Одна ночь без интернета — ещё не повод. */
    val accountLate: Boolean = false
)

/**
 * Память живёт в Google-аккаунте человека: вошёл на новом телефоне — OMNIX его уже знает (решение
 * владельца 25.12.2026). Там же лежит ключ; у нас нет ни ключа, ни копии. Второй экземпляр — в
 * «Загрузках» телефона. Входят факты, дневник, скрытое и история чата; файл шифруется здесь, до записи.
 */
class MemoryCopies(
    private val source: CopySource,
    private val notes: CopyNotes,
    private val phone: CopyPlace,
    private val folderOf: (account: String) -> AccountFolder,
    private val workDir: () -> File,
    private val iterations: Int = MemoryBackupCodec.DEFAULT_ITERATIONS,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    enum class Outcome { DONE, NOTHING_TO_SAVE, OFF, FAILED }

    /** Что вернулось при входе. [unread] — копии, которые не открылись. */
    data class Welcome(val facts: Int, val messages: Int, val unread: Int)

    private val mutex = Mutex()
    private val _state = MutableStateFlow(now())
    val state: StateFlow<MemoryCopyState> = _state.asStateFlow()

    fun refresh() {
        _state.value = now()
    }

    private fun now() = MemoryCopyState(
        enabled = notes.enabled,
        account = notes.account,
        phoneAt = notes.phoneAt,
        accountAt = notes.accountAt,
        accountLate = notes.account != null && notes.accountFailed && nowMs() - notes.accountAt > LATE_MS
    )

    /** Ключ копий; придумывается при первом обращении. null — ключ телефона недоступен. */
    private fun code(): String? = notes.code ?: CopyCode.create().let {
        notes.code = it
        // Ключ недоступен — код не сохранился, и копию с ним потом не открыл бы никто.
        notes.code
    }

    /**
     * Войти в аккаунт: его ключ становится ключом этого телефона, а память со всех телефонов
     * человека собирается здесь. Пока всё не прочитано, вход не засчитан. null — память недоступна.
     * @throws IOException Google недоступен
     */
    suspend fun signIn(account: String): Welcome? = mutex.withLock { join(account) }.also { refresh() }

    private suspend fun join(account: String): Welcome? {
        val folder = folderOf(account)
        val key = folder.key() ?: code()?.also { folder.putKey(it) } ?: return null
        var welcome = Welcome(0, 0, 0)
        for (copy in folder.others()) {
            val file = copy.read()
            val report = try {
                source.restore(MemoryBackupCodec.read(file.inputStream(), key.toCharArray())) ?: return null
            } catch (_: MemoryBackupException) {
                welcome = welcome.copy(unread = welcome.unread + 1)
                continue
            }
            welcome = welcome.copy(facts = welcome.facts + report.added, messages = welcome.messages + report.messages)
        }
        if (notes.code != key) {
            notes.code = key
            if (notes.code != key) return null
            notes.phonePrint = null
        }
        notes.account = account
        notes.accountAt = 0
        notes.accountPrint = null
        notes.accountFailed = false
        return welcome
    }

    /** Сделать копию сейчас. Без изменений с прошлого раза файл не переписывается. */
    suspend fun make(): Outcome = mutex.withLock { write() }.also { refresh() }

    /** Первая копия после установки; дальше — по ночам. */
    suspend fun makeFirst(): Outcome = if (notes.phoneAt > 0) Outcome.DONE else make()

    private suspend fun write(): Outcome {
        val erasing = notes.eraseDue
        val folder = notes.account?.let(folderOf)
        var done = !erasing || (phone.erase() && folder?.erase() != false)
        if (!notes.enabled && !erasing) return Outcome.OFF
        val payload = source.content() ?: return Outcome.FAILED
        // Пустая память прежнюю копию не заменяет — кроме случая, когда память стёрли намеренно.
        if (payload.isEmpty && !erasing) return Outcome.NOTHING_TO_SAVE
        val print = printOf(payload)
        val toPhone = notes.enabled && !payload.isEmpty && (erasing || print != notes.phonePrint)
        val lost = folder != null && notes.accountPrint != null && !folder.kept()
        val toAccount = folder?.takeIf { erasing || lost || print != notes.accountPrint }
        if (!toPhone && toAccount == null) return finished(done)
        val code = code() ?: return Outcome.FAILED
        val file = File(workDir(), "memory-copy.tmp")
        try {
            file.outputStream().use { MemoryBackupCodec.write(payload, code.toCharArray(), it, iterations) }
            if (toPhone) {
                if (phone.put(file)) {
                    notes.phoneAt = nowMs()
                    notes.phonePrint = print
                } else {
                    done = false
                }
            }
            if (toAccount != null) {
                // Вместе с копией мог пропасть и ключ: без него копию не открыть.
                if (lost && toAccount.key() == null) toAccount.putKey(code)
                notes.accountFailed = !toAccount.put(file)
                if (notes.accountFailed) {
                    done = false
                } else {
                    notes.accountAt = nowMs()
                    notes.accountPrint = print
                }
            }
            return finished(done)
        } catch (_: IOException) {
            return Outcome.FAILED
        } finally {
            file.delete()
        }
    }

    private fun finished(done: Boolean): Outcome {
        if (done) notes.eraseDue = false
        return if (done) Outcome.DONE else Outcome.FAILED
    }

    /**
     * Память или историю стёрли (с разрешения админа) — стёртое не должно остаться и в копиях.
     * Копии телефона удаляются сразу, в аккаунте — все, со всех телефонов; без связи — при следующей попытке.
     */
    suspend fun eraseOld() {
        mutex.withLock {
            notes.eraseDue = true
            notes.phoneAt = 0
            notes.phonePrint = null
            write()
        }
        refresh()
    }

    /**
     * Вернуть память из файла на телефоне. [typed] — прежний код или пароль файла; null — открыть ключом аккаунта.
     * null в ответе — память недоступна. @throws MemoryBackupException файл не открылся
     */
    suspend fun restore(from: String, open: () -> InputStream, typed: String? = null): MemoryBackupService.ImportReport? {
        val payload = read(open, typed ?: code() ?: return null)
        val report = mutex.withLock { source.restore(payload) } ?: return null
        notes.opened = notes.opened + from
        return report
    }

    private fun read(open: () -> InputStream, typed: String): BackupPayload {
        val variants = listOfNotNull(CopyCode.normalize(typed), typed).distinct()
        variants.dropLast(1).forEach { variant ->
            try {
                return open().use { MemoryBackupCodec.read(it, variant.toCharArray()) }
            } catch (e: MemoryBackupException) {
                if (e.kind != MemoryBackupException.Kind.WRONG_PASSWORD) throw e
            }
        }
        return open().use { MemoryBackupCodec.read(it, variants.last().toCharArray()) }
    }

    fun setEnabled(enabled: Boolean) {
        notes.enabled = enabled
        refresh()
    }

    private fun printOf(p: BackupPayload): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun add(any: Any?) = digest.update("$any\n".toByteArray())
        p.facts.forEach(::add)
        p.relations.forEach(::add)
        p.hidden.forEach(::add)
        p.chat.forEach(::add)
        p.hiddenTalks.forEach(::add)
        add(p.journal)
        add(p.preferences)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        /** Два дня: ночь без интернета или выключенный телефон — обычное дело. */
        const val LATE_MS = 2 * 24 * 60 * 60 * 1000L
    }
}
