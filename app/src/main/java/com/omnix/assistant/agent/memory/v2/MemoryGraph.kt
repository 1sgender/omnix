package com.omnix.assistant.agent.memory.v2

/**
 * Связи между воспоминаниями в той же SQLite (отдельная графовая база не нужна).
 *
 * Узлы — факты. Сущности (проект, человек) — «якорные» факты: у проекта это
 * «project:x — is_a — project», у человека — его имя. Связь создаётся только
 * из структуры фактов (решение принадлежит проекту, новый город заменяет
 * старый), а не из совпадения слов.
 */
class MemoryGraph(private val store: MemoryStore, private val nowMs: () -> Long) {

    suspend fun link(fromId: Long, toId: Long, type: RelationType) {
        if (fromId == toId || fromId <= 0 || toId <= 0) return
        store.addRelation(MemoryRelation(fromId = fromId, toId = toId, type = type, createdAt = nowMs()))
    }

    /** Соседи факта в обе стороны (связи двунаправленно доступны для поиска). */
    suspend fun neighbors(factId: Long, types: Set<RelationType>? = null): List<Pair<RelationType, MemoryFact>> =
        store.relationsOf(factId)
            .filter { types == null || it.type in types }
            .mapNotNull { r ->
                val other = if (r.fromId == factId) r.toId else r.fromId
                store.get(other)?.let { r.type to it }
            }

    /** Все факты сущности: «что я знаю о проекте FreelanceTM». */
    suspend fun entityFacts(subject: String, statuses: Set<FactStatus> = MemoryStore.ALL_STATUSES): List<MemoryFact> =
        store.find(subject, null, statuses)

    /** Якорь проекта: создаётся при первом упоминании, имя — как сказал пользователь. */
    suspend fun ensureProject(subject: String, display: String, language: String, source: FactSource): MemoryFact {
        store.find(subject, Predicates.IS_A, MemoryStore.ALL_STATUSES).firstOrNull()?.let {
            ProjectNames.remember(subject, it.obj.takeIf { o -> o != PROJECT_MARKER } ?: display)
            return it
        }
        ProjectNames.remember(subject, display)
        val now = nowMs()
        val anchor = MemoryFact(
            subject = subject,
            predicate = Predicates.IS_A,
            obj = display,
            text = FactText.render(subject, Predicates.IS_A, display, language),
            category = FactCategory.PROJECT,
            confidence = 0.9f,
            importance = Predicates.spec(Predicates.IS_A).importance,
            source = source,
            language = language,
            sensitivity = Sensitivity.PUBLIC,
            createdAt = now
        )
        return anchor.copy(id = store.insert(anchor))
    }

    /** Цепочка замен назад: новый город → прежний → ещё более ранний. */
    suspend fun history(factId: Long, maxDepth: Int = 10): List<MemoryFact> {
        val result = ArrayList<MemoryFact>()
        var current = factId
        val seen = HashSet<Long>()
        repeat(maxDepth) {
            val older = store.relationsOf(current)
                .firstOrNull { it.type == RelationType.REPLACES && it.fromId == current && it.toId !in seen }
                ?.toId ?: return result
            seen += older
            store.get(older)?.let { result += it }
            current = older
        }
        return result
    }

    companion object {
        /** Значение is_a у якоря проекта до того, как стало известно имя. */
        const val PROJECT_MARKER = "project"
    }
}
