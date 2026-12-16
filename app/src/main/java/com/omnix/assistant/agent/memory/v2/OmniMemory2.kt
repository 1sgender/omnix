package com.omnix.assistant.agent.memory.v2

/** Что сделала память с репликой пользователя. */
data class TurnOutcome(
    val changes: List<MemoryChange> = emptyList(),
    val forgotten: List<MemoryFact> = emptyList(),
    val feedback: FeedbackKind = FeedbackKind.NONE,
    /** 1 — правила, 3 — локальная модель, 0 — ничего не извлечено. */
    val level: Int = 0
)

/**
 * OMNIX Memory 2.0 — одна точка входа для приложения:
 *
 * ```
 * реплика ─► Feedback ─► Extraction (L1 правила, L2 нормализация, L3 локальная модель)
 *                              └─► Temporal (новое / обновление / уточнение / противоречие / история) ─► Graph
 * вопрос  ─► Retriever ─► Intent ─► Hybrid Search (смысл + слова + категория + время) ─► Graph ─► Privacy ─► контекст
 * ```
 *
 * Каждый компонент отдельный и тестируется отдельно; этот класс только связывает их.
 */
class OmniMemory2(
    val store: MemoryStore,
    private val preferences: () -> MemoryPreferences = { MemoryPreferences() },
    embeddings: EmbeddingSearch? = null,
    localExtractor: LocalFactExtractor? = null,
    weights: RankingWeights = RankingWeights(),
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** Память изменилась — например, пересчитать векторы смыслового поиска. */
    private val onChanged: () -> Unit = {}
) {
    val graph = MemoryGraph(store, nowMs)
    val temporal = TemporalMemoryEngine(store, graph, nowMs)
    val extraction = MemoryExtractionEngine(localExtractor, nowMs)
    val search = HybridSearchEngine(store, embeddings, weights, nowMs)
    val retriever = MemoryRetriever(store, search, graph, preferences, nowMs)
    val feedback = MemoryFeedbackEngine(store, temporal, extraction, graph, nowMs)

    /** Реплика пользователя (голос или чат): запомнить, обновить, забыть. */
    /**
     * @param useLocalModel false — только правила (синхронно, без задержки ответа);
     *        локальная модель для непонятой фразы запускается отдельно, в фоне.
     */
    suspend fun processTurn(text: String, recentUserMessages: List<String> = emptyList(), useLocalModel: Boolean = true): TurnOutcome {
        if (!preferences().enabled || text.isBlank()) return TurnOutcome()
        val kind = feedback.classify(text)
        if (kind != FeedbackKind.NONE) {
            val outcome = feedback.process(text, recentUserMessages)
            return TurnOutcome(changes = outcome.changes, feedback = outcome.kind, level = if (outcome.changes.isEmpty()) 0 else 1)
        }
        val extracted = if (useLocalModel) extraction.extract(text) else extraction.extractFast(text)
        val outcome = when (extracted) {
            is ExtractionResult.Forget -> TurnOutcome(forgotten = forget(extracted.target))
            is ExtractionResult.Facts -> TurnOutcome(changes = temporal.apply(extracted.candidates), level = extracted.level)
            ExtractionResult.Nothing -> TurnOutcome()
        }
        if (outcome.changes.isNotEmpty()) onChanged()
        return outcome
    }

    /** «Запомни …» с экрана «Память» или из инструмента: сохраняется даже без распознанного шаблона. */
    suspend fun rememberExplicit(text: String, source: FactSource = FactSource.USER_EXPLICIT): List<MemoryChange> {
        val body = text.trim()
        if (body.isEmpty()) return emptyList()
        val facts = when (val r = extraction.extractFast("запомни: $body")) {
            is ExtractionResult.Facts -> r.candidates
            else -> emptyList()
        }.map { it.copy(source = source, confidence = 1f) }
        val changes = if (facts.isNotEmpty()) {
            temporal.apply(facts)
        } else {
            temporal.apply(listOf(FactCandidate(Subjects.USER, Predicates.NOTE, body.take(MAX_NOTE), MemoryText.language(body), 1f, source = source)))
        }
        onChanged()
        return changes
    }

    /** Факт по ключу инструмента («user.city» = «Мары»): обновление, а не заметка. */
    suspend fun rememberKeyed(key: String, value: String, source: FactSource = FactSource.TOOL): List<MemoryChange>? {
        val (subject, predicate) = LegacyKeys.structured(key, value) ?: return null
        val obj = if (predicate == Predicates.WAKE_TIME || predicate == Predicates.SLEEP_TIME) LegacyKeys.time(value) else value.trim()
        val changes = temporal.apply(listOf(FactCandidate(subject, predicate, obj, MemoryText.language(value), 1f, source = source)))
        onChanged()
        return changes
    }

    /** Контекст для модели под этот вопрос. */
    suspend fun contexts(query: String): MemoryContexts = retriever.retrieve(query)

    /**
     * «Забудь, что я хотел BMW»: удаляются записи, где цель — слово или смысл.
     * Местоимения и пустая цель ничего не удаляют; «всё» — полная очистка.
     */
    suspend fun forget(target: String): List<MemoryFact> {
        val t = target.trim().trim('.', '!', '?', ',').trim()
        val n = MemoryText.normalize(t)
        if (n in FORGET_ALL) {
            val all = ArrayList<MemoryFact>()
            var after = 0L
            while (true) {
                val page = store.page(MemoryStore.ALL_STATUSES, after, FORGET_PAGE)
                if (page.isEmpty()) break
                all += page
                after = page.last().id
            }
            store.clear()
            return all
        }
        if (n.length < MIN_FORGET_TARGET || n in FORGET_STOPWORDS) return emptyList()

        // «Забудь, что я люблю плов» — цель сама факт: удаляем ровно его.
        val asFacts = (extraction.extractFast(t) as? ExtractionResult.Facts)?.candidates.orEmpty()
        if (asFacts.isNotEmpty()) {
            val doomed = asFacts.flatMap { c ->
                val key = ObjectKeys.of(c.predicate, c.obj)
                val predicates = setOfNotNull(c.predicate, Predicates.spec(c.predicate).opposite)
                predicates.flatMap { p -> store.find(c.subject, p, MemoryStore.ALL_STATUSES) }
                    .filter { ObjectKeys.of(it.predicate, it.obj) == key }
            }.distinctBy { it.id }
            if (doomed.isNotEmpty()) {
                doomed.forEach { store.delete(it.id) }
                return doomed
            }
        }
        // «Забудь, где я живу», «forget my name» — по смыслу вопроса.
        val intent = MemoryIntentDetector.detect(t)
        if (intent.predicates.isNotEmpty()) {
            val subjects = intent.subjects.ifEmpty { setOf(Subjects.USER) }
            val doomed = subjects.flatMap { s -> intent.predicates.flatMap { p -> store.find(s, p, MemoryStore.ALL_STATUSES) } }
            if (doomed.isNotEmpty()) {
                doomed.forEach { store.delete(it.id) }
                return doomed
            }
        }
        val profile = LexicalProfile.of(t)
        val wordStart = Regex("(?iu)(^|[^\\p{L}\\p{N}])" + Regex.escape(MemoryText.fold(n)))
        val doomed = ArrayList<MemoryFact>()
        var after = 0L
        while (true) {
            val page = store.page(MemoryStore.ALL_STATUSES, after, FORGET_PAGE)
            if (page.isEmpty()) break
            after = page.last().id
            for (f in page) {
                val hay = MemoryText.fold(MemoryText.normalize("${f.obj} ${f.text}"))
                val byWord = wordStart.containsMatchIn(hay)
                val byStems = profile.stems.isNotEmpty() &&
                    LexicalProfile.of("${f.obj} ${f.text}").similarity(profile) >= FORGET_SIMILARITY
                if (byWord || byStems) doomed += f
            }
        }
        doomed.forEach { store.delete(it.id) }
        return doomed
    }

    /** Удалить одну запись (экран «Память»): со связями и вектором. */
    suspend fun delete(id: Long): Boolean {
        val fact = store.get(id) ?: return false
        store.delete(fact.id)
        return true
    }

    companion object {
        private const val MAX_NOTE = 300
        private const val MIN_FORGET_TARGET = 3
        private const val FORGET_PAGE = 500
        /** Доля слов цели в записи: «забудь BMW» уносит «хочу купить BMW», но не всё про машины. */
        private const val FORGET_SIMILARITY = 0.99f
        private val FORGET_ALL = setOf("всё", "все", "всю память", "everything", "all", "hemmesini", "hemmesi", "ählisini", "ahlisini")
        private val FORGET_STOPWORDS = setOf(
            "это", "этом", "эту", "этот", "того", "том", "тот", "всего", "всём", "всем", "него", "неё", "нее", "них",
            "меня", "мне", "обо мне", "it", "that", "this", "about me", "muny", "suny"
        )
    }
}
