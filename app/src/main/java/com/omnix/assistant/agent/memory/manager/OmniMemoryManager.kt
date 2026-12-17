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
import com.omnix.assistant.agent.memory.v2.FactCategory
import com.omnix.assistant.agent.memory.v2.FactSource
import com.omnix.assistant.agent.memory.v2.MemoryFact
import com.omnix.assistant.agent.memory.v2.OmniMemory2
import com.omnix.assistant.agent.memory.v2.SearchQuery
import com.omnix.assistant.agent.memory.v2.MemoryStore
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.exp
import kotlin.math.ln

/** Доступ к OMNIX Memory 2.0; null — ключ шифрования недоступен, работает старая память. */
fun interface Memory2Access {
    suspend fun memory(): OmniMemory2?
}

/**
 * Память OMNIX для остального приложения (чат, голос, инструменты, экран «Память»).
 *
 * С 16.12.2026 работает поверх OMNIX Memory 2.0 ([OmniMemory2]): факты с
 * историей, связи, гибридный поиск, шифрование. Прежние таблицы остаются
 * запасным путём, если ключ шифрования недоступен ([Memory2Access] вернул null), —
 * тогда поведение то же, что до 2.0.
 */
@Singleton
class OmniMemoryManager @Inject constructor(
    val workingMemory: WorkingMemory,
    private val memoryDao: MemoryDao,
    private val factDao: FactDao,
    private val preferenceDao: PreferenceDao,
    private val procedureDao: ProcedureDao,
    private val featureEngine: SemanticTextMatcher,
    private val memoryExtractor: AutonomousMemoryExtractor,
    private val memory2: Memory2Access
) {
    /** Фоновая работа памяти (разбор фразы локальной моделью) — не задерживает ответ. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private suspend fun v2(): OmniMemory2? = try {
        memory2.memory()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "memory 2.0 unavailable: ${e.javaClass.simpleName}")
        null
    }

    /** Ошибка памяти не должна ломать ответ пользователю: запрос идёт дальше без неё. */
    private suspend fun <T> guarded(fallback: T, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "memory 2.0 operation failed: ${e.javaClass.simpleName}")
        fallback
    }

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
        v2()?.let { memory ->
            val keyed = if (!key.isNullOrBlank() && !value.isNullOrBlank()) memory.rememberKeyed(key, value) else null
            val changes = keyed ?: run {
                val text = if (!key.isNullOrBlank() && !value.isNullOrBlank()) "$key: $value" else content
                memory.rememberExplicit(text.trim(), if (key != null) FactSource.TOOL else FactSource.USER_EXPLICIT)
            }
            return@withContext changes.firstNotNullOfOrNull { changedFact(it) }?.id ?: 0L
        }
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
        v2()?.let { memory ->
            val found = memory.search.search(SearchQuery(text = query, statuses = MemoryStore.CURRENT, limit = limit, minRelevance = 0.12f))
            memory.store.recordAccess(found.map { it.fact.id }, System.currentTimeMillis())
            return@withContext found.map { it.fact.toItem(it.score) }
        }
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
        v2()?.let { memory ->
            val target = targetQuery.lowercase().trim()
            val deleted = memory.forget(target)
            if (target == "всё" || target == "все") {
                // Сценарии (procedures) — тоже память: «забудь всё» чистит и их, и старые таблицы.
                procedureDao.getAllProcedures().forEach { procedureDao.deleteProcedure(it.triggerPhrase) }
                memoryDao.getAllMemoriesForVectorSearch().forEach { memoryDao.deleteMemoryById(it.id) }
                factDao.getAllFacts().forEach { factDao.deleteFact(it.factKey) }
                preferenceDao.getAllPreferences().forEach { preferenceDao.deletePreference(it.prefKey) }
                return@withContext ForgetResult(true, deleted.size, listOf("Вся память очищена"), "Хорошо. Я полностью очистил память о вас.")
            }
            return@withContext if (deleted.isNotEmpty()) {
                ForgetResult(true, deleted.size, deleted.map { it.text }, "Хорошо. Я стёр информацию о \"$target\" из памяти.")
            } else {
                ForgetResult(false, 0, emptyList(), "Я не нашёл в памяти записей о \"$target\".")
            }
        }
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
    suspend fun processTurnGovernance(userMessage: String, recentUserMessages: List<String> = emptyList()) = withContext(Dispatchers.IO) {
        v2()?.let { memory ->
            // Правила — сразу (микросекунды); непонятую фразу о себе разбирает локальная модель в фоне.
            val outcome = guarded(null) { memory.processTurn(userMessage, recentUserMessages, useLocalModel = false) }
            if (outcome != null && outcome.changes.isEmpty() && outcome.forgotten.isEmpty()) {
                background.launch {
                    delay(DEEP_EXTRACTION_DELAY_MS)
                    runCatching { memory.processTurn(userMessage, recentUserMessages, useLocalModel = true) }
                }
            }
            return@withContext
        }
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
    suspend fun buildPromptMemoryContext(userQuery: String): String = buildMemoryContexts(userQuery).first

    /**
     * Контекст памяти под этот вопрос: (для облака, только для телефона).
     * Объём — по намерению вопроса (1–3 факта для простого, до 10 для проекта),
     * чувствительное — только во втором (локальной модели).
     */
    suspend fun buildMemoryContexts(userQuery: String): Pair<String, String> = withContext(Dispatchers.IO) {
        v2()?.let { memory ->
            val ctx = guarded(null) { memory.contexts(userQuery) }
            val working = workingMemory.getWorkingContextSummary()
            if (ctx == null) return@withContext working to ""
            val cloud = listOf(working, ctx.profileCloud, ctx.cloud).filter { it.isNotBlank() }.joinToString("\n")
            val local = listOf(ctx.profileLocal, ctx.localOnly).filter { it.isNotBlank() }.joinToString("\n")
            return@withContext cloud to local
        }
        legacyPromptContext(userQuery) to ""
    }

    private suspend fun legacyPromptContext(userQuery: String): String {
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
        return if (result.length > 800) result.take(800) + "..." else result
    }

    private fun changedFact(change: com.omnix.assistant.agent.memory.v2.MemoryChange): MemoryFact? = when (change) {
        is com.omnix.assistant.agent.memory.v2.MemoryChange.Added -> change.fact
        is com.omnix.assistant.agent.memory.v2.MemoryChange.Updated -> change.fact
        is com.omnix.assistant.agent.memory.v2.MemoryChange.Confirmed -> change.fact
        is com.omnix.assistant.agent.memory.v2.MemoryChange.Disputed -> change.fact
        is com.omnix.assistant.agent.memory.v2.MemoryChange.Closed -> null
    }

    private fun MemoryFact.toItem(score: Float): MemoryItem = MemoryItem(
        id = id,
        type = when (category) {
            FactCategory.PREFERENCE, FactCategory.ROUTINE, FactCategory.HABIT, FactCategory.INSTRUCTION -> MemoryType.PREFERENCE
            FactCategory.EVENT, FactCategory.DECISION -> MemoryType.EPISODIC
            else -> MemoryType.FACT
        },
        key = predicate,
        content = text,
        importance = importance,
        confidence = confidence,
        accessCount = accessCount,
        createdAt = createdAt,
        updatedAt = updatedAt,
        lastAccessedAt = lastAccessedAt,
        relevanceScore = score
    )

    private fun calculateWordOverlap(s1: String, s2: String): Float {
        val w1 = s1.lowercase().split(Regex("[\\s,?.!]+")).filter { it.length >= 3 }.toSet()
        val w2 = s2.lowercase().split(Regex("[\\s,?.!]+")).filter { it.length >= 3 }.toSet()
        if (w1.isEmpty() || w2.isEmpty()) return 0f
        val intersection = w1.intersect(w2).size
        val union = w1.union(w2).size
        return intersection.toFloat() / union.toFloat()
    }

    private companion object {
        const val TAG = "OmniMemoryManager"

        /** Разбор локальной моделью — после ответа пользователю, а не вместо него. */
        const val DEEP_EXTRACTION_DELAY_MS = 3_000L

        /** Короче — это не цель забывания, а «Забудь.» или обрывок фразы. */
        const val MIN_FORGET_TARGET_LENGTH = 3

        /** Местоимения вместо цели: «забудь про это» не должно стирать всё подряд. */
        val FORGET_STOPWORDS = setOf(
            "это", "этом", "эту", "этот", "того", "том", "тот", "всего", "всём",
            "всем", "него", "неё", "нее", "них", "меня", "мне", "обо мне"
        )
    }
}
