package com.omnix.assistant.agent.memory.v2

/** Какая это обратная связь. */
enum class FeedbackKind {
    NONE,
    /** «Я же говорил, что не люблю такие планы»: ссылка на сказанное раньше. */
    REFERENCE_TO_PAST,
    /** «Больше не предлагай мне такие планы»: правило на будущее, высший приоритет. */
    EXPLICIT_INSTRUCTION,
    /** «Мне не понравился этот план»: разовая жалоба, правилом не становится сразу. */
    ONE_OFF_COMPLAINT,
    /** «Сегодня не хочу бегать»: только про сейчас, не запоминается как предпочтение. */
    CONTEXTUAL
}

data class FeedbackOutcome(
    val kind: FeedbackKind,
    /** Предпочтение действительно звучало раньше (в памяти или в истории разговора). */
    val verified: Boolean = false,
    val changes: List<MemoryChange> = emptyList(),
    /** Повторяющаяся жалоба превратилась в предпочтение. */
    val promoted: MemoryFact? = null
)

/**
 * Memory Feedback Engine: память учится на реакции пользователя, но не
 * превращает каждую негативную реплику в постоянное правило.
 *
 * Приоритет при противоречиях: явная просьба > подтверждённое предпочтение >
 * повторяющаяся жалоба > разовая. Новое явное значение вытесняет старое
 * противоположное (это делает [TemporalMemoryEngine]).
 */
class MemoryFeedbackEngine(
    private val store: MemoryStore,
    private val temporal: TemporalMemoryEngine,
    private val extraction: MemoryExtractionEngine,
    private val graph: MemoryGraph,
    private val nowMs: () -> Long = System::currentTimeMillis
) {

    fun classify(text: String): FeedbackKind {
        val n = MemoryText.fold(MemoryText.normalize(text))
        if (REFERENCE.containsMatchIn(n)) return FeedbackKind.REFERENCE_TO_PAST
        val extracted = extraction.extractFast(text)
        if (extracted is ExtractionResult.Facts && extracted.candidates.any { it.predicate == Predicates.INSTRUCTION }) {
            return FeedbackKind.EXPLICIT_INSTRUCTION
        }
        if (COMPLAINT.containsMatchIn(n)) {
            return if (NOW.containsMatchIn(n)) FeedbackKind.CONTEXTUAL else FeedbackKind.ONE_OFF_COMPLAINT
        }
        return FeedbackKind.NONE
    }

    /**
     * @param recentUserMessages прошлые реплики пользователя (без текущей): по ним
     *        проверяется, звучало ли предпочтение на самом деле.
     */
    suspend fun process(text: String, recentUserMessages: List<String> = emptyList()): FeedbackOutcome =
        when (val kind = classify(text)) {
            FeedbackKind.NONE, FeedbackKind.CONTEXTUAL -> FeedbackOutcome(kind)
            FeedbackKind.EXPLICIT_INSTRUCTION -> instruction(text)
            FeedbackKind.REFERENCE_TO_PAST -> reference(text, recentUserMessages)
            FeedbackKind.ONE_OFF_COMPLAINT -> complaint(text)
        }

    private suspend fun instruction(text: String): FeedbackOutcome {
        val facts = (extraction.extractFast(text) as? ExtractionResult.Facts)?.candidates.orEmpty()
            .map { it.copy(source = FactSource.FEEDBACK, confidence = 1f) }
        return FeedbackOutcome(FeedbackKind.EXPLICIT_INSTRUCTION, verified = true, changes = temporal.apply(facts))
    }

    private suspend fun reference(text: String, history: List<String>): FeedbackOutcome {
        val n = MemoryText.normalize(text)
        val m = REFERENCE.find(MemoryText.fold(n))
        val remainder = if (m != null && n.length == text.length) {
            text.substring(m.range.last + 1).trim().removePrefix(",").trim()
                .replace(Regex("^(что|чтобы|that|-de|-da)\\s+", RegexOption.IGNORE_CASE), "")
        } else {
            text
        }
        val candidates = (extraction.extractFast(remainder) as? ExtractionResult.Facts)?.candidates.orEmpty()
        if (candidates.isEmpty()) return FeedbackOutcome(FeedbackKind.REFERENCE_TO_PAST)

        val applied = ArrayList<MemoryChange>()
        var verifiedAll = true
        for (c in candidates) {
            val key = ObjectKeys.of(c.predicate, c.obj)
            val inMemory = store.find(c.subject, c.predicate, MemoryStore.ALL_STATUSES).any { ObjectKeys.of(it.predicate, it.obj) == key }
            val inHistory = !inMemory && history.any { said ->
                (extraction.extractFast(said) as? ExtractionResult.Facts)?.candidates.orEmpty()
                    .any { it.predicate == c.predicate && ObjectKeys.of(it.predicate, it.obj) == key }
            }
            val verified = inMemory || inHistory
            verifiedAll = verifiedAll && verified
            // Пользователь настаивает: сохраняем и без подтверждения, но с меньшей уверенностью.
            val confidence = if (verified) VERIFIED_CONFIDENCE else ASSERTED_CONFIDENCE
            applied += temporal.apply(listOf(c.copy(source = FactSource.FEEDBACK, confidence = confidence)))
            bumpImportance(c)
        }
        return FeedbackOutcome(FeedbackKind.REFERENCE_TO_PAST, verified = verifiedAll, changes = applied)
    }

    /** Повторенное предпочтение важнее: ему место в ответах чаще. */
    private suspend fun bumpImportance(c: FactCandidate) {
        val key = ObjectKeys.of(c.predicate, c.obj)
        store.find(c.subject, c.predicate, MemoryStore.CURRENT).filter { ObjectKeys.of(it.predicate, it.obj) == key }.forEach {
            store.update(it.copy(importance = (it.importance + IMPORTANCE_STEP).coerceAtMost(1f), updatedAt = nowMs()))
        }
    }

    private suspend fun complaint(text: String): FeedbackOutcome {
        val n = MemoryText.normalize(text)
        val m = COMPLAINT.find(MemoryText.fold(n))
        val topicRaw = if (m != null && n.length == text.length) text.substring(m.range.last + 1) else text
        val topic = MemoryExtractionEngine.cleanObject(topicRaw.replace(Regex("^(этот|эта|это|эти|такой|такая|такие|this|that|such|bu|su)\\s+", RegexOption.IGNORE_CASE), ""))
            ?: return FeedbackOutcome(FeedbackKind.ONE_OFF_COMPLAINT)
        val language = MemoryText.language(text)
        val event = FactCandidate(Subjects.USER, Predicates.FEEDBACK, topic, language, COMPLAINT_CONFIDENCE, source = FactSource.FEEDBACK)
        val changes = temporal.apply(listOf(event))
        val eventFact = changes.filterIsInstance<MemoryChange.Added>().firstOrNull()?.fact

        val since = nowMs() - REPEAT_WINDOW_MS
        val profile = LexicalProfile.of(topic)
        val similar = store.find(Subjects.USER, Predicates.FEEDBACK, MemoryStore.ALL_STATUSES)
            .filter { it.createdAt >= since && LexicalProfile.of(it.obj).similarity(profile) >= SIMILAR_TOPIC }
        if (similar.size < REPEATS_TO_PREFERENCE) return FeedbackOutcome(FeedbackKind.ONE_OFF_COMPLAINT, changes = changes)

        // Жалоба повторилась — это уже предпочтение, а связь CREATED_FROM объясняет, откуда оно.
        val preference = FactCandidate(Subjects.USER, Predicates.DISLIKES, topic, language, PROMOTED_CONFIDENCE, source = FactSource.FEEDBACK)
        val promotedChanges = temporal.apply(listOf(preference))
        val promoted = promotedChanges.mapNotNull {
            when (it) {
                is MemoryChange.Added -> it.fact
                is MemoryChange.Updated -> it.fact
                is MemoryChange.Confirmed -> it.fact
                else -> null
            }
        }.firstOrNull()
        if (promoted != null) similar.forEach { graph.link(promoted.id, it.id, RelationType.CREATED_FROM) }
        if (promoted != null && eventFact != null) graph.link(promoted.id, eventFact.id, RelationType.CREATED_FROM)
        return FeedbackOutcome(FeedbackKind.ONE_OFF_COMPLAINT, changes = changes + promotedChanges, promoted = promoted)
    }

    companion object {
        private val REFERENCE = Regex(
            "(я же (?:тебе )?(?:говорил|говорила|просил|просила)|я уже (?:тебе )?(?:говорил|говорила)|я тебе (?:говорил|говорила)|" +
                "сколько раз (?:тебе )?(?:говорить|повторять)|i (?:already )?told you|i've told you|how many times|" +
                "men sana (?:eyyam )?aytdym|sana aydypdym|sana aytdym ahyry)"
        )
        private val COMPLAINT = Regex(
            "(мне не понравил(?:ся|ась|ось|ись)|плох(?:ой|ая|ое) (?:план|идея|совет)|это не то|не подходит|" +
                "i didn't like|i did not like|this (?:plan|idea|advice) is bad|bad (?:plan|idea|advice)|" +
                "halamadym|gowy dal)"
        )
        private val NOW = Regex("(сегодня|сейчас|today|right now|su gun|hazir)")

        private const val VERIFIED_CONFIDENCE = 0.95f
        private const val ASSERTED_CONFIDENCE = 0.8f
        private const val COMPLAINT_CONFIDENCE = 0.6f
        private const val PROMOTED_CONFIDENCE = 0.75f
        private const val IMPORTANCE_STEP = 0.1f
        private const val SIMILAR_TOPIC = 0.5f
        private const val REPEATS_TO_PREFERENCE = 2
        private const val REPEAT_WINDOW_MS = 30L * 24 * 60 * 60 * 1000
    }
}
