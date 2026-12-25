package com.omnix.server.provider

import com.omnix.server.config.ProviderConfig
import com.omnix.server.observability.StructuredLogger
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// =============================================================== DTO (Anthropic Messages API)

/**
 * `content` — строка (обычная реплика) или массив блоков (текст + картинки);
 * Messages API принимает оба вида.
 */
@Serializable
private data class AnthropicMessage(
    @SerialName("role") val role: String,
    @SerialName("content") val content: JsonElement
)

@Serializable
private data class AnthropicThinking(
    @SerialName("type") val type: String
)

@Serializable
private data class AnthropicOutput(
    @SerialName("effort") val effort: String
)

@Serializable
private data class AnthropicRequest(
    @SerialName("model") val model: String,
    @SerialName("max_tokens") val maxTokens: Int,
    @SerialName("system") val system: String,
    @SerialName("messages") val messages: List<AnthropicMessage>,
    @SerialName("thinking") val thinking: AnthropicThinking? = null,
    @SerialName("output_config") val output: AnthropicOutput? = null
)

/**
 * Размышления перед ответом: для чата без инструментов дешевле и быстрее без них, а цена ответа
 * предсказуема. Выключаются у каждой модели по-своему, чужое значение — ошибка 400.
 */
private enum class ClaudeThinking {
    /** Haiku 5.5: `disabled`. */
    DISABLED,

    /** Sonnet 5.5 `disabled` не принимает, только `between_tools`. */
    BETWEEN_TOOLS,

    /** Haiku 4.5 и старше не думают, пока не попросят, и не знают `effort`. */
    NONE,

    /** Sonnet 5.6, Opus 5.5 и новее думают всегда: просим думать меньше и оставляем на это место. */
    ALWAYS;

    companion object {
        fun of(model: String): ClaudeThinking = when {
            "haiku-4" in model -> NONE
            "haiku" in model -> DISABLED
            "sonnet-5-5" in model -> BETWEEN_TOOLS
            else -> ALWAYS
        }
    }
}

@Serializable
private data class AnthropicContentBlock(
    @SerialName("type") val type: String,
    @SerialName("text") val text: String? = null
)

@Serializable
private data class AnthropicUsage(
    @SerialName("input_tokens") val inputTokens: Long? = null,
    @SerialName("output_tokens") val outputTokens: Long? = null
)

@Serializable
private data class AnthropicResponse(
    @SerialName("content") val content: List<AnthropicContentBlock> = emptyList(),
    @SerialName("usage") val usage: AnthropicUsage? = null,
    @SerialName("stop_reason") val stopReason: String? = null
)

// =============================================================== Anthropic (Claude)

/**
 * Claude (Anthropic Messages API) — модель платных тарифов: Sonnet за кнопкой Pro
 * ([ProviderConfig.model]), Haiku для обычных вопросов ([ProviderRequest.claudeModel]).
 *
 * Бесплатному тарифу роутер его не даёт (см. [ProviderRequirements.allowedProviders]).
 * Ключ идёт в заголовке `x-api-key`, версия API фиксируется `anthropic-version`.
 *
 * Параметры семплирования (`temperature` и т. п.) намеренно НЕ отправляются:
 * новые модели Claude отвергают их значения, поведением управляет промпт.
 */
class AnthropicProvider(
    config: ProviderConfig,
    transport: HttpTransport,
    json: Json,
    logger: StructuredLogger? = null
) : BaseHttpProvider(config, transport, json, logger) {

    override val id = ProviderId.ANTHROPIC

    override val capabilities = CapabilityProfile(
        supportsChat = true,
        supportsWeb = false,
        supportsStreaming = false,
        supportsToolCalling = false,
        supportsVision = true,
        supportsDocuments = true
    )

    override fun endpointUrl() = config.baseUrl

    override fun headers(apiKey: String?) = mapOf(
        "x-api-key" to (apiKey ?: ""),
        "anthropic-version" to API_VERSION,
        "Content-Type" to "application/json"
    )

    override fun buildBody(request: ProviderRequest): String {
        val systemFromHistory = request.history
            .filter { it.role == "system" }
            .joinToString("\n\n") { it.content }
        val system = if (systemFromHistory.isBlank()) {
            request.systemPrompt
        } else {
            "${request.systemPrompt}\n\n$systemFromHistory"
        }

        val turns = request.history
            .filter { it.role == "user" || it.role == "assistant" }
            .map { AnthropicMessage(it.role, JsonPrimitive(it.content)) }
        val messages = normalize(trimHistory(turns) + AnthropicMessage("user", currentContent(request)))

        val model = modelFor(request)
        val thinking = ClaudeThinking.of(model)
        return json.encodeToString(
            AnthropicRequest.serializer(),
            AnthropicRequest(
                model = model,
                maxTokens = request.maxTokens + if (thinking == ClaudeThinking.ALWAYS) THINKING_RESERVE_TOKENS else 0,
                system = system,
                messages = messages,
                thinking = when (thinking) {
                    ClaudeThinking.DISABLED -> AnthropicThinking("disabled")
                    ClaudeThinking.BETWEEN_TOOLS -> AnthropicThinking("between_tools")
                    ClaudeThinking.NONE, ClaudeThinking.ALWAYS -> null
                },
                output = AnthropicOutput("low").takeIf { thinking == ClaudeThinking.ALWAYS }
            )
        )
    }

    private fun modelFor(request: ProviderRequest): String = request.claudeModel ?: config.model

    override fun adjustSuccess(result: ProviderResult, request: ProviderRequest): ProviderResult =
        if (result is ProviderResult.Success) result.copy(model = modelFor(request)) else result

    override fun parseSuccess(body: String): ProviderResult {
        val parsed = json.decodeFromString(AnthropicResponse.serializer(), body)
        val text = parsed.content
            .filter { it.type == "text" }
            .joinToString("") { it.text.orEmpty() }
            .trim()

        // Отказ приходит со статусом 200, иногда с началом ответа: пусть ответит запасная модель.
        if (text.isEmpty() || parsed.stopReason == STOP_REFUSAL) {
            return ProviderResult.Failure(
                kind = ProviderFailureKind.UNKNOWN,
                detail = "no answer (stop_reason=${parsed.stopReason ?: "-"})"
            )
        }

        val input = parsed.usage?.inputTokens
        val output = parsed.usage?.outputTokens
        return ProviderResult.Success(
            text = text,
            model = config.model,
            inputTokens = input,
            outputTokens = output,
            totalTokens = if (input != null && output != null) input + output else null
        )
    }

    /** Текущее сообщение: чистый текст или блоки (картинки, затем вопрос). */
    private fun currentContent(request: ProviderRequest): JsonElement {
        val text = request.promptWithFiles(nativeDocuments = true)
        if (request.images.isEmpty() && request.documents.isEmpty()) return JsonPrimitive(text)
        return JsonArray(
            request.images.map { image ->
                buildJsonObject {
                    put("type", "image")
                    put("source", buildJsonObject {
                        put("type", "base64")
                        put("media_type", image.mimeType)
                        put("data", image.base64Data)
                    })
                }
            } + request.documents.map { doc ->
                buildJsonObject {
                    put("type", "document")
                    put("source", buildJsonObject {
                        put("type", "base64")
                        put("media_type", doc.mimeType)
                        put("data", doc.base64Data)
                    })
                }
            } + buildJsonObject {
                put("type", "text")
                put("text", text)
            }
        )
    }

    /** Блоки сообщения как массив: строка превращается в один text-блок. */
    private fun blocks(content: JsonElement): List<JsonElement> = when (content) {
        is JsonArray -> content.toList()
        is JsonPrimitive -> listOf(
            buildJsonObject {
                put("type", "text")
                put("text", content.content)
            }
        )
        else -> emptyList()
    }

    private fun mergeContent(a: JsonElement, b: JsonElement): JsonElement =
        if (a is JsonPrimitive && b is JsonPrimitive) {
            JsonPrimitive(a.content + "\n\n" + b.content)
        } else {
            JsonArray(blocks(a) + blocks(b))
        }

    /** Отбрасывает самые старые реплики, пока история не уложится в бюджет. */
    private fun trimHistory(history: List<AnthropicMessage>): List<AnthropicMessage> {
        if (history.isEmpty()) return emptyList()
        val work = ArrayDeque(history)
        val overheadPerMsg = 5
        while (work.isNotEmpty()) {
            val bytes = work.sumOf {
                json.encodeToString(AnthropicMessage.serializer(), it).toByteArray().size + overheadPerMsg
            }
            if (bytes <= HISTORY_BUDGET_BYTES) break
            work.removeFirst()
        }
        return work
    }

    /**
     * Messages API требует, чтобы диалог начинался с user; подряд идущие
     * реплики одной роли склеиваются.
     */
    private fun normalize(turns: List<AnthropicMessage>): List<AnthropicMessage> {
        val result = ArrayList<AnthropicMessage>(turns.size)
        for (turn in turns) {
            if (result.isEmpty() && turn.role != "user") continue
            val last = result.lastOrNull()
            if (last != null && last.role == turn.role) {
                result[result.lastIndex] = last.copy(content = mergeContent(last.content, turn.content))
            } else {
                result += turn
            }
        }
        return result
    }

    companion object {
        const val API_VERSION = "2023-06-01"
        private const val STOP_REFUSAL = "refusal"

        /** Место под размышления модели, которая думает всегда: они входят в max_tokens. */
        private const val THINKING_RESERVE_TOKENS = 2_000
    }
}
