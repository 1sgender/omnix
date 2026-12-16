package com.omnix.assistant.agent.memory.v2.store

import com.omnix.assistant.agent.memory.dao.FactDao
import com.omnix.assistant.agent.memory.dao.MemoryDao
import com.omnix.assistant.agent.memory.dao.PreferenceDao
import com.omnix.assistant.agent.memory.entity.MemoryEntity
import com.omnix.assistant.agent.memory.v2.ExtractionResult
import com.omnix.assistant.agent.memory.v2.FactSource
import com.omnix.assistant.agent.memory.v2.FactStatus
import com.omnix.assistant.agent.memory.v2.FactText
import com.omnix.assistant.agent.memory.v2.MemoryExtractionEngine
import com.omnix.assistant.agent.memory.v2.MemoryFact
import com.omnix.assistant.agent.memory.v2.MemoryPrivacy
import com.omnix.assistant.agent.memory.v2.MemoryStore
import com.omnix.assistant.agent.memory.v2.MemoryText
import com.omnix.assistant.agent.memory.v2.Predicates
import com.omnix.assistant.agent.memory.v2.Subjects

/**
 * Перенос памяти до 2.0 (таблица `memories` и её близнецы `facts`/`preferences`)
 * в Memory 2.0 без потерь:
 *
 * - каждая запись копируется, старые таблицы НЕ меняются (откат возможен);
 * - `legacy_id` = id старой записи (уникальный индекс): повторный запуск и
 *   прерванный перенос не создают дублей — продолжают с места остановки;
 * - сохраняются даты, важность и уверенность;
 * - известные ключи (user.name, user.city, family.*, sleep.time…) становятся
 *   структурированными фактами, свободный текст разбирается правилами, а что не
 *   разобралось — сохраняется заметкой как было.
 */
class LegacyMemoryMigrator(
    private val memoryDao: MemoryDao,
    private val factDao: FactDao,
    private val preferenceDao: PreferenceDao,
    private val store: MemoryStore,
    private val extraction: MemoryExtractionEngine = MemoryExtractionEngine()
) {

    data class Report(val migrated: Int, val skipped: Int, val total: Int)

    suspend fun migrate(): Report {
        val memories = memoryDao.getAllMemoriesForVectorSearch()
        // Точное значение по ключу хранили близнецы: «Маму пользователя зовут Айна» → «Айна».
        val twins = factDao.getAllFacts().associate { it.factKey to it.factValue } +
            preferenceDao.getAllPreferences().associate { it.prefKey to it.prefValue }
        var migrated = 0
        var skipped = 0
        for (m in memories) {
            if (store.byLegacyId(m.id) != null) {
                skipped++
                continue
            }
            store.insert(convert(m, m.keyName?.let { twins[it] }))
            migrated++
        }
        // Близнецы без записи в memories (бывало после ручного удаления): переносятся отдельно.
        val keys = memories.mapNotNull { it.keyName }.toSet()
        for (f in factDao.getAllFacts()) {
            if (f.factKey in keys) continue
            val legacyId = FACTS_ID_OFFSET - f.id
            if (store.byLegacyId(legacyId) != null) { skipped++; continue }
            store.insert(convert(MemoryEntity(id = legacyId, type = "FACT", keyName = f.factKey, content = f.factValue, confidence = f.confidence, createdAt = f.updatedAt, updatedAt = f.updatedAt, lastAccessedAt = f.updatedAt), f.factValue))
            migrated++
        }
        for (p in preferenceDao.getAllPreferences()) {
            if (p.prefKey in keys) continue
            val legacyId = PREFERENCES_ID_OFFSET - p.id
            if (store.byLegacyId(legacyId) != null) { skipped++; continue }
            store.insert(convert(MemoryEntity(id = legacyId, type = "PREFERENCE", keyName = p.prefKey, content = p.prefValue, createdAt = p.updatedAt, updatedAt = p.updatedAt, lastAccessedAt = p.updatedAt), p.prefValue))
            migrated++
        }
        return Report(migrated, skipped, memories.size)
    }

    private suspend fun convert(m: MemoryEntity, rawValue: String? = null): MemoryFact {
        val key = m.keyName?.lowercase()
        val value = rawValue ?: valueOf(m)
        val language = MemoryText.language(m.content)
        val known: Triple<String, String, String>? = when (key) {
            "user.name" -> Triple(Subjects.USER, Predicates.NAME, value)
            "user.city" -> Triple(Subjects.USER, Predicates.LIVES_IN, value)
            "user.car" -> Triple(Subjects.USER, Predicates.OWNS, value)
            "user.wishlist" -> Triple(Subjects.USER, Predicates.WANTS, value)
            "sleep.time" -> Triple(Subjects.USER, Predicates.SLEEP_TIME, normalizeTime(value))
            "wake.time" -> Triple(Subjects.USER, Predicates.WAKE_TIME, normalizeTime(value))
            "family.mother" -> Triple(Subjects.person("mother"), Predicates.NAME, value)
            "family.father" -> Triple(Subjects.person("father"), Predicates.NAME, value)
            "family.wife" -> Triple(Subjects.person("wife"), Predicates.NAME, value)
            "family.husband" -> Triple(Subjects.person("husband"), Predicates.NAME, value)
            "macro.custom" -> Triple(Subjects.USER, Predicates.SCENARIO, value)
            else -> null
        }
        val structured = known ?: parsed(value) ?: Triple(Subjects.USER, Predicates.NOTE, m.content)
        val (subject, predicate, obj) = structured
        val text = FactText.render(subject, predicate, obj, language)
        return MemoryFact(
            subject = subject,
            predicate = predicate,
            obj = obj,
            text = text,
            category = Predicates.spec(predicate).category,
            confidence = m.confidence.coerceIn(0.1f, 1f),
            importance = m.importance.coerceIn(0.1f, 1f),
            source = FactSource.LEGACY,
            language = language,
            sensitivity = MemoryPrivacy.classify(predicate, obj, m.content),
            status = FactStatus.ACTIVE,
            createdAt = m.createdAt,
            updatedAt = m.updatedAt,
            legacyId = m.id,
            accessCount = m.accessCount,
            lastAccessedAt = m.lastAccessedAt
        )
    }

    /** «Профессия/компания пользователя: я работаю программистом» → works_as программист. */
    private fun parsed(value: String): Triple<String, String, String>? {
        val r = extraction.extractFast("запомни: $value") as? ExtractionResult.Facts ?: return null
        val c = r.candidates.firstOrNull { it.predicate != Predicates.NOTE } ?: return null
        return Triple(c.subject, c.predicate, c.obj)
    }

    /** Старое содержимое «Город проживания пользователя: Мары» → «Мары». */
    private fun valueOf(m: MemoryEntity): String {
        val content = m.content.trim()
        val afterColon = content.substringAfter(": ", "").trim()
        val keyed = m.keyName != null && afterColon.isNotEmpty()
        val named = NAMED.find(content)?.groupValues?.get(1)
        return when {
            keyed && content.startsWith("${m.keyName}:") -> content.substringAfter(":").trim()
            keyed -> afterColon
            m.keyName != null && named != null -> named
            else -> content
        }.ifEmpty { content }
    }

    private fun normalizeTime(value: String): String {
        val m = Regex("(\\d{1,2})(?:[:.](\\d{2}))?").find(value) ?: return value
        return "${m.groupValues[1].padStart(2, '0')}:${m.groupValues[2].ifEmpty { "00" }}"
    }

    companion object {
        private val NAMED = Regex("зовут\\s+(\\p{L}[\\p{L}-]+)\\s*$")

        /** legacy_id для строк facts/preferences без записи в memories: отрицательные, чтобы не пересечься с id memories. */
        const val FACTS_ID_OFFSET = -1_000_000_000L
        const val PREFERENCES_ID_OFFSET = -2_000_000_000L
    }
}
