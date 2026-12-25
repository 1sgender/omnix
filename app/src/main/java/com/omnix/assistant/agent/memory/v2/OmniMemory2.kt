package com.omnix.assistant.agent.memory.v2

/** Что сделала память с репликой пользователя. */
data class TurnOutcome(
    val changes: List<MemoryChange> = emptyList(),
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
    private val onChanged: () -> Unit = {},
    /** Записи, которые человек попросил не вспоминать: в поиск и в контекст они не попадают. */
    hiddenFacts: () -> Set<Long>? = { emptySet() },
    /** Человек снова сам рассказал об этих фактах. */
    private val onTold: (Set<Long>) -> Unit = {}
) {
    private val visible = VisibleMemoryStore(store, hiddenFacts)
    val graph = MemoryGraph(store, nowMs)
    val temporal = TemporalMemoryEngine(store, graph, nowMs)
    val extraction = MemoryExtractionEngine(localExtractor, nowMs)
    val search = HybridSearchEngine(visible, embeddings, weights, nowMs)
    val retriever = MemoryRetriever(visible, search, MemoryGraph(visible, nowMs), preferences, nowMs)
    val feedback = MemoryFeedbackEngine(store, temporal, extraction, graph, nowMs)

    /**
     * Реплика пользователя (голос или чат): запомнить или обновить. Никогда не удаляет.
     *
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
            // Ни реплика, ни просьба ничего не стирают: удаление только вручную на экране (владелец, 23.12).
            is ExtractionResult.Forget -> TurnOutcome()
            is ExtractionResult.Facts -> TurnOutcome(changes = temporal.apply(extracted.candidates), level = extracted.level)
            ExtractionResult.Nothing -> TurnOutcome()
        }
        if (outcome.changes.isNotEmpty()) {
            onTold(outcome.changes.mapNotNullTo(HashSet()) { factOf(it)?.id })
            onChanged()
        }
        return outcome
    }

    private fun factOf(change: MemoryChange): MemoryFact? = when (change) {
        is MemoryChange.Added -> change.fact
        is MemoryChange.Updated -> change.fact
        is MemoryChange.Confirmed -> change.fact
        is MemoryChange.Disputed -> change.fact
        is MemoryChange.Closed -> null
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

    /**
     * Облако не отвечает: «запомни …» выполняется и без него, а на вопрос о записанном отвечает сама
     * запись (аудит 24.12: без сервера на обе просьбы звучало только «нет соединения»).
     *
     * @param about вопрос вместе с прошлым, если этот на него ссылается («а где он жил раньше?»).
     */
    suspend fun answerOffline(text: String, about: String = text): OfflineAnswer? {
        if (!preferences().enabled) return null
        val told = MemoryExtractionEngine.rememberTarget(text) ?: return OfflineMemory(search, retriever).answer(text, about)
        rememberExplicit(told)
        return OfflineAnswer.Remembered(told)
    }

    /** Контекст для модели под этот вопрос. */
    suspend fun contexts(query: String): MemoryContexts = retriever.retrieve(query)

    /** Что сейчас известно о самом человеке по одному признаку («где живёт»): свежее первым, без скрытого. */
    suspend fun known(predicate: String): List<String> =
        if (!preferences().enabled) {
            emptyList()
        } else {
            visible.find(Subjects.USER, predicate, MemoryStore.CURRENT).sortedByDescending { it.updatedAt }.map { it.obj }
        }

    /** Удалить одну запись (экран «Память»): со связями и вектором. */
    suspend fun delete(id: Long): Boolean {
        val fact = store.get(id) ?: return false
        store.delete(fact.id)
        return true
    }

    companion object {
        private const val MAX_NOTE = 300
    }
}
