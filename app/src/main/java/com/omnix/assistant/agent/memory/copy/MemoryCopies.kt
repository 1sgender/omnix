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
import java.io.OutputStream
import java.security.MessageDigest

/** Что показать на экране «Копия памяти» и на главной. */
data class MemoryCopyState(
    val enabled: Boolean = true,
    val phoneAt: Long = 0,
    val cloudChosen: Boolean = false,
    val cloudAt: Long = 0,
    val cloudFailed: Boolean = false,
    val codeSaved: Boolean = false,
    /** Приложение новое: предложить вернуть память из копии. */
    val offerRestore: Boolean = false,
    /** Копия уже есть, а код человек ещё не записал. */
    val askToSaveCode: Boolean = false
)

/**
 * Копия памяти, которая делается сама: факты, дневник, скрытое и история чата, чтобы переустановка
 * ничего не стирала (решение владельца 24.12.2026). Файл шифруется здесь, до записи куда-либо:
 * ни Google, ни другое приложение без кода его не прочитают.
 */
class MemoryCopies(
    private val source: CopySource,
    private val notes: CopyNotes,
    private val phone: CopyPlace,
    private val cloud: CopyPlace,
    private val workDir: () -> File,
    private val iterations: Int = MemoryBackupCodec.DEFAULT_ITERATIONS,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    enum class Outcome { DONE, NOTHING_TO_SAVE, OFF, FAILED }

    private val mutex = Mutex()
    private val _state = MutableStateFlow(MemoryCopyState())
    val state: StateFlow<MemoryCopyState> = _state.asStateFlow()

    suspend fun refresh() {
        val now = nowMs()
        _state.value = MemoryCopyState(
            enabled = notes.enabled,
            phoneAt = notes.phoneAt,
            cloudChosen = notes.cloud != null,
            cloudAt = notes.cloudAt,
            cloudFailed = notes.cloudFailed,
            codeSaved = notes.codeSaved,
            offerRestore = !notes.offerClosed && notes.phoneAt == 0L && source.isNew(),
            askToSaveCode = notes.enabled && !notes.codeSaved && notes.phoneAt > 0 && now >= notes.remindAfter
        )
    }

    /** Код этой копии; придумывается при первом обращении. null — ключ телефона недоступен. */
    fun code(): String? = notes.code ?: CopyCode.create().let {
        notes.code = it
        // Ключ недоступен — код не сохранился, и копию с ним потом не открыл бы никто.
        notes.code
    }

    /** Сделать копию сейчас. Без изменений с прошлого раза файл не переписывается. */
    suspend fun make(): Outcome = mutex.withLock { write() }.also { refresh() }

    /** Первая копия после установки; дальше — по ночам. */
    suspend fun makeFirst(): Outcome = if (notes.phoneAt > 0) Outcome.DONE else make()

    private suspend fun write(): Outcome {
        val erasing = notes.eraseDue
        var done = !erasing || (phone.erase() && cloud.erase())
        if (!notes.enabled && !erasing) return Outcome.OFF
        val payload = source.content() ?: return Outcome.FAILED
        // Пустая память прежнюю копию не заменяет — кроме случая, когда память стёрли намеренно.
        if (payload.isEmpty && !erasing) return Outcome.NOTHING_TO_SAVE
        val print = printOf(payload)
        val toPhone = notes.enabled && !payload.isEmpty && (erasing || print != notes.phonePrint)
        val toCloud = notes.cloud != null && (erasing || print != notes.cloudPrint)
        if (!toPhone && !toCloud) return finished(done)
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
            if (toCloud) {
                notes.cloudFailed = !cloud.put(file)
                if (notes.cloudFailed) {
                    done = false
                } else {
                    notes.cloudAt = nowMs()
                    notes.cloudPrint = print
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
     * Копии телефона удаляются сразу, облако перезаписывается; без связи — при следующей попытке.
     */
    suspend fun eraseOld() {
        mutex.withLock {
            notes.eraseDue = true
            notes.phoneAt = 0
            notes.phonePrint = null
            notes.offerClosed = true
            write()
        }
        refresh()
    }

    /** Копия в файл, который человек выбрал сам, со своим паролем. */
    suspend fun export(out: OutputStream, password: CharArray): Int? {
        val payload = source.content() ?: return null
        MemoryBackupCodec.write(payload, password, out, iterations)
        return payload.facts.size
    }

    /**
     * Вернуть память из копии. [typed] — код (как угодно набранный) или свой пароль. null — память недоступна.
     * @throws MemoryBackupException файл не открылся
     */
    suspend fun restore(from: String, open: () -> InputStream, typed: String): MemoryBackupService.ImportReport? {
        val (payload, secret) = read(open, typed)
        val report = mutex.withLock { source.restore(payload) } ?: return null
        notes.opened = notes.opened + from
        notes.offerClosed = true
        // Один код навсегда: копии этой установки открываются тем же, что человек уже записал.
        if (!notes.codeSaved) saveCode(secret)
        refresh()
        return report
    }

    private fun read(open: () -> InputStream, typed: String): Pair<BackupPayload, String> {
        val variants = listOfNotNull(CopyCode.normalize(typed), typed).distinct()
        variants.dropLast(1).forEach { variant ->
            try {
                return open().use { MemoryBackupCodec.read(it, variant.toCharArray()) } to variant
            } catch (e: MemoryBackupException) {
                if (e.kind != MemoryBackupException.Kind.WRONG_PASSWORD) throw e
            }
        }
        return open().use { MemoryBackupCodec.read(it, variants.last().toCharArray()) } to variants.last()
    }

    suspend fun setEnabled(enabled: Boolean) {
        notes.enabled = enabled
        refresh()
    }

    /** Свой пароль вместо кода; старые файлы открываются прежним, новая копия — уже этим. */
    suspend fun setPassword(password: String) {
        saveCode(password)
        make()
    }

    private fun saveCode(secret: String) {
        notes.code = secret
        notes.codeSaved = notes.code == secret
        notes.phonePrint = null
        notes.cloudPrint = null
    }

    suspend fun codeWrittenDown() {
        notes.codeSaved = true
        refresh()
    }

    suspend fun remindLater() {
        notes.remindAfter = nowMs() + REMIND_MS
        refresh()
    }

    suspend fun closeOffer() {
        notes.offerClosed = true
        refresh()
    }

    /** Файл в облаке, который создал человек; null — больше туда не писать (сам файл остаётся). */
    suspend fun setCloud(uri: String?): Outcome {
        notes.cloud = uri
        notes.cloudAt = 0
        notes.cloudPrint = null
        notes.cloudFailed = false
        return if (uri == null) Outcome.DONE.also { refresh() } else make()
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
        const val REMIND_MS = 7 * 24 * 60 * 60 * 1000L
    }
}
