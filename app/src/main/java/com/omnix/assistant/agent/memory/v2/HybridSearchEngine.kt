package com.omnix.assistant.agent.memory.v2

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Векторы смыслового поиска (multilingual-e5-small через ONNX Runtime).
 * null — модель не скачана или не готова: поиск продолжает работать по словам и понятиям.
 */
interface EmbeddingSearch {
    /** Вектор запроса или null, если модели нет. */
    suspend fun queryVector(text: String): FloatArray?

    /** Векторы фактов по id; нет вектора — нет ключа. */
    suspend fun vectors(ids: Collection<Long>): Map<Long, FloatArray>
}

/** Веса гибридного ранжирования (настраиваются; сумма нормируется). */
data class RankingWeights(
    val semantic: Float = 0.40f,
    val lexical: Float = 0.25f,
    val category: Float = 0.10f,
    val importance: Float = 0.10f,
    val recency: Float = 0.05f,
    val confidence: Float = 0.10f
) {
    /** Без модели вес смысла переходит словам и категории. */
    fun withoutSemantic(): RankingWeights = copy(
        semantic = 0f,
        lexical = lexical + semantic * 0.75f,
        category = category + semantic * 0.25f
    )
}

data class SearchSignals(
    val semantic: Float,
    val lexical: Float,
    val category: Float,
    val importance: Float,
    val recency: Float,
    val confidence: Float
)

data class ScoredFact(val fact: MemoryFact, val score: Float, val signals: SearchSignals)

/** Что искать: статусы, категории, предикаты, субъекты. */
data class SearchQuery(
    val text: String,
    val statuses: Set<FactStatus> = MemoryStore.CURRENT,
    val categories: Set<FactCategory> = emptySet(),
    val predicates: Set<String> = emptySet(),
    val subjects: Set<String> = emptySet(),
    val limit: Int = 5,
    /** Минимальная близость по смыслу или словам: случайные важные факты не подмешиваются. */
    val minRelevance: Float = 0.12f,
    /** Совпадение категории само по себе делает факт уместным (совет о себе: «что мне есть» → здоровье и вкусы). */
    val categoryIsRelevant: Boolean = false,
    /** Вопрос о прошлом: история впереди нынешнего. */
    val preferPast: Boolean = false
)

/**
 * Hybrid Search: смысл (cosine эмбеддингов) + слова (основы RU/TK/EN) +
 * понятия между языками + категория + важность + свежесть + уверенность.
 * Факты читаются страницами, держится только лучшие [SearchQuery.limit] × 3.
 */
class HybridSearchEngine(
    private val store: MemoryStore,
    private val embeddings: EmbeddingSearch? = null,
    private val weights: RankingWeights = RankingWeights(),
    private val nowMs: () -> Long = System::currentTimeMillis
) {

    suspend fun search(query: SearchQuery): List<ScoredFact> {
        val queryVector = embeddings?.queryVector(query.text)
        val w = if (queryVector == null) weights.withoutSemantic() else weights
        val q = LexicalProfile.of(query.text)
        val keep = max(query.limit * 3, query.limit)
        val best = java.util.PriorityQueue<ScoredFact>(compareBy { it.score })
        var afterId = 0L
        while (true) {
            val page = store.page(query.statuses, afterId, PAGE_SIZE)
            if (page.isEmpty()) break
            afterId = page.last().id
            val vectors = if (queryVector != null) embeddings?.vectors(page.map { it.id }).orEmpty() else emptyMap()
            for (fact in page) {
                if (query.subjects.isNotEmpty() && fact.subject !in query.subjects) continue
                val scored = score(fact, q, query, queryVector, vectors[fact.id], w) ?: continue
                best += scored
                if (best.size > keep) best.poll()
            }
            if (page.size < PAGE_SIZE) break
        }
        return best.sortedByDescending { it.score }.take(query.limit)
    }

    private fun score(
        fact: MemoryFact,
        q: LexicalProfile,
        query: SearchQuery,
        queryVector: FloatArray?,
        factVector: FloatArray?,
        w: RankingWeights
    ): ScoredFact? {
        val rawCosine = if (queryVector != null && factVector != null) cosine(queryVector, factVector) else 0f
        // e5 сжимает косинусы (несвязанные ≈ 0.81, связанные ≈ 0.90): сигнал растягивается на 0..1.
        val semantic = ((rawCosine - SEMANTIC_FLOOR) / (SEMANTIC_CEILING - SEMANTIC_FLOOR)).coerceIn(0f, 1f)
        val lexical = profileOf(fact).similarity(q)
        val predicateHit = query.predicates.isNotEmpty() && fact.predicate in query.predicates
        val categoryHit = query.categories.isNotEmpty() && fact.category in query.categories
        val relevant = predicateHit || lexical >= query.minRelevance || rawCosine >= SEMANTIC_MIN ||
            (query.categoryIsRelevant && categoryHit) ||
            (query.subjects.isNotEmpty() && fact.subject in query.subjects)
        if (!relevant) return null
        val days = (nowMs() - fact.updatedAt).coerceAtLeast(0L) / DAY_MS.toFloat()
        val recency = exp(-days / RECENCY_DAYS)
        val category = when {
            predicateHit -> 1f
            categoryHit -> 0.7f
            else -> 0f
        }
        // Нынешнее важнее прежнего: история нужна, но не впереди актуального.
        val statusFactor = when (fact.status) {
            FactStatus.ACTIVE -> if (query.preferPast) 0.8f else 1f
            FactStatus.DISPUTED -> 0.8f
            FactStatus.HISTORICAL, FactStatus.SUPERSEDED -> if (query.preferPast) 1f else 0.85f
            FactStatus.DELETED -> 0f
        }
        val total = (w.semantic * semantic + w.lexical * lexical + w.category * category +
            w.importance * fact.importance + w.recency * recency + w.confidence * fact.confidence) * statusFactor
        return ScoredFact(fact, total, SearchSignals(semantic, lexical, category, fact.importance, recency, fact.confidence))
    }

    /** Слова и понятия факта считаются один раз, пока факт не изменился. */
    private val profiles = object : LinkedHashMap<Long, Pair<Long, LexicalProfile>>(PROFILE_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Pair<Long, LexicalProfile>>?): Boolean = size > PROFILE_CACHE
    }

    private fun profileOf(fact: MemoryFact): LexicalProfile = synchronized(profiles) {
        val cached = profiles[fact.id]
        if (cached != null && cached.first == fact.updatedAt) return cached.second
        val profile = LexicalProfile.of(fact.text + " " + fact.obj)
        profiles[fact.id] = fact.updatedAt to profile
        profile
    }

    companion object {
        private const val PROFILE_CACHE = 20_000
        private const val PAGE_SIZE = 200
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val RECENCY_DAYS = 90f
        /**
         * Калибровка по замеру e5-small int8 (RU/TK/EN, 16.12.2026, OMNIX_MEMORY_2_BENCHMARK.md):
         * несвязанные пары — среднее 0.807, p90 0.855, p99 0.885; совпадающие — среднее 0.896.
         * Факт «уместен по смыслу» выше p90 несвязанных с запасом; сигнал растягивается от среднего
         * несвязанных до верха совпадающих.
         */
        const val SEMANTIC_MIN = 0.87f
        const val SEMANTIC_FLOOR = 0.80f
        const val SEMANTIC_CEILING = 0.92f

        fun cosine(a: FloatArray, b: FloatArray): Float {
            if (a.size != b.size || a.isEmpty()) return 0f
            var dot = 0f
            var na = 0f
            var nb = 0f
            for (i in a.indices) {
                dot += a[i] * b[i]
                na += a[i] * a[i]
                nb += b[i] * b[i]
            }
            if (na == 0f || nb == 0f) return 0f
            return dot / (sqrt(na) * sqrt(nb))
        }
    }
}

/** Слова и понятия фразы для лексического сигнала. */
class LexicalProfile private constructor(val stems: Set<String>, val concepts: Set<String>) {

    /** 0..1: доля слов запроса, найденных в факте, или общие понятия между языками. */
    fun similarity(query: LexicalProfile): Float {
        if (query.stems.isEmpty() && query.concepts.isEmpty()) return 0f
        val stemHits = query.stems.count { q -> stems.any { f -> sameStem(q, f) } }
        val stemScore = if (query.stems.isEmpty()) 0f else stemHits.toFloat() / query.stems.size
        val conceptHits = query.concepts.count { it in concepts }
        val conceptScore = if (query.concepts.isEmpty()) 0f else conceptHits.toFloat() / query.concepts.size
        return max(stemScore, CONCEPT_WEIGHT * conceptScore).coerceIn(0f, 1f)
    }

    companion object {
        private const val CONCEPT_WEIGHT = 0.8f
        private const val MIN_PREFIX = 4

        fun of(text: String): LexicalProfile = LexicalProfile(MemoryText.stems(text).toSet(), MemoryText.concepts(text))

        private fun sameStem(a: String, b: String): Boolean =
            a == b || (a.length >= MIN_PREFIX && b.length >= MIN_PREFIX && (a.startsWith(b) || b.startsWith(a)))
    }
}
