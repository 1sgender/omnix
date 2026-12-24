package com.omnix.assistant.agent.memory.v2

import com.omnix.assistant.agent.memory.v2.recall.HiddenMemory
import com.omnix.assistant.agent.memory.v2.recall.HiddenSpan
import com.omnix.assistant.agent.memory.v2.recall.RequestKind
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Почему резервная копия не открылась. */
class MemoryBackupException(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Kind {
        /** Не файл OMNIX Memory Backup или он обрезан/испорчен. */
        CORRUPTED,
        /** Неверный пароль или содержимое подменено (GCM-тег не сошёлся — различить нельзя). */
        WRONG_PASSWORD,
        /** Файл из более новой версии OMNIX. */
        UNSUPPORTED_VERSION,
        /** Слишком большой файл (защита от «zip-бомбы»). */
        TOO_LARGE,
        /** Пароль короче допустимого. */
        WEAK_PASSWORD
    }
}

/** Запись, которую просили не вспоминать: [request] объединяет скрытое одной просьбой. */
data class HiddenFact(val factId: Long, val kind: RequestKind, val topic: String, val createdAt: Long, val request: Long)

/** Реплика из истории чата. Фото и документы в копию не входят, только текст. */
data class CopiedMessage(val id: Long, val role: String, val atMs: Long, val conversation: Long, val text: String)

/** История чата для копии: на телефоне — Room, в тестах — список. */
interface ChatCopy {
    suspend fun all(): List<CopiedMessage>

    /** Добавляет то, чего на телефоне ещё нет. */
    suspend fun add(messages: List<CopiedMessage>): Added

    /** @param ids номер из копии → номер на этом телефоне. @param count сколько реплик здесь не было. */
    class Added(val ids: Map<Long, Long>, val count: Int)
}

/** Что лежит в резервной копии. Ключи Android Keystore туда не входят: на новом телефоне — свои. */
data class BackupPayload(
    val schemaVersion: Int,
    val createdAt: Long,
    val facts: List<MemoryFact>,
    val relations: List<MemoryRelation>,
    /** Дневник дня как есть (JSON записей) или null. */
    val journal: String?,
    val preferences: MemoryPreferences,
    /** Модель векторов: на новом телефоне векторы пересчитываются, в файл они не пишутся. */
    val embeddingModel: String?,
    /** Без этого списка новый телефон снова вспомнил бы то, что просили забыть. */
    val hidden: List<HiddenFact> = emptyList(),
    val chat: List<CopiedMessage> = emptyList(),
    /** Скрытое в разговорах: номера реплик — из [chat]. */
    val hiddenTalks: List<HiddenSpan> = emptyList()
) {
    val isEmpty: Boolean get() = facts.isEmpty() && chat.isEmpty() && (journal.isNullOrBlank() || journal.trim() == "[]")
}

/**
 * OMNIX Memory Backup — переносимый зашифрованный файл памяти.
 *
 * ```
 * «OMNIXMEM» | формат u16 | схема u16 | KDF u8 | итерации u32 | соль 16 | nonce 12 | AES-256-GCM(gzip(данные))
 * ```
 * Ключ — PBKDF2-HMAC-SHA256 из пароля (600 000 итераций, рекомендация OWASP
 * 2023; Argon2id потребовал бы нативную библиотеку). Весь заголовок — AAD:
 * подмена итераций, соли или версии ломает тег. Внутри данных — счётчики и
 * SHA-256 содержимого: обрезанный или склеенный файл не восстановится
 * наполовину. Без Firebase и сервера: файл сохраняет и открывает сам
 * пользователь (Storage Access Framework).
 */
object MemoryBackupCodec {

    const val FORMAT_VERSION = 1
    const val SCHEMA_VERSION = 3

    /** Номер — самый старый из возможных: копию без нового откроет и прежняя версия OMNIX. */
    fun schemaFor(hidden: List<HiddenFact>, chat: List<CopiedMessage>): Int = when {
        chat.isNotEmpty() -> SCHEMA_VERSION
        hidden.isNotEmpty() -> 2
        else -> 1
    }
    const val MIN_PASSWORD = 8
    const val DEFAULT_ITERATIONS = 600_000
    private const val MAGIC = "OMNIXMEM"
    private const val KDF_PBKDF2_SHA256 = 1
    private const val SALT = 16
    private const val NONCE = 12
    private const val TAG_BITS = 128
    private const val KEY_BITS = 256
    private const val HEADER = 8 + 2 + 2 + 1 + 4 + SALT + NONCE
    private const val MAX_FILE = 64L shl 20
    private const val MAX_PLAIN = 256L shl 20
    private const val MIN_ITERATIONS = 100_000
    private const val MAX_ITERATIONS = 10_000_000

    fun write(
        payload: BackupPayload,
        password: CharArray,
        out: OutputStream,
        iterations: Int = DEFAULT_ITERATIONS,
        random: SecureRandom = SecureRandom()
    ) {
        if (password.size < MIN_PASSWORD) throw MemoryBackupException(MemoryBackupException.Kind.WEAK_PASSWORD, "password too short")
        val salt = ByteArray(SALT).also { random.nextBytes(it) }
        val nonce = ByteArray(NONCE).also { random.nextBytes(it) }
        val header = ByteBuffer.allocate(HEADER)
            .put(MAGIC.toByteArray(Charsets.US_ASCII))
            .putShort(FORMAT_VERSION.toShort())
            .putShort(payload.schemaVersion.toShort())
            .put(KDF_PBKDF2_SHA256.toByte())
            .putInt(iterations)
            .put(salt)
            .put(nonce)
            .array()
        val plain = gzip(PayloadText.encode(payload).toByteArray(Charsets.UTF_8))
        val key = deriveKey(password, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(header)
        out.write(header)
        out.write(cipher.doFinal(plain))
        out.flush()
        key.fill(0)
    }

    fun read(input: InputStream, password: CharArray): BackupPayload {
        val bytes = readLimited(input)
        if (bytes.size < HEADER + TAG_BITS / 8) throw corrupted("file too short")
        val header = bytes.copyOfRange(0, HEADER)
        val buf = ByteBuffer.wrap(header)
        val magic = ByteArray(MAGIC.length).also { buf.get(it) }
        if (String(magic, Charsets.US_ASCII) != MAGIC) throw corrupted("not an OMNIX memory backup")
        val format = buf.short.toInt()
        val schema = buf.short.toInt()
        val kdf = buf.get().toInt()
        val iterations = buf.int
        if (format > FORMAT_VERSION || schema > SCHEMA_VERSION) {
            throw MemoryBackupException(MemoryBackupException.Kind.UNSUPPORTED_VERSION, "format $format schema $schema")
        }
        if (format < 1 || kdf != KDF_PBKDF2_SHA256 || iterations !in MIN_ITERATIONS..MAX_ITERATIONS) throw corrupted("bad header")
        val salt = ByteArray(SALT).also { buf.get(it) }
        val nonce = ByteArray(NONCE).also { buf.get(it) }
        val key = deriveKey(password, salt, iterations)
        val plain = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(header)
            cipher.doFinal(bytes, HEADER, bytes.size - HEADER)
        } catch (e: AEADBadTagException) {
            throw MemoryBackupException(MemoryBackupException.Kind.WRONG_PASSWORD, "wrong password or modified file", e)
        } catch (e: GeneralSecurityException) {
            throw corrupted("decrypt: ${e.javaClass.simpleName}", e)
        } finally {
            key.fill(0)
        }
        val text = String(gunzip(plain), Charsets.UTF_8)
        return PayloadText.decode(text)
    }

    private fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun readLimited(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > MAX_FILE) throw MemoryBackupException(MemoryBackupException.Kind.TOO_LARGE, "backup too large")
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun gzip(data: ByteArray): ByteArray = ByteArrayOutputStream().also { bos ->
        GZIPOutputStream(bos).use { it.write(data) }
    }.toByteArray()

    private fun gunzip(data: ByteArray): ByteArray = try {
        GZIPInputStream(ByteArrayInputStream(data)).use { zin ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(BUFFER)
            var total = 0L
            while (true) {
                val n = zin.read(buffer)
                if (n < 0) break
                total += n
                if (total > MAX_PLAIN) throw MemoryBackupException(MemoryBackupException.Kind.TOO_LARGE, "backup content too large")
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
    } catch (e: java.io.IOException) {
        throw corrupted("gzip: ${e.javaClass.simpleName}", e)
    }

    private fun corrupted(message: String, cause: Throwable? = null) =
        MemoryBackupException(MemoryBackupException.Kind.CORRUPTED, message, cause)

    private const val BUFFER = 64 * 1024
}

/**
 * Текст данных копии: строка на запись, поля через TAB, всё пользовательское —
 * в Base64 (TAB и перевод строки в тексте не ломают формат). Последняя строка —
 * счётчики и SHA-256 всех предыдущих строк.
 */
internal object PayloadText {
    private const val HEAD = "OMNIX-MEMORY-PAYLOAD"
    private val B64 = Base64.getEncoder()
    private val UNB64 = Base64.getDecoder()

    fun encode(p: BackupPayload): String {
        val lines = ArrayList<String>()
        lines += "$HEAD\t${p.schemaVersion}\t${p.createdAt}\t${p.embeddingModel?.let(::b64) ?: "-"}"
        lines += "S\t${if (p.preferences.enabled) 1 else 0}\t${if (p.preferences.cloudPersonal) 1 else 0}"
        for (f in p.facts) {
            lines += listOf(
                "F", f.id, b64(f.subject), f.predicate, b64(f.obj), b64(f.text), f.category.name, f.confidence, f.importance,
                f.source.name, f.language.ifEmpty { "-" }, f.sensitivity.name, f.status.name, f.createdAt, f.updatedAt,
                f.validFrom ?: "-", f.validUntil ?: "-", f.accessCount, f.lastAccessedAt
            ).joinToString("\t")
        }
        for (r in p.relations) lines += "R\t${r.fromId}\t${r.toId}\t${r.type.name}\t${r.createdAt}"
        p.journal?.let { lines += "J\t${b64(it)}" }
        for (h in p.hidden) lines += "H\t${h.factId}\t${h.kind.name}\t${b64(h.topic)}\t${h.createdAt}\t${h.request}"
        for (m in p.chat) lines += "M\t${m.id}\t${m.role}\t${m.atMs}\t${m.conversation}\t${b64(m.text)}"
        for (s in p.hiddenTalks) {
            lines += "T\t${s.kind.name}\t${s.turnId}\t${b64(s.quote)}\t${b64(s.topic)}\t${s.createdAt}\t${s.requestTurnId}\t${if (s.rough) 1 else 0}"
        }
        val body = lines.joinToString("\n")
        return "$body\nEND\t${p.facts.size}\t${p.relations.size}\t${sha256(body)}"
    }

    fun decode(text: String): BackupPayload {
        val endAt = text.lastIndexOf("\nEND\t")
        if (endAt < 0) throw corrupted("no end marker")
        val body = text.substring(0, endAt)
        val end = text.substring(endAt + 1).trim().split('\t')
        if (end.size != 4 || sha256(body) != end[3]) throw corrupted("checksum mismatch")
        val lines = body.split('\n')
        val head = lines.first().split('\t')
        if (head.size != 4 || head[0] != HEAD) throw corrupted("bad payload head")
        var prefs = MemoryPreferences()
        val facts = ArrayList<MemoryFact>()
        val relations = ArrayList<MemoryRelation>()
        var journal: String? = null
        val hidden = ArrayList<HiddenFact>()
        val chat = ArrayList<CopiedMessage>()
        val talks = ArrayList<HiddenSpan>()
        try {
            for (line in lines.drop(1)) {
                val p = line.split('\t')
                when (p[0]) {
                    "S" -> prefs = MemoryPreferences(enabled = p[1] == "1", cloudPersonal = p[2] == "1")
                    "F" -> facts += MemoryFact(
                        id = p[1].toLong(), subject = unb64(p[2]), predicate = p[3], obj = unb64(p[4]), text = unb64(p[5]),
                        category = enumValueOf(p[6]), confidence = p[7].toFloat(), importance = p[8].toFloat(),
                        source = enumValueOf(p[9]), language = p[10].takeIf { it != "-" }.orEmpty(),
                        sensitivity = enumValueOf(p[11]), status = enumValueOf(p[12]), createdAt = p[13].toLong(),
                        updatedAt = p[14].toLong(), validFrom = p[15].takeIf { it != "-" }?.toLong(),
                        validUntil = p[16].takeIf { it != "-" }?.toLong(), accessCount = p[17].toInt(), lastAccessedAt = p[18].toLong()
                    )
                    "R" -> relations += MemoryRelation(0L, p[1].toLong(), p[2].toLong(), enumValueOf(p[3]), p[4].toLong())
                    "J" -> journal = unb64(p[1])
                    "H" -> hidden += HiddenFact(p[1].toLong(), enumValueOf(p[2]), unb64(p[3]), p[4].toLong(), p[5].toLong())
                    "M" -> chat += CopiedMessage(p[1].toLong(), p[2], p[3].toLong(), p[4].toLong(), unb64(p[5]))
                    "T" -> talks += HiddenSpan(
                        id = talks.size + 1L, kind = enumValueOf(p[1]), turnId = p[2].toLong(), quote = unb64(p[3]), topic = unb64(p[4]),
                        createdAt = p[5].toLong(), requestTurnId = p[6].toLong(), rough = p[7] == "1"
                    )
                    else -> throw corrupted("unknown record")
                }
            }
        } catch (e: RuntimeException) {
            throw corrupted("bad record: ${e.javaClass.simpleName}", e)
        }
        if (facts.size != end[1].toIntOrNull() || relations.size != end[2].toIntOrNull()) throw corrupted("count mismatch")
        return BackupPayload(
            schemaVersion = head[1].toInt(),
            createdAt = head[2].toLong(),
            facts = facts,
            relations = relations,
            journal = journal,
            preferences = prefs,
            embeddingModel = head[3].takeIf { it != "-" }?.let(::unb64),
            hidden = hidden,
            chat = chat,
            hiddenTalks = talks
        )
    }

    private fun b64(s: String): String = B64.encodeToString(s.toByteArray(Charsets.UTF_8))
    private fun unb64(s: String): String = String(UNB64.decode(s), Charsets.UTF_8)

    private fun sha256(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun corrupted(message: String, cause: Throwable? = null) =
        MemoryBackupException(MemoryBackupException.Kind.CORRUPTED, message, cause)
}

/**
 * Экспорт и импорт памяти: снимок всех фактов (с историей) и связей; при
 * импорте — слияние без дублей, id пересчитываются, связи переносятся.
 */
class MemoryBackupService(
    private val store: MemoryStore,
    private val chat: ChatCopy? = null,
    private val nowMs: () -> Long = System::currentTimeMillis
) {

    data class ImportReport(val added: Int, val skipped: Int, val relations: Int, val messages: Int = 0)

    suspend fun snapshot(
        journal: String?,
        preferences: MemoryPreferences,
        embeddingModel: String?,
        hidden: List<HiddenFact> = emptyList(),
        hiddenTalks: List<HiddenSpan> = emptyList()
    ): BackupPayload {
        val facts = ArrayList<MemoryFact>()
        var after = 0L
        while (true) {
            val page = store.page(MemoryStore.ALL_STATUSES - FactStatus.DELETED, after, PAGE)
            if (page.isEmpty()) break
            facts += page.filter { it.status != FactStatus.DELETED }
            after = page.last().id
        }
        val ids = facts.map { it.id }.toSet()
        val relations = store.allRelations().filter { it.fromId in ids && it.toId in ids }
        val kept = hidden.filter { it.factId in ids }
        val said = newest(chat?.all().orEmpty())
        val turns = said.mapTo(HashSet()) { it.id }
        return BackupPayload(
            MemoryBackupCodec.schemaFor(kept, said), nowMs(), facts, relations, journal, preferences, embeddingModel,
            kept, said, hiddenTalks.filter { it.turnId in turns }
        )
    }

    /** Очень длинная история целиком в файл не войдёт: остаётся самое новое. */
    private fun newest(messages: List<CopiedMessage>): List<CopiedMessage> {
        var left = MAX_CHAT_CHARS
        val kept = messages.sortedByDescending { it.atMs }.takeWhile { m ->
            left -= m.text.length
            left >= 0
        }
        return kept.sortedWith(compareBy({ it.atMs }, { it.id }))
    }

    /**
     * Слияние: такой же факт (субъект, предикат, значение, актуальность) и такая же реплика не дублируются.
     * Пока скрытое из копии не встало на место, [hidden] не даёт пользоваться памятью: ни одного ответа с ним не будет.
     */
    suspend fun restore(payload: BackupPayload, hidden: HiddenMemory? = null): ImportReport =
        if (hidden == null) add(payload, null) else hidden.whileRestoring { add(payload, hidden) }

    private suspend fun add(payload: BackupPayload, hiding: HiddenMemory?): ImportReport {
        val said = if (payload.chat.isEmpty()) null else chat?.add(payload.chat)
        // Просьба, которой на этом телефоне нет, — отрицательный номер: с чужой репликой не совпадёт.
        fun request(id: Long) = said?.ids?.get(id) ?: -kotlin.math.abs(id)
        // Уже скрытое второй раз не записывается; скрытое в копии скрыто и здесь, даже если реплика уже была.
        val already = hiding?.load()?.spans?.value.orEmpty().mapTo(HashSet()) { it.turnId to it.quote }
        hiding?.hideCopied(
            payload.hiddenTalks.mapNotNull { talk ->
                said?.ids?.get(talk.turnId)?.takeIf { (it to talk.quote) !in already }
                    ?.let { here -> talk.copy(turnId = here, requestTurnId = request(talk.requestTurnId)) }
            }
        )
        val hidden = payload.hidden.associateBy { it.factId }
        val existing = HashSet<String>()
        var after = 0L
        while (true) {
            val page = store.page(MemoryStore.ALL_STATUSES, after, PAGE)
            if (page.isEmpty()) break
            page.forEach { existing += identity(it) }
            after = page.last().id
        }
        val idMap = HashMap<Long, Long>()
        var added = 0
        var skipped = 0
        for (f in payload.facts.sortedBy { it.id }) {
            val key = identity(f)
            if (key in existing) {
                skipped++
                continue
            }
            val newId = store.insert(f.copy(id = 0L, source = if (f.source == FactSource.LEGACY) FactSource.BACKUP else f.source, legacyId = null))
            idMap[f.id] = newId
            hidden[f.id]?.let { h ->
                hiding?.hideCopied(listOf(HiddenSpan(0, h.kind, -newId, "", h.topic, h.createdAt, requestTurnId = request(h.request))))
            }
            existing += key
            added++
        }
        var relations = 0
        for (r in payload.relations) {
            val from = idMap[r.fromId] ?: continue
            val to = idMap[r.toId] ?: continue
            store.addRelation(r.copy(id = 0L, fromId = from, toId = to))
            relations++
        }
        return ImportReport(added, skipped, relations, said?.count ?: 0)
    }

    private fun identity(f: MemoryFact): String =
        "${f.subject}|${f.predicate}|${ObjectKeys.of(f.predicate, f.obj)}|${f.status == FactStatus.ACTIVE}"

    private companion object {
        const val PAGE = 500

        /** Годы переписки: дальше файл не поместился бы в память слабого телефона. */
        const val MAX_CHAT_CHARS = 12_000_000
    }
}
