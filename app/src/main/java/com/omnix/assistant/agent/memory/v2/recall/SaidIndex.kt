package com.omnix.assistant.agent.memory.v2.recall

import com.omnix.assistant.agent.memory.v2.MemoryText
import kotlin.math.ln
import kotlin.math.max

/** Найденный кусок: [score] — место в выдаче, [relevance] — насколько он вообще о том, что спросили (0..1). */
data class FoundSegment(val segment: SaidSegment, val score: Float, val relevance: Float)

/**
 * Поиск по всему, что говорилось в чате: слова (BM25 по основам RU/TK/EN), понятия между языками
 * и смысл (вектор e5, если модель скачана). Всё на телефоне, без сети и без обращений к ИИ.
 *
 * Индекс хранится в памяти процесса, на диске второй копии переписки не появляется. Новая реплика
 * добавляется к готовому индексу ([add]): заново вся история не разбирается.
 */
class SaidIndex(turns: List<SaidTurn> = emptyList()) {

    private class Doc(val segment: SaidSegment) {
        private val stems = MemoryText.stems(segment.text)
        val terms: Map<String, Int> = stems.groupingBy { it }.eachCount()
        val length: Int = stems.size
        val concepts: Set<String> = MemoryText.concepts(segment.text)
        val hasNumber: Boolean = segment.text.any { it.isDigit() }
        val isQuestion: Boolean = segment.text.trimEnd().endsWith('?')
    }

    private val docs = ArrayList<Doc>()
    private val postings = HashMap<String, MutableList<Int>>()
    private val conceptPostings = HashMap<String, MutableList<Int>>()
    private var totalLength = 0L

    init {
        add(turns.sortedWith(compareBy({ it.atMs }, { it.id })))
    }

    val segments: List<SaidSegment> get() = docs.map { it.segment }

    /** Реплики новее всех, что уже есть. */
    fun add(turns: List<SaidTurn>) {
        for (turn in turns) {
            for (segment in SaidSplitter.split(turn)) {
                val doc = Doc(segment)
                val i = docs.size
                docs += doc
                totalLength += doc.length
                doc.terms.keys.forEach { postings.getOrPut(it) { ArrayList() } += i }
                doc.concepts.forEach { conceptPostings.getOrPut(it) { ArrayList() } += i }
            }
        }
    }

    /**
     * @param closeness косинус смысла куска и вопроса; null — модели нет или кусок ещё не посчитан.
     * @return все куски, у которых есть хоть что-то общее с вопросом, лучшие первыми.
     */
    fun search(query: String, closeness: ((SaidSegment) -> Float?)? = null): List<FoundSegment> {
        if (docs.isEmpty()) return emptyList()
        val question = RecallQuestion.of(query)
        val lexical = FloatArray(docs.size)
        val coverage = FloatArray(docs.size)
        val possible = addWords(question.topic, lexical, coverage) + addConcepts(question.topic, lexical, coverage)
        spreadWithinTalk(lexical)
        val best = lexical.max().coerceAtLeast(MIN_BEST)
        val result = ArrayList<FoundSegment>()
        for (i in docs.indices) {
            val segment = docs[i].segment
            val cosine = closeness?.invoke(segment)
            val semantic = if (cosine == null) 0f else ((cosine - SEMANTIC_FLOOR) / (SEMANTIC_CEILING - SEMANTIC_FLOOR)).coerceIn(0f, 1f)
            val words = lexical[i] / best
            if (words <= 0f && semantic <= 0f) continue
            val weight = if (cosine == null) 0f else SEMANTIC_WEIGHT
            val shaped = if (question.shape == AnswerShape.NUMBER && docs[i].hasNumber) NUMBER_BONUS else 0f
            val author = (if (segment.turn.byUser) 1f else ASSISTANT_FACTOR) * (if (docs[i].isQuestion) QUESTION_FACTOR else 1f)
            val covered = if (possible > 0f) coverage[i] / possible else 0f
            result += FoundSegment(segment, ((1 - weight) * words + weight * semantic + shaped) * author, max(covered, semantic))
        }
        // Поровну — новое впереди: прежнее могло устареть.
        return result.sortedWith(compareByDescending<FoundSegment> { it.score }.thenByDescending { it.segment.turn.atMs })
    }

    private fun addWords(query: String, lexical: FloatArray, coverage: FloatArray): Float {
        var possible = 0f
        val averageLength = (totalLength.toFloat() / docs.size).coerceAtLeast(1f)
        for (stem in MemoryText.stems(query).toSet()) {
            val matches = matchingTerms(stem)
            val found = matches.flatMapTo(HashSet()) { (term, _) -> postings.getValue(term) }
            val idf = idf(found.size)
            possible += idf
            val hit = HashMap<Int, Float>()
            for ((term, closeness) in matches) {
                for (i in postings.getValue(term)) {
                    val tf = docs[i].terms.getValue(term).toFloat()
                    val norm = K1 * (1 - B + B * docs[i].length / averageLength)
                    hit[i] = max(hit[i] ?: 0f, closeness * tf * (K1 + 1) / (tf + norm))
                }
            }
            for ((i, value) in hit) {
                lexical[i] += idf * value
                coverage[i] += idf
            }
        }
        return possible
    }

    /** «Мама» = «ejem» = «mother»: спросить можно не на том языке, на котором рассказывал. */
    private fun addConcepts(query: String, lexical: FloatArray, coverage: FloatArray): Float {
        var possible = 0f
        for (concept in MemoryText.concepts(query)) {
            val places = conceptPostings[concept].orEmpty()
            val weight = idf(places.size) * CONCEPT_WEIGHT
            possible += weight
            for (i in places) {
                lexical[i] += weight
                coverage[i] += weight
            }
        }
        return possible
    }

    /** Соседние слова той же беседы: «у мамы операция. Она ходит с рамкой» — второе предложение тоже о маме. */
    private fun spreadWithinTalk(lexical: FloatArray) {
        val own = lexical.copyOf()
        for (j in docs.indices) {
            if (own[j] == 0f) continue
            val from = docs[j].segment.turn
            for (i in intArrayOf(j - 1, j + 1)) {
                val to = docs.getOrNull(i)?.segment?.turn ?: continue
                if (to.conversationId != from.conversationId) continue
                lexical[i] += own[j] * if (to.id == from.id) SAME_TURN_SHARE else NEXT_TURN_SHARE
            }
        }
    }

    private fun matchingTerms(stem: String): List<Pair<String, Float>> {
        if (stem.length < MIN_PREFIX) return if (stem in postings) listOf(stem to 1f) else emptyList()
        return postings.keys.mapNotNull { term ->
            when {
                term == stem -> term to 1f
                term.length >= MIN_PREFIX && (term.startsWith(stem) || stem.startsWith(term)) -> term to PREFIX_CLOSENESS
                else -> null
            }
        }
    }

    private fun idf(documents: Int): Float = ln(1f + (docs.size - documents + 0.5f) / (documents + 0.5f))

    private companion object {
        const val K1 = 1.2f
        const val B = 0.5f
        const val MIN_PREFIX = 4
        const val PREFIX_CLOSENESS = 0.8f
        const val CONCEPT_WEIGHT = 0.5f
        const val SAME_TURN_SHARE = 0.3f
        const val NEXT_TURN_SHARE = 0.12f
        const val SEMANTIC_WEIGHT = 0.5f
        const val ASSISTANT_FACTOR = 0.7f

        /** «Как зовут мою собаку?» похоже на такой же вопрос вчера, а ответ — в «у меня собака Рекс». */
        const val QUESTION_FACTOR = 0.8f
        const val NUMBER_BONUS = 0.15f
        const val MIN_BEST = 0.0001f

        /** Растяжка косинусов e5 — как у фактов ([HybridSearchEngine]). */
        const val SEMANTIC_FLOOR = 0.80f
        const val SEMANTIC_CEILING = 0.92f
    }
}
