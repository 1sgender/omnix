package com.omnix.assistant.agent.memory.v2.store

import com.omnix.assistant.agent.localai.GenerationConfig
import com.omnix.assistant.agent.localai.LocalModelManager
import com.omnix.assistant.agent.memory.v2.FactCandidate
import com.omnix.assistant.agent.memory.v2.LocalFactExtractor
import com.omnix.assistant.agent.memory.v2.Predicates
import com.omnix.assistant.agent.memory.v2.Subjects
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Уровень 3 извлечения: локальная Qwen 2.5 на телефоне разбирает фразу,
 * которую не поняли правила. Только если модель уже загружена (ради памяти её
 * не грузят), не чаще раза в [MIN_INTERVAL_MS], с коротким ответом и таймаутом.
 * В облако фраза не уходит.
 *
 * Ответ модели — строки «предикат|значение»; принимаются только предикаты из
 * белого списка, а значение обязано состоять из слов самой фразы
 * (проверяет [com.omnix.assistant.agent.memory.v2.MemoryExtractionEngine.extract]).
 */
class LocalLlmFactExtractor(
    private val models: LocalModelManager,
    private val nowMs: () -> Long = System::currentTimeMillis
) : LocalFactExtractor {

    @Volatile private var lastRunAt = 0L

    override suspend fun extract(text: String, language: String): List<FactCandidate> {
        if (!models.isReady()) return emptyList()
        val now = nowMs()
        if (now - lastRunAt < MIN_INTERVAL_MS) return emptyList()
        lastRunAt = now
        val runtime = models.runtimeOrNull() ?: return emptyList()
        val answer = withTimeoutOrNull(TIMEOUT_MS) {
            runtime.generate(prompt(text), GenerationConfig(maxTokens = MAX_TOKENS, temperature = 0f, topK = 1)).text
        } ?: return emptyList()
        return parse(answer, language)
    }

    companion object {
        private const val MIN_INTERVAL_MS = 120_000L
        private const val TIMEOUT_MS = 6_000L
        private const val MAX_TOKENS = 64
        private const val CONFIDENCE = 0.6f

        val ALLOWED = setOf(
            Predicates.NAME, Predicates.LIVES_IN, Predicates.FROM, Predicates.WORKS_AS, Predicates.WORKS_AT,
            Predicates.STUDIES_AT, Predicates.LIKES, Predicates.DISLIKES, Predicates.STRUGGLES_WITH, Predicates.HABIT,
            Predicates.GOAL, Predicates.OWNS, Predicates.WANTS, Predicates.HEALTH
        )

        fun prompt(text: String): String = buildString {
            append("<|im_start|>system\n")
            append("Extract facts the user states about themselves. Output one per line as predicate|value, ")
            append("value copied from the message words. Predicates: ").append(ALLOWED.joinToString(", "))
            append(". If none, output NONE.<|im_end|>\n")
            append("<|im_start|>user\n").append(text.take(MAX_INPUT)).append("<|im_end|>\n")
            append("<|im_start|>assistant\n")
        }

        private const val MAX_INPUT = 280

        fun parse(answer: String, language: String): List<FactCandidate> = answer.lineSequence()
            .map { it.trim().trim('-', '*', ' ') }
            .filter { it.contains('|') }
            .mapNotNull { line ->
                val (p, v) = line.split('|', limit = 2).map { it.trim() }
                if (p !in ALLOWED || v.isBlank() || v.length > 80) null
                else FactCandidate(Subjects.USER, p, v, language, CONFIDENCE)
            }
            .take(3)
            .toList()
    }
}
