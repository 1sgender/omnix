package com.omnix.assistant.agent.memory.v2

import com.omnix.assistant.agent.memory.v2.recall.DirectQuestion

/** Что память говорит сама, когда облако не отвечает. */
sealed interface OfflineAnswer {

    /** «Запомни …» выполнено без облака. */
    data class Remembered(val text: String) : OfflineAnswer

    /** Записи, которые отвечают на вопрос. [past] — спросили о прошлом, и это прежние записи. */
    data class Known(val facts: List<String>, val past: Boolean) : OfflineAnswer
}

/**
 * Ответ на вопрос прямо из записей, без модели. Требования строже, чем у подсказок для ИИ: там лишний
 * факт безвреден, а здесь он сам был бы ответом ([DirectQuestion]). Не нашлось ясного совпадения —
 * null, и человек увидит честную ошибку связи.
 */
internal class OfflineMemory(private val search: HybridSearchEngine, private val retriever: MemoryRetriever) {

    /** [about] — вопрос вместе с прошлым, если этот на него ссылается. */
    suspend fun answer(question: String, about: String = question): OfflineAnswer.Known? {
        val asked = DirectQuestion(question, about)
        if (!asked.isAnswerable) return null
        val intent = intentOf(question, about, asked)
        val facts = if (intent.kind == MemoryIntentKind.OVERVIEW) {
            retriever.retrieve(question).facts.take(OVERVIEW_FACTS)
        } else {
            matching(asked, intent)
        }
        val before = facts.filter { it.status == FactStatus.HISTORICAL || it.status == FactStatus.SUPERSEDED }
        val past = intent.includePast && before.isNotEmpty()
        val texts = (if (past) before else facts - before.toSet()).map { it.text.trim().trimEnd('.') }.distinct()
        return if (texts.isEmpty()) null else OfflineAnswer.Known(texts, past)
    }

    /**
     * В «а где он жил раньше?» после «где я живу?» речь не о самом человеке, а после «как зовут моего
     * брата?» спрашивают уже не имя: признак из прошлого вопроса на этот не переносится.
     */
    private fun intentOf(question: String, about: String, asked: DirectQuestion): MemoryIntent {
        val intent = MemoryIntentDetector.detect(about)
        if (!asked.refersBack || intent.predicates.isEmpty()) return intent
        val sameName = MemoryIntentDetector.asksName(question) && intent.subjects.any { it != Subjects.USER }
        return if (sameName) intent else intent.copy(predicates = emptySet(), subjects = emptySet())
    }

    private suspend fun matching(asked: DirectQuestion, intent: MemoryIntent): List<MemoryFact> {
        // «Где я живу» — про самого человека: город брата тут не ответ.
        val subjects = intent.subjects.ifEmpty { if (intent.predicates.isEmpty()) emptySet() else setOf(Subjects.USER) }
        return search.search(
            SearchQuery(
                text = asked.topic,
                statuses = if (intent.includePast) MemoryStore.CURRENT_AND_DISPUTED + MemoryStore.PAST else MemoryStore.CURRENT_AND_DISPUTED,
                predicates = intent.predicates,
                subjects = subjects,
                limit = CANDIDATES,
                preferPast = intent.kind == MemoryIntentKind.PAST
            )
        ).filter { found ->
            if (intent.predicates.isNotEmpty()) {
                found.fact.predicate in intent.predicates
            } else {
                asked.isAnsweredBy(found.fact.text + " " + found.fact.obj) || (!asked.refersBack && found.signals.semantic >= CLEAR_MEANING)
            }
        }.take(MAX_FACTS).map { it.fact }
    }

    private companion object {
        const val MAX_FACTS = 3
        const val OVERVIEW_FACTS = 8

        /** Столько лучших записей проверяется на совпадение слов. */
        const val CANDIDATES = 12
        const val CLEAR_MEANING = 0.85f
    }
}
