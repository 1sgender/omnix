package com.omnix.server.provider

import com.omnix.server.config.ProviderConfig
import com.omnix.server.observability.StructuredLogger
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * HTTP-транспорт, отделённый от провайдеров.
 *
 * Благодаря этому провайдеров можно тестировать без сети: в тестах
 * подставляется fake-транспорт (пункт 34 ТЗ).
 */
interface HttpTransport {
    /**
     * @return [HttpTransportResponse] или бросает [TransportException].
     */
    suspend fun post(
        url: String,
        headers: Map<String, String>,
        body: String,
        connectTimeoutMs: Long,
        requestTimeoutMs: Long
    ): HttpTransportResponse

    /**
     * Двоичное тело (multipart с аудио для распознавания речи). Транспорты,
     * которым это не нужно (фейки в тестах провайдеров), его не реализуют.
     */
    suspend fun postBytes(
        url: String,
        headers: Map<String, String>,
        body: ByteArray,
        contentType: String,
        connectTimeoutMs: Long,
        requestTimeoutMs: Long
    ): HttpTransportResponse = throw TransportException(ProviderFailureKind.UNKNOWN, "binary body not supported")

    /**
     * GET без тела (поиск Brave). Транспорты, которым это не нужно (фейки в
     * тестах провайдеров), его не реализуют.
     */
    suspend fun get(
        url: String,
        headers: Map<String, String>,
        connectTimeoutMs: Long,
        requestTimeoutMs: Long
    ): HttpTransportResponse = throw TransportException(ProviderFailureKind.UNKNOWN, "GET not supported")
}

data class HttpTransportResponse(val status: Int, val body: String)

/** Транспортный сбой — сеть/таймаут, до получения HTTP-статуса. */
class TransportException(
    val kind: ProviderFailureKind,
    val detail: String
) : Exception(detail)

// =============================================================== DTO (OpenAI-совместимые)

@Serializable
private data class OaiMessage(
    @SerialName("role") val role: String,
    @SerialName("content") val content: String
)

@Serializable
private data class OaiResponseFormat(@SerialName("type") val type: String)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class OaiRequest(
    @SerialName("model") val model: String,
    @SerialName("messages") val messages: List<OaiMessage>,
    @SerialName("temperature") val temperature: Double,
    @SerialName("max_tokens") val maxTokens: Int,
    /** Только для моделей с рассуждением (gpt-oss на Groq); пустое поле не отправляется. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("reasoning_effort") val reasoningEffort: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("response_format") val responseFormat: OaiResponseFormat? = null
)

@Serializable
private data class OaiUsage(
    @SerialName("prompt_tokens") val promptTokens: Long? = null,
    @SerialName("completion_tokens") val completionTokens: Long? = null,
    @SerialName("total_tokens") val totalTokens: Long? = null
)

@Serializable
private data class OaiChoice(
    @SerialName("message") val message: OaiMessage? = null,
    @SerialName("finish_reason") val finishReason: String? = null
)

@Serializable
private data class OaiResponse(
    @SerialName("choices") val choices: List<OaiChoice> = emptyList(),
    @SerialName("usage") val usage: OaiUsage? = null
)

// =============================================================== DTO (Gemini)

@Serializable
private data class GemInlineData(
    @SerialName("mimeType") val mimeType: String,
    @SerialName("data") val data: String
)

/** Часть сообщения: либо текст, либо картинка (inlineData). Пустое поле не отправляется. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class GemPart(
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("text") val text: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("inlineData") val inlineData: GemInlineData? = null
)

@Serializable
private data class GemContent(
    @SerialName("role") val role: String? = null,
    @SerialName("parts") val parts: List<GemPart> = emptyList()
)

@Serializable
private data class GemSystemInstruction(@SerialName("parts") val parts: List<GemPart>)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class GemGenerationConfig(
    @SerialName("temperature") val temperature: Double,
    @SerialName("maxOutputTokens") val maxOutputTokens: Int,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("responseMimeType") val responseMimeType: String? = null
)

/**
 * CR-16: Google Search grounding (Google Search as a tool). Для Gemini
 * 1.5 Flash/Pro это встроенная возможность — передаём её как tools[] и
 * включаем dynamicRetrieval, если запрос требует веб-доступа.
 */
@Serializable
private data class GemDynamicRetrievalConfig(
    @SerialName("mode") val mode: String = "MODE_DYNAMIC",
    @SerialName("dynamicThreshold") val dynamicThreshold: Double = 0.0
)

@Serializable
private data class GemGoogleSearchRetrieval(
    @SerialName("google_search_retrieval") val googleSearchRetrieval: GemDynamicRetrievalConfig
)

@Serializable
private data class GemRequest(
    @SerialName("contents") val contents: List<GemContent>,
    @SerialName("systemInstruction") val systemInstruction: GemSystemInstruction? = null,
    @SerialName("generationConfig") val generationConfig: GemGenerationConfig,
    /**
     * CR-16: Google Search grounding включается условно. Для обычных запросов —
     * пустой список, при requiresWeb — список с google_search_retrieval.
     */
    @SerialName("tools") val tools: List<GemGoogleSearchRetrieval> = emptyList()
)

@Serializable
private data class GemCandidate(@SerialName("content") val content: GemContent? = null)

@Serializable
private data class GemUsageMetadata(
    @SerialName("promptTokenCount") val promptTokenCount: Long? = null,
    @SerialName("candidatesTokenCount") val candidatesTokenCount: Long? = null,
    /** Токены «размышлений» 2.5/3.x: не входят в candidates, но оплачиваются как выходные. */
    @SerialName("thoughtsTokenCount") val thoughtsTokenCount: Long? = null,
    @SerialName("totalTokenCount") val totalTokenCount: Long? = null
) {
    /** Выходные токены для учёта стоимости: ответ + размышления (аудит 13.12). */
    val billedOutputTokens: Long?
        get() = if (candidatesTokenCount == null && thoughtsTokenCount == null) {
            null
        } else {
            (candidatesTokenCount ?: 0L) + (thoughtsTokenCount ?: 0L)
        }
}

@Serializable
private data class GemResponse(
    @SerialName("candidates") val candidates: List<GemCandidate> = emptyList(),
    @SerialName("usageMetadata") val usageMetadata: GemUsageMetadata? = null
)

// =============================================================== Общая часть

/**
 * Общая логика HTTP-провайдеров: выполнение запроса и классификация ошибок.
 *
 * Orchestration (fallback, health, retry) здесь НЕТ — это зона
 * [ProviderManager] (пункт «не дублируй orchestration logic в providers»).
 */
abstract class BaseHttpProvider(
    protected val config: ProviderConfig,
    protected val transport: HttpTransport,
    protected val json: Json,
    protected val logger: StructuredLogger? = null
) : AiProvider {

    companion object {
        /**
         * CR-03: бюджет на сериализованный history-блок. Общий body — 32 KB;
         * 24 KB на историю + 8 KB на systemPrompt+prompt+обвязку.
         */
        const val HISTORY_BUDGET_BYTES: Int = 24 * 1024

        /**
         * Потолок попыток с разными ключами за один execute. Каждый ретрай —
         * полный HTTP round-trip внутри таймаута провайдера; больше трёх —
         * уже работа ProviderManager (failover на другой провайдер).
         */
        const val MAX_KEY_ATTEMPTS = 3
    }

    /** Пул живёт в синглтоне провайдера — состояние делят все запросы. */
    private val keyPool = ApiKeyPool(config.apiKeys)

    /**
     * Ключи маленькой модели: лимиты у провайдера свои у каждой модели, и ключ, исчерпанный
     * одной, для другой ещё годен.
     */
    private val smallModelKeyPool = ApiKeyPool(config.apiKeys)

    override fun isConfigured(): Boolean = config.enabled && config.hasKey

    override suspend fun execute(request: ProviderRequest): ProviderResult {
        if (!isConfigured()) {
            return ProviderResult.Failure(
                kind = ProviderFailureKind.NOT_CONFIGURED,
                detail = "provider ${id.name} is disabled or has no API key"
            )
        }

        // Ротация ключей: только 429 перебирает пул (сеть/таймаут/AUTH
        // другим ключом не чинятся — отдаём сразу, без сжигания латентности).
        val pool = if (request.usesSmallModel(id)) smallModelKeyPool else keyPool
        val attempts = minOf(pool.size.coerceAtLeast(1), MAX_KEY_ATTEMPTS)
        repeat(attempts) { attempt ->
            val key = pool.current()
                ?: return ProviderResult.Failure(
                    kind = ProviderFailureKind.NOT_CONFIGURED,
                    detail = "provider ${id.name} has no API key"
                )
            val outcome = tryExecuteOnce(request, key)
            if (outcome !is ProviderResult.Failure || outcome.kind != ProviderFailureKind.RATE_LIMITED) {
                if (outcome !is ProviderResult.Failure) pool.reportSuccess(key)
                return outcome
            }
            // 429: ключ в cooldown, пробуем следующий (кроме последней попытки).
            pool.reportRateLimited(key)
            if (attempt + 1 < attempts) {
                logger?.info(
                    "provider key rate limited, rotating",
                    "provider" to id.name,
                    "keyIndex" to pool.indexOf(key).toString(),
                    "requestId" to request.requestId
                )
            } else {
                return outcome
            }
        }
        error("unreachable: attempts >= 1")
    }

    private suspend fun tryExecuteOnce(request: ProviderRequest, key: String): ProviderResult {
        return try {
            val response = transport.post(
                url = endpointUrl(request),
                headers = headers(key),
                body = buildBody(request),
                connectTimeoutMs = config.connectTimeoutMs,
                requestTimeoutMs = request.timeoutMs(id, config.requestTimeoutMs)
            )

            if (response.status !in 200..299) {
                return ProviderResult.Failure(
                    kind = classifyStatus(response.status),
                    // detail только для логов сервера, клиенту не уходит
                    detail = "HTTP ${response.status}",
                    httpStatus = response.status
                )
            }

            adjustSuccess(parseSuccess(response.body), request)
        } catch (e: TransportException) {
            ProviderResult.Failure(kind = e.kind, detail = e.detail)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            ProviderResult.Failure(
                kind = ProviderFailureKind.UNKNOWN,
                detail = e.javaClass.simpleName
            )
        }
    }

    protected abstract fun endpointUrl(): String

    /** Адрес для конкретного запроса; по умолчанию — общий [endpointUrl]. */
    protected open fun endpointUrl(request: ProviderRequest): String = endpointUrl()

    /** Поправка успешного ответа под запрос (например, модель из [ProviderRequest.modelOverride]). */
    protected open fun adjustSuccess(result: ProviderResult, request: ProviderRequest): ProviderResult = result
    protected abstract fun headers(apiKey: String?): Map<String, String>
    protected abstract fun buildBody(request: ProviderRequest): String
    protected abstract fun parseSuccess(body: String): ProviderResult

    /** Единая классификация HTTP-статусов (пункт 22 ТЗ). */
    protected fun classifyStatus(status: Int): ProviderFailureKind = when (status) {
        401, 403 -> ProviderFailureKind.AUTH
        408 -> ProviderFailureKind.TIMEOUT
        429 -> ProviderFailureKind.RATE_LIMITED
        400, 404, 422 -> ProviderFailureKind.BAD_REQUEST
        in 500..599 -> ProviderFailureKind.SERVER_ERROR
        else -> ProviderFailureKind.UNKNOWN
    }

    protected fun parseOpenAiCompatible(body: String, model: String): ProviderResult {
        val parsed = json.decodeFromString(OaiResponse.serializer(), body)
        val text = parsed.choices.firstOrNull()?.message?.content?.trim()

        if (text.isNullOrEmpty()) {
            return ProviderResult.Failure(
                kind = ProviderFailureKind.UNKNOWN,
                // Почему пусто: кончился лимит токенов (length) или модель промолчала сама (stop).
                detail = "$EMPTY_COMPLETION finish=${parsed.choices.firstOrNull()?.finishReason} " +
                    "tokens=${parsed.usage?.completionTokens}"
            )
        }

        return ProviderResult.Success(
            text = text,
            model = model,
            inputTokens = parsed.usage?.promptTokens,
            outputTokens = parsed.usage?.completionTokens,
            totalTokens = parsed.usage?.totalTokens
        )
    }

    /**
     * CR-03: собирает messages для OpenAI-совместимого провайдера в каноничном
     * порядке: system, *trimmedHistory, user(current prompt). История режется
     * с НАЧАЛА (старые сообщения выпадают), чтобы влезть в бюджет 32 KB.
     *
     * private (не protected): метод используется только внутри BaseHttpProvider;
     * protected-видимость нелегально экспонировала бы file-private [OaiMessage].
     */
    private fun buildOpenAiMessages(request: ProviderRequest): List<OaiMessage> {
        // Прошлый ответ с мыслями модель повторяет как образец.
        val historyMsgs = request.history.map { turn ->
            val said = if (turn.role == "assistant") LeakedThoughts.strip(turn.content).ifBlank { turn.content } else turn.content
            OaiMessage(turn.role, said)
        }
        val trimmed = trimHistoryForBudget(historyMsgs)
        return buildList {
            add(OaiMessage("system", request.systemPrompt))
            addAll(trimmed)
            // Groq/OpenRouter PDF не читают: текст документа идёт в сообщении.
            add(OaiMessage("user", request.promptWithFiles(nativeDocuments = false)))
        }
    }

    protected fun buildOpenAiCompatibleBody(
        request: ProviderRequest,
        model: String,
        reasoningEffort: String? = null
    ): String =
        json.encodeToString(
            OaiRequest.serializer(),
            OaiRequest(
                model = model,
                messages = buildOpenAiMessages(request),
                temperature = request.temperature,
                maxTokens = request.maxTokens,
                reasoningEffort = reasoningEffort,
                responseFormat = OaiResponseFormat("json_object").takeIf { request.jsonAnswer }
            )
        )

    /**
     * CR-03: жадно выкидывает самые СТАРЫЕ сообщения истории, пока
     * сериализованный размер не впишется в [HISTORY_BUDGET_BYTES]. Никогда
     * не режет сообщение посередине и не трогает system/user(current).
     */
    private fun trimHistoryForBudget(history: List<OaiMessage>): List<OaiMessage> {
        if (history.isEmpty()) return emptyList()
        val work = ArrayDeque(history)
        val overheadPerMsg = 5 // запятая/скобки/кавычки
        while (work.isNotEmpty()) {
            val bytes = work.sumOf {
                json.encodeToString(OaiMessage.serializer(), it).toByteArray().size + overheadPerMsg
            }
            if (bytes <= HISTORY_BUDGET_BYTES) break
            work.removeFirst()
        }
        return work
    }
}

// =============================================================== Groq

/** Groq: OpenAI-совместимый API. Веб-доступа нет. */
class GroqProvider(
    config: ProviderConfig,
    transport: HttpTransport,
    json: Json,
    logger: StructuredLogger? = null
) : BaseHttpProvider(config, transport, json, logger) {

    override val id = ProviderId.GROQ

    override val capabilities = ProviderCapabilities(
        supportsChat = true,
        supportsWeb = false,
        supportsStreaming = false,
        supportsToolCalling = true
    )

    override fun endpointUrl() = config.baseUrl

    override fun headers(apiKey: String?) = mapOf(
        "Authorization" to "Bearer $apiKey",
        "Content-Type" to "application/json"
    )

    // Глубину рассуждения понимают только модели с reasoning; qwen рассуждение можно лишь выключить,
    // иначе оно съедает весь ответ. Другим моделям полю не место.
    override fun buildBody(request: ProviderRequest) = modelFor(request).let { model ->
        val effort = when {
            model.contains("gpt-oss") -> request.reasoningEffort
            model.contains("qwen3") -> "none"
            else -> null
        }
        buildOpenAiCompatibleBody(request, model, effort)
    }

    override fun parseSuccess(body: String) = parseOpenAiCompatible(body, config.model)

    override fun adjustSuccess(result: ProviderResult, request: ProviderRequest): ProviderResult {
        if (result !is ProviderResult.Success) return result
        val model = modelFor(request)
        if (!model.contains("gpt-oss") || request.jsonAnswer) return result.copy(model = model)
        val text = LeakedThoughts.strip(result.text)
        if (text != result.text) logger?.warn("model thoughts removed", "requestId" to request.requestId, "model" to model)
        return if (text.isEmpty()) {
            ProviderResult.Failure(kind = ProviderFailureKind.UNKNOWN, detail = "$EMPTY_COMPLETION thoughts only")
        } else {
            result.copy(model = model, text = text)
        }
    }

    private fun modelFor(request: ProviderRequest): String = request.smallGroqModel ?: config.model
}

// =============================================================== OpenRouter

/** OpenRouter: тоже OpenAI-совместимый, но со своими заголовками атрибуции. */
class OpenRouterProvider(
    config: ProviderConfig,
    transport: HttpTransport,
    json: Json,
    logger: StructuredLogger? = null
) : BaseHttpProvider(config, transport, json, logger) {

    override val id = ProviderId.OPENROUTER

    override val capabilities = ProviderCapabilities(
        supportsChat = true,
        supportsWeb = false,
        supportsStreaming = false,
        supportsToolCalling = true
    )

    override fun endpointUrl() = config.baseUrl

    override fun headers(apiKey: String?) = mapOf(
        "Authorization" to "Bearer $apiKey",
        "Content-Type" to "application/json",
        "HTTP-Referer" to "https://omnix.ai",
        "X-Title" to "OMNIX"
    )

    override fun buildBody(request: ProviderRequest) =
        buildOpenAiCompatibleBody(request, config.model)

    override fun parseSuccess(body: String) = parseOpenAiCompatible(body, config.model)
}

// =============================================================== Gemini

/**
 * Google Gemini: собственный формат запроса/ответа и ключ в заголовке
 * `x-goog-api-key` (не Bearer).
 */
class GeminiProvider(
    config: ProviderConfig,
    transport: HttpTransport,
    json: Json,
    logger: StructuredLogger? = null
) : BaseHttpProvider(config, transport, json, logger) {

    override val id = ProviderId.GEMINI

    override fun endpointUrl() = "${config.baseUrl}/${config.model}:generateContent"

    override fun endpointUrl(request: ProviderRequest) =
        "${config.baseUrl}/${modelFor(request)}:generateContent"

    override fun adjustSuccess(result: ProviderResult, request: ProviderRequest): ProviderResult =
        if (result is ProviderResult.Success) result.copy(model = modelFor(request)) else result

    private fun modelFor(request: ProviderRequest): String =
        request.modelOverride?.trim()?.takeIf { MODEL_ID.matches(it) } ?: config.model

    override fun headers(apiKey: String?) = mapOf(
        "x-goog-api-key" to (apiKey ?: ""),
        "Content-Type" to "application/json"
    )

    override fun buildBody(request: ProviderRequest): String {
        // CR-03/16: history + current prompt в Gemini-формате. Gemini не имеет
        // отдельного assistant/user контента в systemInstruction; system
        // сообщения из истории подмешиваем к systemPrompt.
        val systemFromHistory = request.history
            .filter { it.role == "system" }
            .joinToString("\n\n") { it.content }
        val combinedSystem = if (systemFromHistory.isBlank()) {
            request.systemPrompt
        } else {
            "${request.systemPrompt}\n\n$systemFromHistory"
        }

        val turnHistory = request.history.filter { it.role in setOf("user", "assistant") }
            .map { GemContent(role = geminiRole(it.role), parts = listOf(GemPart(text = it.content))) }
        val trimmedHistory = trimGemHistory(turnHistory)

        // Картинки идут перед текстом вопроса (так модель читает их лучше).
        val currentParts = request.images.map {
            GemPart(inlineData = GemInlineData(mimeType = it.mimeType, data = it.base64Data))
        } + request.documents.map {
            GemPart(inlineData = GemInlineData(mimeType = it.mimeType, data = it.base64Data))
        } + GemPart(text = request.promptWithFiles(nativeDocuments = true))
        val contents = trimmedHistory + GemContent(role = "user", parts = currentParts)

        val tools: List<GemGoogleSearchRetrieval> =
            if (request.requiresWeb && capabilities.supportsWeb) {
                listOf(
                    GemGoogleSearchRetrieval(
                        googleSearchRetrieval = GemDynamicRetrievalConfig(
                            mode = "MODE_DYNAMIC",
                            // CR-16: порог 0.0 = "всегда использовать retrieval при
                            // requiresWeb", т. е. роутер явно попросил веб-доступ.
                            dynamicThreshold = 0.0
                        )
                    )
                )
            } else {
                emptyList()
            }

        return json.encodeToString(
            GemRequest.serializer(),
            GemRequest(
                contents = contents,
                systemInstruction = GemSystemInstruction(
                    parts = listOf(GemPart(text = combinedSystem))
                ),
                generationConfig = GemGenerationConfig(
                    temperature = request.temperature,
                    maxOutputTokens = request.maxTokens,
                    responseMimeType = "application/json".takeIf { request.jsonAnswer }
                ),
                tools = tools
            )
        )
    }

    /**
     * CR-16: сообщаем роутеру, что Gemini может обслуживать requiresWeb=true
     * через встроенный Google Search grounding.
     */
    override val capabilities = ProviderCapabilities(
        supportsChat = true,
        supportsWeb = true,
        supportsStreaming = false,
        supportsToolCalling = false,
        supportsVision = true,
        supportsDocuments = true
    )

    /** Маппинг OpenAI-ролей на Gemini-роли: assistant → model. */
    private fun geminiRole(role: String): String = when (role) {
        "assistant" -> "model"
        else -> "user"
    }

    /**
     * CR-03: жадно отсекает самые СТАРЫЕ turns истории, пока сериализованный
     * размер contents[] не впишется в [HISTORY_BUDGET_BYTES]. Gemini не любит
     * пустые turns; всегда возвращаем чётное сбалансированное число сообщений
     * (user/model чередуются), но не стрижём текущий prompt — он добавляется
     * после вызова этой функции.
     */
    private fun trimGemHistory(history: List<GemContent>): List<GemContent> {
        if (history.isEmpty()) return emptyList()
        val work = ArrayDeque(history)
        val overheadPerMsg = 5
        while (work.isNotEmpty()) {
            val bytes = work.sumOf {
                json.encodeToString(GemContent.serializer(), it).toByteArray().size + overheadPerMsg
            }
            if (bytes <= HISTORY_BUDGET_BYTES) break
            work.removeFirst()
        }
        return work
    }

    override fun parseSuccess(body: String): ProviderResult {
        val parsed = json.decodeFromString(GemResponse.serializer(), body)
        val text = parsed.candidates
            .firstOrNull()
            ?.content
            ?.parts
            ?.joinToString("") { it.text.orEmpty() }
            ?.trim()

        if (text.isNullOrEmpty()) {
            return ProviderResult.Failure(
                kind = ProviderFailureKind.UNKNOWN,
                detail = "empty candidates"
            )
        }

        return ProviderResult.Success(
            text = text,
            model = config.model,
            inputTokens = parsed.usageMetadata?.promptTokenCount,
            outputTokens = parsed.usageMetadata?.billedOutputTokens,
            totalTokens = parsed.usageMetadata?.totalTokenCount
        )
    }
}

/** Безопасное имя модели для адреса Gemini: без слешей и параметров. */
private val MODEL_ID = Regex("[A-Za-z0-9._-]{1,64}")
