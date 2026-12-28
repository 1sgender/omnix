package com.omnix.assistant.agent.discovery

import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.fast.CommandFuzzy
import com.omnix.assistant.agent.memory.semantic.SemanticTextMatcher
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Tool Discovery Engine 2.0 (Высокоточный гибридный семантический фильтр)
 * Использует:
 * 1. BM25 / TF-IDF частотное взвешивание с обратной документной частотой (IDF) — 45% веса
 * 2. Расширенный SynonymDictionary (RU + EN) — 35% веса
 * 3. Fuzzy Levenshtein Matching для устойчивости к опечаткам — 15% веса
 * 4. Концептуальный Cosine Similarity — 5% веса
 * Время выполнения: < 5 мс.
 */
@Singleton
class ToolDiscoveryEngine @Inject constructor(
    private val featureEngine: SemanticTextMatcher
) {
    /**
     * Выбирает топ релевантных инструментов для запроса
     */
    fun discoverTools(
        userQuery: String,
        allTools: List<OmniTool>,
        maxTools: Int = 4
    ): List<OmniTool> {
        val q = userQuery.lowercase().trim()
        if (q.isEmpty() || allTools.isEmpty()) return emptyList()

        // 1. Глубокий анализ: является ли запрос чистой беседой/теорией (без действий с телефоном)
        val isPureConversation = isConversationalQuery(q)

        // 2. Векторный семантический поиск
        val queryVector = featureEngine.featurize(q)
        // Служебные слова («да», «на», «мне», «можешь») совпадали с кусками описаний
        // чужих инструментов и вытесняли нужный: на «да» облако получало календарь.
        val typedWords = q.split(Regex("[\\s,?.!]+")).filter { it.length >= MIN_QUERY_WORD && it !in STOP_WORDS }

        // 3. Подготовка корпуса документов для BM25
        val toolCorpus = allTools.map { tool ->
            val text = "${tool.toolId} ${tool.name} ${tool.description} ${tool.category.displayName}".lowercase()
            val tokens = text.split(Regex("[\\s,?.!_:-]+")).filter { it.length >= 2 }
            tool to tokens
        }

        // Опечатки («будилник», «фанарик», 17.12): к слову запроса добавляется ближайшее слово
        // описаний инструментов (на букву, у длинных — на две). Это только подбор инструментов,
        // выполняет команду по-прежнему модель.
        val queryWords = withTypoFixes(typedWords, toolCorpus.flatMapTo(HashSet()) { it.second })

        val avgDocLen = toolCorpus.map { it.second.size }.average().coerceAtLeast(1.0)
        val totalDocs = toolCorpus.size.toDouble()

        val scoredTools = mutableListOf<Pair<OmniTool, Float>>()

        // Пункт аудита #15: один переиспользуемый буфер для векторов инструментов —
        // queryVector живёт отдельно (выделен выше), его не трогаем.
        val toolVectorBuffer = FloatArray(SemanticTextMatcher.VECTOR_DIM)

        for ((tool, docTokens) in toolCorpus) {
            val toolText = docTokens.joinToString(" ")

            // A. BM25 / TF-IDF Scoring (Основной статистический компонент)
            var bm25Score = 0f
            val docLen = docTokens.size.toDouble()
            val k1 = 1.2
            val b = 0.75

            for (word in queryWords) {
                val matchingDocsCount = toolCorpus.count { (_, tokens) -> tokens.any { it.contains(word) } }.coerceAtLeast(1)
                val idf = ln(1.0 + (totalDocs - matchingDocsCount + 0.5) / (matchingDocsCount + 0.5)).coerceAtLeast(0.1)

                val termFrequency = docTokens.count { it.contains(word) }.toDouble()
                if (termFrequency > 0) {
                    val tf = (termFrequency * (k1 + 1.0)) / (termFrequency + k1 * (1.0 - b + b * (docLen / avgDocLen)))
                    bm25Score += (idf * tf).toFloat()
                }
            }

            // B. Synonym Boost (Семантическое попадание по словарю действий)
            var synonymBoost = 0f
            for (word in queryWords) {
                val synonyms = SynonymDictionary.getSynonyms(word)
                for (syn in synonyms) {
                    if (toolText.contains(syn)) {
                        synonymBoost += 0.35f
                        break
                    }
                }
            }

            // C. Fuzzy Levenshtein Matching (Устойчивость к голосовым опечаткам)
            var fuzzyBoost = 0f
            for (word in queryWords) {
                if (word.length >= 4) {
                    for (token in docTokens) {
                        if (token.length >= 4) {
                            val similarity = calculateFuzzySimilarity(word, token)
                            if (similarity >= 0.75f) {
                                fuzzyBoost = max(fuzzyBoost, similarity * 0.25f)
                            }
                        }
                    }
                }
            }

            // D. Vector Cosine Similarity (Фоновый семантический компонент)
            // Пункт аудита #15: zero-аллокация — заполняем переиспользуемый буфер.
            val toolVector = featureEngine.featurizeInto(toolText, toolVectorBuffer)
            val semanticScore = featureEngine.computeCosineSimilarity(queryVector, toolVector)

            // Защита от ложных срабатываний: если нет ни одного лексического/синонимического/fuzzy совпадения -> скор 0
            val hasExplicitMatch = (bm25Score > 0f || synonymBoost > 0f || fuzzyBoost > 0f)
            if (!hasExplicitMatch) {
                continue
            }

            // E. Взвешенный итоговый балл (BM25: 45%, Синонимы: 35%, Fuzzy: 15%, Вектор: 5%)
            val normalizedBm25 = (bm25Score / 2.0f).coerceAtMost(1.0f)
            val normalizedSynonym = (synonymBoost / 0.35f).coerceAtMost(1.0f)
            val normalizedFuzzy = (fuzzyBoost / 0.25f).coerceAtMost(1.0f)

            val totalScore = (normalizedBm25 * 0.45f) +
                    (normalizedSynonym * 0.35f) +
                    (normalizedFuzzy * 0.15f) +
                    (semanticScore * 0.05f)

            scoredTools.add(tool to totalScore)
        }

        // 4. Отбираем инструменты, преодолевшие строгий порог релевантности
        val threshold = if (isPureConversation) 0.55f else 0.25f
        val filtered = scoredTools
            .filter { it.second >= threshold }
            .sortedByDescending { it.second }
            .map { it.first }
            .take(maxTools)

        return filtered
    }

    private fun withTypoFixes(words: List<String>, vocabulary: Set<String>): List<String> {
        val fixes = words.mapNotNull { word ->
            if (word.length < MIN_FUZZY_WORD || word in vocabulary) return@mapNotNull null
            val limit = if (word.length >= LONG_FUZZY_WORD) 2 else 1
            val close = vocabulary.filter { v ->
                v.length >= MIN_FUZZY_WORD && kotlin.math.abs(v.length - word.length) <= limit &&
                    CommandFuzzy.distance(word, v, limit) <= limit
            }
            close.minByOrNull { CommandFuzzy.distance(word, it, limit) }
        }
        return (words + fixes).distinct()
    }

    private fun isConversationalQuery(query: String): Boolean {
        val q = query.lowercase().trim()

        // Если запрос содержит глаголы/команды управления устройством -> это НЕ чистая беседа
        val hasDeviceAction = q.contains("включи") || q.contains("выключи") || q.contains("погаси") ||
                q.contains("зажги") || q.contains("открой") || q.contains("запусти") ||
                q.contains("позвони") || q.contains("набери") || q.contains("отправь") ||
                q.contains("напиши") || q.contains("поставь") || q.contains("громк") ||
                q.contains("звук") || q.contains("тиш") || q.contains("тише") || q.contains("потише") ||
                q.contains("громче") || q.contains("погромче") || q.contains("убав") || q.contains("прибав") ||
                q.contains("фонарик") || q.contains("батаре") ||
                q.contains("заряд") || q.contains("скриншот") || q.contains("блютуз") ||
                q.contains("вайфай") || q.contains("маршрут") || q.contains("навигатор") ||
                q.contains("экран") || q.contains("кликни") || q.contains("нажми") ||
                q.contains("запомни") || q.contains("забудь")

        if (hasDeviceAction) return false

        // Вопросительные/энциклопедические/генеративные запросы
        return q.startsWith("почему") ||
                q.startsWith("зачем") ||
                q.startsWith("объясни") ||
                q.startsWith("расскажи") ||
                q.startsWith("что такое") ||
                q.startsWith("кто такой") ||
                q.startsWith("кто такая") ||
                q.startsWith("в чем разница") ||
                q.startsWith("как работает") ||
                q.startsWith("как приготовить") ||
                q.startsWith("переведи") ||
                q.startsWith("напиши стих") ||
                q.startsWith("придумай") ||
                q.startsWith("посоветуй фильм") ||
                q.startsWith("скажи") ||
                q.contains("смысл жизни")
    }

    /**
     * Вычисляет процент схожести двух слов на основе расстояния Левенштейна (0.0 - 1.0)
     */
    fun calculateFuzzySimilarity(s1: String, s2: String): Float {
        if (s1 == s2) return 1.0f
        val distance = levenshteinDistance(s1, s2)
        val maxLen = max(s1.length, s2.length)
        if (maxLen == 0) return 1.0f
        return (1.0f - (distance.toFloat() / maxLen.toFloat())).coerceIn(0.0f, 1.0f)
    }

    /**
     * Алгоритм расстояния Левенштейна (Levenshtein Distance)
     */
    private fun levenshteinDistance(lhs: CharSequence, rhs: CharSequence): Int {
        val lhsLen = lhs.length
        val rhsLen = rhs.length

        var cost = IntArray(lhsLen + 1) { it }
        var newCost = IntArray(lhsLen + 1) { 0 }

        for (i in 1..rhsLen) {
            newCost[0] = i
            for (j in 1..lhsLen) {
                val match = if (lhs[j - 1] == rhs[i - 1]) 0 else 1
                val costReplace = cost[j - 1] + match
                val costInsert = cost[j] + 1
                val costDelete = newCost[j - 1] + 1

                newCost[j] = min(min(costInsert, costDelete), costReplace)
            }
            val swap = cost
            cost = newCost
            newCost = swap
        }

        return cost[lhsLen]
    }

    /**
     * Генерирует компактный системный промпт ТОЛЬКО для отобранных инструментов.
     *
     * Длину ответа здесь НЕ задаём: сервер сам выбирает правила по источнику
     * (голос — коротко, чат — развёрнуто). Клиентское «1-2 предложения»
     * добавлялось после серверного промпта и делало чат куцым.
     */
    /**
     * Короткий список ВСЕХ инструментов, кроме уже описанных подробно. Подбор по словам
     * ошибается (аудит 13.12: ~треть реальных просьб не получала нужный инструмент,
     * и облако отвечало «не могу отправить», «не знаю погоду»). Со списком модель
     * всегда знает, что умеет телефон, и может вызвать любой инструмент.
     */
    fun buildToolCatalogPrompt(allTools: List<OmniTool>, detailed: List<OmniTool>, maxChars: Int = Int.MAX_VALUE): String {
        val detailedIds = detailed.map { it.toolId }.toSet()
        val rest = allTools
            .filter { it.toolId !in detailedIds && !it.description.contains(NOT_READY_MARK) }
            .sortedBy { it.toolId }
        if (rest.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append("Остальные инструменты телефона (ты умеешь всё это; не отвечай «не могу», ")
        sb.append("если подходящий инструмент есть — вызывай его тем же JSON, параметры по смыслу описания). ")
        // «Покажи напоминания» → «их нет», а их два (аудит 24.12): модель отвечала, не посмотрев.
        sb.append("Что есть на телефоне (звонки, контакты, напоминания, сценарии, сообщения, календарь, файлы), ты сам не видишь: ")
        sb.append("узнай инструментом, а если такого нет — так и скажи, но не говори «нет» или «пусто»:\n")
        val footer = if (detailed.isEmpty()) CATALOG_FOOTER else ""
        // Сначала все инструменты коротко (только id и начало описания), затем — сколько влезет.
        for (descriptionChars in listOf(CATALOG_DESCRIPTION_CHARS, SHORT_DESCRIPTION_CHARS, 0)) {
            val lines = rest.joinToString("") { tool ->
                val text = tool.description.take(descriptionChars)
                if (text.isEmpty()) "- \"${tool.toolId}\"\n" else "- \"${tool.toolId}\": $text\n"
            }
            if (sb.length + lines.length + footer.length <= maxChars || descriptionChars == 0) {
                sb.append(lines)
                break
            }
        }
        // Не влезли даже одни названия — список всё равно остаётся: место уступает память.
        sb.append(footer)
        return sb.toString()
    }

    fun buildTargetedToolsPrompt(discoveredTools: List<OmniTool>): String {
        if (discoveredTools.isEmpty()) return ""

        val sb = StringBuilder()
        sb.append("Отобранные системные инструменты для текущей задачи:\n")

        discoveredTools.forEach { tool ->
            val offline = if (tool.isOffline) "[ОФЛАЙН]" else "[ОНЛАЙН]"
            sb.append("- \"${tool.toolId}\" $offline (Риск: ${tool.riskLevel}): ${tool.description}. Схема: ${tool.parametersSchema}\n")
        }

        sb.append("\nЕсли требуется действие, верни JSON:\n")
        sb.append("{\"tool_calls\": [{\"tool\": \"идентификатор_инструмента\", \"arguments\": { ... }}]}\n")
        sb.append(LOOK_FIRST)
        sb.append("Если действие не требуется — отвечай обычным текстом, без JSON.\n")

        return sb.toString()
    }

    private companion object {
        const val MIN_QUERY_WORD = 3
        private const val MIN_FUZZY_WORD = 4
        private const val LONG_FUZZY_WORD = 8
        const val CATALOG_DESCRIPTION_CHARS = 120
        const val SHORT_DESCRIPTION_CHARS = 50

        /** 28.12: на «добавь в контакты последнего позвонившего» модель просила номер, который знает сам телефон. */
        const val LOOK_FIRST = "Не спрашивай то, что знает телефон: вместо имени или номера передай «последний звонивший», " +
            "«последний пропущенный», «последний набранный» или «автор последней смс». Шагов в tool_calls может быть несколько; " +
            "найденное первым шагом — «\$1.number», «\$1.name».\n"
        const val CATALOG_FOOTER = "\nЕсли требуется действие, верни JSON:\n" +
            "{\"tool_calls\": [{\"tool\": \"идентификатор_инструмента\", \"arguments\": { ... }}]}\n" + LOOK_FIRST +
            "Если действие не требуется — отвечай обычным текстом, без JSON.\n"
        const val NOT_READY_MARK = "будет в следующих версиях"

        val STOP_WORDS = setOf(
            "нет", "что", "как", "так", "там", "тут", "уже", "ещё", "еще", "это", "мне", "меня", "мой", "моя",
            "моё", "мои", "его", "её", "ему", "для", "про", "без", "под", "над", "очень", "пожалуйста",
            "можешь", "можно", "надо", "нужно", "будет", "есть", "был", "была", "сейчас", "тебя", "тебе"
        )
    }
}
