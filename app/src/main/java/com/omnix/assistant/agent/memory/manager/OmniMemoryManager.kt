package com.omnix.assistant.agent.memory.manager

import com.omnix.assistant.agent.memory.WorkingMemory
import com.omnix.assistant.agent.memory.dao.FactDao
import com.omnix.assistant.agent.memory.dao.MemoryDao
import com.omnix.assistant.agent.memory.dao.PreferenceDao
import com.omnix.assistant.agent.memory.dao.ProcedureDao
import com.omnix.assistant.agent.memory.entity.*
import com.omnix.assistant.agent.memory.extractor.AutonomousMemoryExtractor
import com.omnix.assistant.agent.memory.model.ForgetResult
import com.omnix.assistant.agent.memory.model.MemoryItem
import com.omnix.assistant.agent.memory.model.MemoryType
import com.omnix.assistant.agent.memory.semantic.SemanticTextMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.exp
import kotlin.math.ln

/**
 * Memory Governance Engine 2.0 (OMNIX v0.5)
 * Реализует полный цикл управления памятью:
 * Extractor ──► Deduplication ──► Multi-Type Storage ──► Vector + TF-IDF Retrieval ──► Semantic Forget/Deletion.
 */
@Singleton
class OmniMemoryManager @Inject constructor(
    val workingMemory: WorkingMemory,
    private val memoryDao: MemoryDao,
    private val factDao: FactDao,
    private val preferenceDao: PreferenceDao,
    private val procedureDao: ProcedureDao,
    private val featureEngine: SemanticTextMatcher,
    private val memoryExtractor: AutonomousMemoryExtractor
) {
    /**
     * Сохранение нового воспоминания с вычислением вектора, дедупликацией и разрешением конфликтов
     */
    suspend fun remember(
        type: MemoryType,
        content: String,
        key: String? = null,
        value: String? = null,
        importance: Float = 0.5f,
        confidence: Float = 1.0f
    ): Long = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val cleanKey = key?.trim()?.lowercase()
        val cleanContent = content.trim()

        // 1. Векторное представление текста
        val vector = featureEngine.featurize(cleanContent)
        val vectorStr = featureEngine.serializeVector(vector)

        // 2. Дедупликация: поиск и удаление семантических дубликатов (>85% overlap слов или >0.88 векторное сходство)
        val allExisting = memoryDao.getAllMemoriesForVectorSearch()
        for (existing in allExisting) {
            val overlap = calculateWordOverlap(existing.content, cleanContent)
            val existingVector = featureEngine.deserializeVector(existing.embeddingVector)
            val vectorSim = featureEngine.computeCosineSimilarity(vector, existingVector)

            if (overlap >= 0.85f || vectorSim >= 0.88f || (!cleanKey.isNullOrBlank() && existing.keyName == cleanKey)) {
                // Удаляем старый дубликат в пользу новейшей записи
                memoryDao.deleteMemoryById(existing.id)
            }
        }

        // 3. Сохранение в специализированных таблицах (Facts / Preferences)
        if (!cleanKey.isNullOrBlank()) {
            when (type) {
                MemoryType.FACT -> {
                    factDao.insertFact(
                        FactEntity(
                            factKey = cleanKey,
                            factValue = value ?: cleanContent,
                            confidence = confidence,
                            updatedAt = now
                        )
                    )
                }
                MemoryType.PREFERENCE -> {
                    preferenceDao.insertPreference(
                        PreferenceEntity(
                            prefKey = cleanKey,
                            prefValue = value ?: cleanContent,
                            updatedAt = now
                        )
                    )
                }
                else -> Unit
            }
        }

        // 4. Сохранение в общую таблицу воспоминаний с важностью и уверенностью
        val entity = MemoryEntity(
            type = type.name,
            keyName = cleanKey,
            content = cleanContent,
            importance = importance.coerceIn(0.1f, 1.0f),
            confidence = confidence.coerceIn(0.1f, 1.0f),
            accessCount = 1,
            embeddingVector = vectorStr,
            createdAt = now,
            updatedAt = now,
            lastAccessedAt = now
        )

        memoryDao.insertMemory(entity)
    }

    /**
     * Семантический поиск воспоминаний по гибридной формуле (Cosine Vector + TF-IDF + Importance + Recency + Frequency):
     * Score = (CosineSim * 0.35) + (TfIdf * 0.25) + (Importance * 0.20) + (Recency * 0.10) + (Frequency * 0.10)
     */
    suspend fun recall(query: String, limit: Int = 3): List<MemoryItem> = withContext(Dispatchers.IO) {
        val q = query.lowercase().trim()
        val queryVector = featureEngine.featurize(q)
        val queryTokens = q.split(Regex("[\\s,?.!]+")).filter { it.length >= 2 }
        val allMemories = memoryDao.getAllMemoriesForVectorSearch()

        if (allMemories.isEmpty()) return@withContext emptyList()

        val now = System.currentTimeMillis()
        val totalDocs = allMemories.size.toDouble()
        val scoredList = mutableListOf<Pair<MemoryEntity, Float>>()

        for (mem in allMemories) {
            val memText = "${mem.keyName.orEmpty()} ${mem.content}".lowercase()
            val memTokens = memText.split(Regex("[\\s,?.!]+")).filter { it.length >= 2 }

            // 1. Vector Cosine Similarity
            val memVector = featureEngine.deserializeVector(mem.embeddingVector)
            val cosineSim = featureEngine.computeCosineSimilarity(queryVector, memVector)

            // 2. TF-IDF Lexical Match
            var tfIdfScore = 0f
            for (token in queryTokens) {
                if (memTokens.any { it.contains(token) || token.contains(it) }) {
                    val docFrequency = allMemories.count { it.content.contains(token, ignoreCase = true) }.coerceAtLeast(1)
                    val idf = ln(1.0 + (totalDocs / docFrequency.toDouble()))
                    tfIdfScore += idf.toFloat()
                }
            }
            val normalizedTfIdf = (tfIdfScore / 2.5f).coerceAtMost(1.0f)

            // 3. Временные и частотные факторы
            val daysAgo = (now - mem.lastAccessedAt) / (1000f * 60 * 60 * 24)
            val recencyFactor = exp(-daysAgo / 30.0f)
            val frequencyFactor = (mem.accessCount / 10.0f).coerceAtMost(1.0f)

            // 4. Итоговый скор
            val totalScore = (cosineSim * 0.35f) +
                    (normalizedTfIdf * 0.25f) +
                    (mem.importance * 0.20f) +
                    (recencyFactor * 0.10f) +
                    (frequencyFactor * 0.10f)

            if (cosineSim > 0.18f || normalizedTfIdf > 0.20f || mem.importance >= 0.85f) {
                scoredList.add(mem to totalScore)
            }
        }

        val topResults = scoredList
            .sortedByDescending { it.second }
            .take(limit)

        topResults.forEach { (entity, _) ->
            memoryDao.recordAccess(entity.id, now)
        }

        topResults.map { (entity, score) -> entity.toDomain(score) }
    }

    /**
     * Семантическое удаление / забывание факта («Джарвис, забудь, что я хотел BMW»)
     */
    suspend fun forgetMemory(targetQuery: String): ForgetResult = withContext(Dispatchers.IO) {
        val cleanTarget = targetQuery.lowercase().trim()
        if (cleanTarget == "всё" || cleanTarget == "все") {
            // Полная очистка памяти — ВСЕ четыре таблицы: воспоминания,
            // факты, предпочтения и процедуры. Факты/предпочтения —
            // структурированные близнецы воспоминаний (remember() пишет их
            // одним пакетом); процедуры — записанные сценарии, которые
            // WorkflowExecutor исполняет по триггеру («сон», «работа»).
            // Оставить любой из этих слоёв значило бы показать в браузере
            // памяти «помню» после «забудь всё».
            val all = memoryDao.getAllMemoriesForVectorSearch()
            all.forEach { memoryDao.deleteMemoryById(it.id) }
            factDao.getAllFacts().forEach { factDao.deleteFact(it.factKey) }
            preferenceDao.getAllPreferences().forEach { preferenceDao.deletePreference(it.prefKey) }
            procedureDao.getAllProcedures().forEach { procedureDao.deleteProcedure(it.triggerPhrase) }
            return@withContext ForgetResult(
                isSuccess = true,
                deletedCount = all.size,
                deletedSummaries = listOf("Вся память очищена"),
                confirmationMessage = "Хорошо. Я полностью очистил память о вас."
            )
        }

        // «Забудь.», «Забудь про это»: пустая или местоимённая цель — не
        // команда стереть всё и не повод удалять всё, где встречается «это».
        if (cleanTarget.length < MIN_FORGET_TARGET_LENGTH || cleanTarget in FORGET_STOPWORDS) {
            return@withContext ForgetResult(
                isSuccess = false,
                deletedCount = 0,
                deletedSummaries = emptyList(),
                confirmationMessage = "Я не нашёл в памяти записей о \"$cleanTarget\"."
            )
        }

        val queryVector = featureEngine.featurize(cleanTarget)
        val allMemories = memoryDao.getAllMemoriesForVectorSearch()
        val toDelete = mutableListOf<MemoryEntity>()
        // Цель должна начинать слово: «александр» находит «Александра»,
        // но «это» не находит «поэтому».
        val wordStart = Regex("(?iu)(^|[^\\p{L}\\p{N}])" + Regex.escape(cleanTarget))

        for (mem in allMemories) {
            val memVector = featureEngine.deserializeVector(mem.embeddingVector)
            val similarity = featureEngine.computeCosineSimilarity(queryVector, memVector)
            val containsWord = wordStart.containsMatchIn(mem.content) ||
                    (mem.keyName?.let { wordStart.containsMatchIn(it) } == true)

            if (similarity >= 0.40f || containsWord) {
                toDelete.add(mem)
            }
        }

        val deletedSummaries = mutableListOf<String>()
        for (mem in toDelete) {
            memoryDao.deleteMemoryById(mem.id)
            mem.keyName?.let { key ->
                factDao.deleteFact(key)
                preferenceDao.deletePreference(key)
            }
            deletedSummaries.add(mem.content)
        }

        if (toDelete.isNotEmpty()) {
            ForgetResult(
                isSuccess = true,
                deletedCount = toDelete.size,
                deletedSummaries = deletedSummaries,
                confirmationMessage = "Хорошо. Я стёр информацию о \"$cleanTarget\" из памяти."
            )
        } else {
            ForgetResult(
                isSuccess = false,
                deletedCount = 0,
                deletedSummaries = emptyList(),
                confirmationMessage = "Я не нашёл в памяти записей о \"$cleanTarget\"."
            )
        }
    }

    /**
     * Фоновый конвейер Governance: извлекает и сохраняет только важные факты, либо стирает по запросу
     */
    suspend fun processTurnGovernance(userMessage: String) = withContext(Dispatchers.IO) {
        val extracted = memoryExtractor.extractFromTurn(userMessage) ?: return@withContext

        if (extracted.governanceAction == "DELETE_FORGET") {
            forgetMemory(extracted.key ?: userMessage)
        } else if (extracted.shouldRemember) {
            val type = try { MemoryType.valueOf(extracted.type) } catch (_: Exception) { MemoryType.FACT }
            remember(
                type = type,
                content = extracted.content,
                key = extracted.key,
                value = extracted.value,
                importance = extracted.importance,
                confidence = extracted.confidence
            )
        }
    }

    /**
     * Формирует сжатый контекст из top-3 самых релевантных фактов для системного промпта
     * Лимит: максимум 200 токенов (не более ~800 символов), чтобы не раздувать промпт AI.
     */
    suspend fun buildPromptMemoryContext(userQuery: String): String = withContext(Dispatchers.IO) {
        val relevant = recall(userQuery, limit = 3)
        val sb = StringBuilder()

        val working = workingMemory.getWorkingContextSummary()
        if (working.isNotBlank()) {
            sb.append("$working\n")
        }

        if (relevant.isNotEmpty()) {
            sb.append("Память о пользователе:\n")
            var tokenBudget = 180 // ~180 слов/токенов
            for (item in relevant) {
                val wordsCount = item.content.split(Regex("\\s+")).size
                if (tokenBudget - wordsCount >= 0) {
                    sb.append("• ${item.content}\n")
                    tokenBudget -= wordsCount
                } else {
                    break
                }
            }
        }

        val result = sb.toString().trim()
        return@withContext if (result.length > 800) result.take(800) + "..." else result
    }

    private fun calculateWordOverlap(s1: String, s2: String): Float {
        val w1 = s1.lowercase().split(Regex("[\\s,?.!]+")).filter { it.length >= 3 }.toSet()
        val w2 = s2.lowercase().split(Regex("[\\s,?.!]+")).filter { it.length >= 3 }.toSet()
        if (w1.isEmpty() || w2.isEmpty()) return 0f
        val intersection = w1.intersect(w2).size
        val union = w1.union(w2).size
        return intersection.toFloat() / union.toFloat()
    }

    private companion object {
        /** Короче — это не цель забывания, а «Забудь.» или обрывок фразы. */
        const val MIN_FORGET_TARGET_LENGTH = 3

        /** Местоимения вместо цели: «забудь про это» не должно стирать всё подряд. */
        val FORGET_STOPWORDS = setOf(
            "это", "этом", "эту", "этот", "того", "том", "тот", "всего", "всём",
            "всем", "него", "неё", "нее", "них", "меня", "мне", "обо мне"
        )
    }
}
