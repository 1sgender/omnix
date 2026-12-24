package com.omnix.assistant.agent.memory.v2

import com.omnix.assistant.agent.memory.v2.recall.RecallQuestion

/** Что память говорит сама, когда облако не отвечает. */
sealed interface OfflineAnswer {

    /** «Запомни …» выполнено без облака. */
    data class Remembered(val text: String) : OfflineAnswer

    /** Записи, которые отвечают на вопрос. [past] — спросили о прошлом, и это прежние записи. */
    data class Known(val facts: List<String>, val past: Boolean) : OfflineAnswer
}

/**
 * Ответ на вопрос прямо из записей, без модели. Порог выше, чем у подсказок для ИИ: там лишний факт
 * безвреден, а здесь он сам был бы ответом. Не нашлось ясного совпадения — null, и человек увидит
 * честную ошибку связи.
 */
internal class OfflineMemory(private val search: HybridSearchEngine, private val retriever: MemoryRetriever) {

    suspend fun answer(question: String): OfflineAnswer.Known? {
        if (!RecallQuestion.isQuestion(question)) return null
        val intent = MemoryIntentDetector.detect(question)
        val facts = if (intent.kind == MemoryIntentKind.OVERVIEW) {
            retriever.retrieve(question).facts.take(OVERVIEW_FACTS)
        } else {
            matching(question, intent)
        }
        val before = facts.filter { it.status == FactStatus.HISTORICAL || it.status == FactStatus.SUPERSEDED }
        val past = intent.includePast && before.isNotEmpty()
        val texts = (if (past) before else facts - before.toSet()).map { it.text.trim().trimEnd('.') }.distinct()
        return if (texts.isEmpty()) null else OfflineAnswer.Known(texts, past)
    }

    private suspend fun matching(question: String, intent: MemoryIntent): List<MemoryFact> {
        // «Где я живу» — про самого человека: город брата тут не ответ.
        val subjects = intent.subjects.ifEmpty { if (intent.predicates.isEmpty()) emptySet() else setOf(Subjects.USER) }
        return search.search(
            SearchQuery(
                text = question,
                statuses = if (intent.includePast) MemoryStore.CURRENT_AND_DISPUTED + MemoryStore.PAST else MemoryStore.CURRENT_AND_DISPUTED,
                predicates = intent.predicates,
                subjects = subjects,
                limit = MAX_FACTS,
                minRelevance = CLEAR_WORDS,
                preferPast = intent.kind == MemoryIntentKind.PAST
            )
        ).filter { found ->
            if (intent.predicates.isNotEmpty()) {
                found.fact.predicate in intent.predicates
            } else {
                found.signals.lexical >= CLEAR_WORDS || found.signals.semantic >= CLEAR_MEANING
            }
        }.map { it.fact }
    }

    private companion object {
        const val MAX_FACTS = 3
        const val OVERVIEW_FACTS = 8

        /** Не меньше двух третей слов вопроса есть в записи. */
        const val CLEAR_WORDS = 0.66f
        const val CLEAR_MEANING = 0.85f
    }
}
