package com.omnix.assistant.agent.memory.v2

/** Что изменилось в памяти после реплики. */
sealed interface MemoryChange {
    /** Новый факт. */
    data class Added(val fact: MemoryFact) : MemoryChange
    /** Новое значение вместо старого: старое стало историей ([FactStatus.HISTORICAL] / [FactStatus.SUPERSEDED]). */
    data class Updated(val fact: MemoryFact, val previous: List<MemoryFact>) : MemoryChange
    /** То же самое сказано ещё раз: выше уверенность, свежее время. */
    data class Confirmed(val fact: MemoryFact) : MemoryChange
    /** «Больше не …»: факт закрыт. */
    data class Closed(val facts: List<MemoryFact>) : MemoryChange
    /** Противоречие: оба значения помечены, решит следующий ответ пользователя. */
    data class Disputed(val fact: MemoryFact, val conflictsWith: MemoryFact) : MemoryChange
}

/**
 * Temporal Memory Engine: решает, чем является кандидат — новым фактом,
 * обновлением, уточнением, противоречием или закрытием — и применяет это, не
 * уничтожая прошлое.
 *
 * - «Я живу в Ашхабаде» → «Я переехал в Мары»: Ашхабад HISTORICAL, Мары ACTIVE, Мары REPLACES Ашхабад.
 * - Без слова о переезде и почти сразу другое значение — противоречие: старое DISPUTED, связь CONTRADICTS.
 * - Неуверенное «кажется…» против уверенного старого — новое DISPUTED, старое остаётся.
 * - Время события берётся только из фразы; нет — validFrom/validUntil остаются пустыми.
 */
class TemporalMemoryEngine(
    private val store: MemoryStore,
    private val graph: MemoryGraph,
    private val nowMs: () -> Long
) {

    suspend fun apply(candidates: List<FactCandidate>): List<MemoryChange> {
        val changes = ArrayList<MemoryChange>()
        for (c in candidates) changes += applyOne(c)
        return changes
    }

    private suspend fun applyOne(c: FactCandidate): List<MemoryChange> {
        if (c.predicate == Predicates.IS_A && Subjects.isProject(c.subject)) {
            val existed = store.find(c.subject, Predicates.IS_A, MemoryStore.ALL_STATUSES).firstOrNull()
            val anchor = graph.ensureProject(c.subject, c.entityDisplay ?: c.obj, c.language, c.source)
            return listOf(if (existed == null) MemoryChange.Added(anchor) else MemoryChange.Confirmed(anchor))
        }
        val result = when (c.change) {
            ChangeKind.NEGATION -> negate(c)
            ChangeKind.PAST -> past(c)
            ChangeKind.STATE, ChangeKind.CHANGE -> assert(c)
        }
        linkToEntities(c, result)
        return result
    }

    // --------------------------------------------------------------- состояния

    private suspend fun assert(c: FactCandidate): List<MemoryChange> {
        val spec = Predicates.spec(c.predicate)
        val key = ObjectKeys.of(c.predicate, c.obj)
        val current = store.find(c.subject, c.predicate, MemoryStore.CURRENT_AND_DISPUTED)
        val changes = ArrayList<MemoryChange>()

        current.firstOrNull { ObjectKeys.of(it.predicate, it.obj) == key }?.let { same ->
            val confirmed = same.copy(
                status = FactStatus.ACTIVE,
                confidence = maxOf(same.confidence, c.confidence),
                updatedAt = nowMs(),
                validFrom = same.validFrom ?: c.validFrom,
                text = FactText.render(same.subject, same.predicate, same.obj, same.language)
            )
            store.update(confirmed)
            changes += MemoryChange.Confirmed(confirmed)
            // Противоречие разрешено: остальные значения этого SINGLE-предиката — история.
            if (spec.cardinality == Cardinality.SINGLE) {
                current.filter { it.id != same.id && it.status == FactStatus.DISPUTED }.forEach {
                    store.update(withStatus(it, FactStatus.SUPERSEDED, null))
                    graph.link(confirmed.id, it.id, RelationType.REPLACES)
                }
            }
            return changes
        }

        val now = nowMs()
        if (spec.cardinality == Cardinality.SINGLE && current.isNotEmpty()) {
            val old = current.maxBy { it.updatedAt }
            val hedged = c.confidence < old.confidence - DISPUTE_CONFIDENCE_GAP
            val quickFlip = c.change == ChangeKind.STATE && now - old.updatedAt < CONTRADICTION_WINDOW_MS &&
                old.source != FactSource.LEGACY
            if (hedged) {
                val disputed = insert(c, FactStatus.DISPUTED)
                graph.link(disputed.id, old.id, RelationType.CONTRADICTS)
                return listOf(MemoryChange.Disputed(disputed, old))
            }
            if (quickFlip) {
                val fresh = insert(c, FactStatus.ACTIVE)
                val oldDisputed = withStatus(old, FactStatus.DISPUTED, null)
                store.update(oldDisputed)
                graph.link(fresh.id, old.id, RelationType.CONTRADICTS)
                return listOf(MemoryChange.Disputed(fresh, oldDisputed))
            }
            val fresh = insert(c, FactStatus.ACTIVE)
            val previous = current.map { prev ->
                // Сказано «переехал» — прежнее было правдой и закончилось; просто новое значение — прежнее вытеснено.
                val status = if (c.change == ChangeKind.CHANGE) FactStatus.HISTORICAL else FactStatus.SUPERSEDED
                val closed = withStatus(prev, status, c.validFrom ?: prev.validUntil)
                store.update(closed)
                graph.link(fresh.id, prev.id, RelationType.REPLACES)
                closed
            }
            changes += MemoryChange.Updated(fresh, previous)
            rememberPrevious(c, fresh, previous)
            return changes
        }

        // MULTI: противоположное значение («люблю X» после «не люблю X») закрывается.
        val closed = ArrayList<MemoryFact>()
        spec.opposite?.let { opposite ->
            store.find(c.subject, opposite, MemoryStore.CURRENT_AND_DISPUTED)
                .filter { ObjectKeys.of(it.predicate, it.obj) == key }
                .forEach { contrary ->
                    val status = if (c.change == ChangeKind.CHANGE) FactStatus.HISTORICAL else FactStatus.SUPERSEDED
                    val updated = withStatus(contrary, status, c.validFrom)
                    store.update(updated)
                    closed += updated
                }
        }
        val fresh = insert(c, FactStatus.ACTIVE)
        closed.forEach { graph.link(fresh.id, it.id, if (c.predicate == Predicates.ABANDONED) RelationType.REPLACES else RelationType.CONTRADICTS) }
        changes += if (closed.isEmpty()) MemoryChange.Added(fresh) else MemoryChange.Updated(fresh, closed)
        rememberPrevious(c, fresh, closed)
        return changes
    }

    /** «Переехал из Ашхабада в Мары», а про Ашхабад раньше не говорили — он тоже попадает в историю. */
    private suspend fun rememberPrevious(c: FactCandidate, fresh: MemoryFact, alreadyClosed: List<MemoryFact>) {
        val previous = c.previousObj ?: return
        val key = ObjectKeys.of(c.predicate, previous)
        if (alreadyClosed.any { ObjectKeys.of(it.predicate, it.obj) == key }) return
        val known = store.find(c.subject, c.predicate, MemoryStore.ALL_STATUSES).firstOrNull { ObjectKeys.of(it.predicate, it.obj) == key }
        val old = known ?: insert(c.copy(obj = previous, previousObj = null, validFrom = null), FactStatus.HISTORICAL)
            .let { store.get(it.id) ?: it }
        if (known != null && known.isActive) store.update(withStatus(known, FactStatus.HISTORICAL, c.validFrom))
        graph.link(fresh.id, old.id, RelationType.REPLACES)
    }

    private suspend fun negate(c: FactCandidate): List<MemoryChange> {
        val current = store.find(c.subject, c.predicate, MemoryStore.CURRENT_AND_DISPUTED)
        val key = ObjectKeys.of(c.predicate, c.obj)
        val targets = if (c.obj == MemoryExtractionEngine.ANY) current else current.filter { ObjectKeys.of(it.predicate, it.obj) == key }
        if (targets.isNotEmpty()) {
            val closed = targets.map { withStatus(it, FactStatus.HISTORICAL, c.validFrom).also { f -> store.update(f) } }
            return listOf(MemoryChange.Closed(closed))
        }
        if (c.obj == MemoryExtractionEngine.ANY) return emptyList()
        // «Больше не люблю кофе», а о любви к кофе не знали: запоминаем как прошлое.
        val past = insert(c, FactStatus.HISTORICAL, validUntil = c.validFrom)
        return listOf(MemoryChange.Added(past))
    }

    private suspend fun past(c: FactCandidate): List<MemoryChange> {
        val key = ObjectKeys.of(c.predicate, c.obj)
        val known = store.find(c.subject, c.predicate, MemoryStore.ALL_STATUSES).firstOrNull { ObjectKeys.of(it.predicate, it.obj) == key }
        if (known != null) {
            val updated = known.copy(confidence = maxOf(known.confidence, c.confidence), updatedAt = nowMs())
            store.update(updated)
            return listOf(MemoryChange.Confirmed(updated))
        }
        val fact = insert(c.copy(validFrom = null), FactStatus.HISTORICAL, validUntil = null)
        // Прошлое значение рядом с нынешним: связь «нынешнее заменило прошлое».
        store.find(c.subject, c.predicate, MemoryStore.CURRENT).firstOrNull()?.let { graph.link(it.id, fact.id, RelationType.REPLACES) }
        return listOf(MemoryChange.Added(fact))
    }

    // ------------------------------------------------------------------- связи

    /**
     * Проектный факт принадлежит якорю проекта; отказ от технологии закрывает её
     * использование в ЭТОМ проекте и не трогает другие. Решение или событие,
     * где назван известный проект, связывается с ним.
     */
    private suspend fun linkToEntities(c: FactCandidate, changes: List<MemoryChange>) {
        val facts = changes.mapNotNull {
            when (it) {
                is MemoryChange.Added -> it.fact
                is MemoryChange.Updated -> it.fact
                is MemoryChange.Confirmed -> it.fact
                is MemoryChange.Disputed -> it.fact
                is MemoryChange.Closed -> null
            }
        }
        if (facts.isEmpty()) return
        if (Subjects.isProject(c.subject)) {
            val anchor = graph.ensureProject(c.subject, c.entityDisplay ?: c.subject.removePrefix("project:"), c.language, c.source)
            facts.forEach { graph.link(it.id, anchor.id, RelationType.BELONGS_TO) }
            return
        }
        if (c.predicate in PROJECT_LINKABLE) {
            val anchors = store.find(null, Predicates.IS_A, MemoryStore.CURRENT).filter { Subjects.isProject(it.subject) }
            val words = MemoryText.words(MemoryText.fold(c.obj)).toSet()
            for (anchor in anchors) {
                val name = MemoryText.key(anchor.obj)
                if (name.isNotEmpty() && name in words) {
                    val type = if (c.predicate == Predicates.DECISION) RelationType.BELONGS_TO else RelationType.ASSOCIATED_WITH
                    facts.forEach { graph.link(it.id, anchor.id, type) }
                }
            }
        }
    }

    // ---------------------------------------------------------------- запись

    private suspend fun insert(c: FactCandidate, status: FactStatus, validUntil: Long? = null): MemoryFact {
        val now = nowMs()
        val spec = Predicates.spec(c.predicate)
        val text = FactText.render(c.subject, c.predicate, c.obj, c.language, status)
        val explicitBoost = if (c.source == FactSource.USER_EXPLICIT) EXPLICIT_IMPORTANCE_BOOST else 0f
        val fact = MemoryFact(
            subject = c.subject,
            predicate = c.predicate,
            obj = c.obj,
            text = text,
            category = spec.category,
            confidence = c.confidence,
            importance = (spec.importance + explicitBoost).coerceAtMost(1f),
            source = c.source,
            language = c.language,
            sensitivity = MemoryPrivacy.classify(c.predicate, c.obj, text),
            status = status,
            createdAt = now,
            updatedAt = now,
            validFrom = if (status == FactStatus.HISTORICAL && c.change == ChangeKind.NEGATION) null else c.validFrom,
            validUntil = validUntil
        )
        if (Subjects.isProject(c.subject)) c.entityDisplay?.let { ProjectNames.remember(c.subject, it) }
        val id = store.insert(fact)
        return fact.copy(id = id)
    }

    private fun withStatus(fact: MemoryFact, status: FactStatus, validUntil: Long?): MemoryFact = fact.copy(
        status = status,
        validUntil = validUntil ?: fact.validUntil,
        updatedAt = nowMs(),
        text = FactText.render(fact.subject, fact.predicate, fact.obj, fact.language, status)
    )

    companion object {
        /** Другое значение без слова о переезде в течение суток — противоречие, а не переезд. */
        const val CONTRADICTION_WINDOW_MS = 24L * 60 * 60 * 1000
        const val DISPUTE_CONFIDENCE_GAP = 0.25f
        private const val EXPLICIT_IMPORTANCE_BOOST = 0.1f
        private val PROJECT_LINKABLE = setOf(Predicates.DECISION, Predicates.EVENT, Predicates.GOAL)
    }
}

/** Ключ сравнения значений: «в Ашхабаде» = «Ashgabat» = city:ashgabat; «кофе» = «кофе.». */
object ObjectKeys {
    private val PLACE_PREDICATES = setOf(Predicates.LIVES_IN, Predicates.FROM, Predicates.WORKS_AT)

    fun of(predicate: String, obj: String): String {
        if (obj == MemoryExtractionEngine.ANY) return obj
        if (predicate in PLACE_PREDICATES) City.findLoose(obj)?.let { return "city:${it.id}" }
        if (predicate == Predicates.NAME || predicate == Predicates.WAKE_TIME || predicate == Predicates.SLEEP_TIME) {
            return MemoryText.key(obj)
        }
        val stems = MemoryText.stems(obj)
        return if (stems.isEmpty()) MemoryText.key(obj) else stems.joinToString(" ")
    }
}
