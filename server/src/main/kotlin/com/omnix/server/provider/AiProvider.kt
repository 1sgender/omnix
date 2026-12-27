package com.omnix.server.provider

/** Идентификатор провайдера. Значение попадает только в логи/usage, не клиенту. */
enum class ProviderId { GROQ, GEMINI, OPENROUTER, ANTHROPIC }

/**
 * Оценочная стоимость вызова (опциональная).
 *
 * AR-02: значения приходят из конфигурации, а не выдуманы из головы.
 * Если стоимость провайдера неизвестна — все поля null, политика отбора
 * трактует это как «любая цена» и не использует в ranking.
 */
data class CostEstimate(
    /** USD за 1K input tokens, если известен. */
    val usdPer1kInput: Double? = null,
    /** USD за 1K output tokens, если известен. */
    val usdPer1kOutput: Double? = null
) {
    fun estimatedFor(inputTokens: Long, outputTokens: Long): Double? {
        val i = usdPer1kInput ?: return null
        val o = usdPer1kOutput ?: return null
        return i * inputTokens / 1000.0 + o * outputTokens / 1000.0
    }
}

/**
 * Профиль возможностей провайдера (AR-02, п.16 ТЗ).
 *
 * Ранее это был `ProviderCapabilities` с 4 булевыми флагами. Расширен до
 * профиля, в котором помимо supported-флагов присутствуют опциональные
 * метаданные о latency и стоимости. Политика выбора [ProviderSelectionPolicy]
 * НЕ жёстко захардкожена в провайдера и может принимать решения на основании
 * этого профиля.
 *
 * Правила:
 *  - [supportsStreaming] отражает реальную возможность провайдера стримить.
 *  - [p95LatencyMs] — ОЦЕНКА, только для ranking; если нет измерений — null.
 *  - [cost] — оценка из конфигурации; null означает «неизвестно».
 *  - булевы флаги соответствуют сегодняшней реальности провайдеров.
 */
data class CapabilityProfile(
    val supportsChat: Boolean = true,
    /** Есть ли у провайдера доступ к актуальным данным из сети. */
    val supportsWeb: Boolean = false,
    val supportsStreaming: Boolean = false,
    val supportsToolCalling: Boolean = false,
    /** Понимает ли модель картинки во входящем сообщении (Gemini, Claude). */
    val supportsVision: Boolean = false,
    /** Читает ли модель PDF целиком (Gemini inlineData, Claude document block). */
    val supportsDocuments: Boolean = false,
    /** P95 end-to-end latency в миллисекундах по последним измерениям, если известна. */
    val p95LatencyMs: Int? = null,
    /** Оценка стоимости (может отсутствовать для провайдеров без известной цены). */
    val cost: CostEstimate? = null,
    /** Идентификаторы моделей, которые провайдер может обслуживать. Пустой набор = любая. */
    val supportedModels: Set<String> = emptySet()
)

/**
 * Backwards-compatibility alias — на время миграции оставляем typealias,
 * чтобы существующие тесты и провайдеры не сломались при переименовании.
 */
@Deprecated("Renamed to CapabilityProfile (AR-02)", ReplaceWith("CapabilityProfile"))
typealias ProviderCapabilities = CapabilityProfile

/**
 * Один обмен сообщениями в истории диалога (CR-03).
 *
 * Роли унифицированы с OpenAI-совместимыми провайдерами (`system`, `user`,
 * `assistant`). Gemini и другие провайдеры делают маппинг у себя.
 */
data class ProviderMessage(
    val role: String,
    val content: String
)

/** Картинка к текущему сообщению: mime уже проверен, data — base64 без префикса. */
data class ProviderImage(
    val mimeType: String,
    val base64Data: String
)

/** Текст приложенного файла (уже извлечён клиентом). */
data class ProviderAttachment(
    val name: String,
    val text: String,
    val kind: String? = null
)

/** PDF целиком; [fallbackText] — его текст для моделей без чтения документов. */
data class ProviderDocument(
    val mimeType: String,
    val base64Data: String,
    val name: String,
    val fallbackText: String
)

/**
 * Текст текущего сообщения вместе с файлами: сначала содержимое файлов,
 * затем вопрос. [nativeDocuments] — PDF уходит модели целиком, его текст не
 * дублируем, только упоминаем.
 */
fun ProviderRequest.promptWithFiles(nativeDocuments: Boolean): String {
    if (attachments.isEmpty() && documents.isEmpty()) return prompt
    return buildString {
        for (a in attachments) {
            append(if (a.kind == "audio") "Audio transcript of «" else "File «")
            append(a.name).append("»:\n<<<\n").append(a.text).append("\n>>>\n\n")
        }
        for (d in documents) {
            if (nativeDocuments) {
                append("Attached PDF document «").append(d.name).append("».\n\n")
            } else if (d.fallbackText.isNotBlank()) {
                append("File «").append(d.name).append("» (text extracted from PDF):\n<<<\n")
                append(d.fallbackText).append("\n>>>\n\n")
            }
        }
        // 23.12: «Как тебе?» с документом модель приняла за «как дела?» и ответила «Отлично!».
        append(FILE_QUESTION_NOTE).append(prompt)
    }
}

/** Связывает короткую реплику с файлом выше. */
internal const val FILE_QUESTION_NOTE =
    "The user attached the file above and writes about it. If the message is short or vague (\"how is it?\", " +
        "\"what do you think?\", «как тебе?», «что скажешь?»), it asks for your opinion of the file: say what it is, " +
        "what works and what to improve, based on its content. Answer in the language of the message " +
        "(Russian typed in Latin letters is Russian).\nMessage: "

/** Нормализованный запрос к провайдеру. */
data class ProviderRequest(
    val requestId: String,
    val prompt: String,
    val systemPrompt: String,
    /**
     * CR-03: История диалога (от старых к новым), БЕЗ текущего пользовательского
     * запроса ([prompt]) и БЕЗ системного промпта ([systemPrompt]). Провайдер
     * сам конструирует messages = [system, *history, {user, prompt}].
     *
     * Бюджет 32 KB на всё тело HTTP (см. ValidationConfig.maxBodyBytes) уже
     * ограничивает общий размер на входе в роутер; дополнительно провайдеры
     * режут историю при сериализации, чтобы не превысить лимит upstream.
     */
    val history: List<ProviderMessage> = emptyList(),
    /**
     * CR-16: требуются ли актуальные данные из сети (Google Search grounding
     * и т. п.). Провайдеры, поддерживающие web, используют этот флаг для
     * включения retrieval-инструмента.
     */
    val requiresWeb: Boolean = false,
    /** Картинки к текущему сообщению ([prompt]); только для провайдеров с vision. */
    val images: List<ProviderImage> = emptyList(),
    /** Тексты приложенных файлов к текущему сообщению. */
    val attachments: List<ProviderAttachment> = emptyList(),
    /** PDF к текущему сообщению. */
    val documents: List<ProviderDocument> = emptyList(),
    val maxTokens: Int,
    val temperature: Double,
    /**
     * Глубина рассуждения для моделей с reasoning (gpt-oss на Groq): "low" — переводчик,
     * где важна скорость. null — по умолчанию модели. Остальные провайдеры поле игнорируют.
     */
    val reasoningEffort: String? = null,
    /**
     * CR-06: wall-clock deadline (epoch ms) до которого должен завершиться
     * ВЕСЬ orchestration (включая retries/fallbacks). Если null — менеджер
     * полагается только на per-provider requestTimeoutMs.
     */
    val deadlineEpochMs: Long? = null,
    /**
     * Другая модель того же провайдера для этого запроса (бесплатный тариф — Gemini
     * Flash-Lite). Поддерживают провайдеры, у которых модель — часть адреса (Gemini);
     * остальные поле игнорируют.
     */
    val modelOverride: String? = null,
    /**
     * Быстрая модель Gemini: когда он запасной или его основная модель не ответила.
     * 23.12 gemini-3.8-flash молчал дольше 40 с, а Flash-Lite отвечал за 1–4 с. null — не подменять.
     */
    val quickModel: String? = null,
    /**
     * Маленькая модель Groq вместо основной: проверка команд телефона. Отвечает за 0,3 с, и у неё
     * свой суточный лимит, поэтому её сбои не трогают ни ключи, ни здоровье основной модели.
     */
    val smallGroqModel: String? = null,
    /** Модель Claude для этого запроса (простой вопрос платного тарифа — Haiku); null — сильная модель. */
    val claudeModel: String? = null,
    /**
     * Сколько ждать Claude: сильная модель думает перед ответом и за обычный таймаут не успевает.
     * null — таймаут из настроек.
     */
    val claudeTimeoutMs: Long? = null,
    /** Ответ читает программа: модель обязана вернуть JSON, а не рассуждение словами. */
    val jsonAnswer: Boolean = false
) {
    /** Провайдер [id] ответит на этот запрос не основной моделью, а маленькой. */
    fun usesSmallModel(id: ProviderId): Boolean = id == ProviderId.GROQ && smallGroqModel != null

    /** Таймаут одной попытки у провайдера [id]: из настроек, а для сильной модели — не меньше нужного ей. */
    fun timeoutMs(id: ProviderId, configured: Long): Long =
        if (id == ProviderId.ANTHROPIC && claudeTimeoutMs != null) maxOf(configured, claudeTimeoutMs) else configured
}

/** Начало detail, когда модель ответила успешно, но без текста (у gpt-oss на Groq бывает само собой). */
internal const val EMPTY_COMPLETION = "empty completion"

/** Классификация сбоя — определяет, можно ли ретраить и делать ли fallback. */
enum class ProviderFailureKind {
    /** Таймаут запроса. Transient → retry/fallback разрешены. */
    TIMEOUT,

    /** Сеть/соединение. Transient. */
    CONNECTION,

    /** HTTP 5xx. Transient. */
    SERVER_ERROR,

    /** HTTP 429. Transient, но ретраить этого же провайдера бессмысленно. */
    RATE_LIMITED,

    /**
     * Неверный/просроченный ключ, нет доступа (401/403).
     * PERMANENT: ретраить на каждый пользовательский запрос запрещено
     * (пункт 12 и 23 ТЗ) — провайдер выводится из ротации.
     */
    AUTH,

    /** Некорректный запрос/модель (400/404/422). PERMANENT для этого запроса. */
    BAD_REQUEST,

    /** Провайдер выключен или не сконфигурирован (нет ключа). PERMANENT. */
    NOT_CONFIGURED,

    /** Прочее. Считаем непереходящим, чтобы не зацикливаться. */
    UNKNOWN;

    /** Можно ли повторить попытку у ТОГО ЖЕ провайдера. */
    val isRetryable: Boolean
        get() = this == TIMEOUT || this == CONNECTION || this == SERVER_ERROR

    /**
     * Является ли сбой постоянным (провайдер надолго выводится из ротации).
     * Для RATE_LIMITED — временная деградация, но не «поломка конфигурации».
     */
    val isPermanent: Boolean
        get() = this == AUTH || this == NOT_CONFIGURED
}

/** Результат обращения к провайдеру. */
sealed class ProviderResult {

    data class Success(
        val text: String,
        val model: String,
        val inputTokens: Long? = null,
        val outputTokens: Long? = null,
        val totalTokens: Long? = null
    ) : ProviderResult()

    /**
     * @param detail техническая деталь ТОЛЬКО для логов. Клиенту не уходит.
     */
    data class Failure(
        val kind: ProviderFailureKind,
        val detail: String,
        val httpStatus: Int? = null
    ) : ProviderResult()
}

/**
 * Контракт провайдера (пункт 10 ТЗ).
 *
 * Каждая реализация отвечает ТОЛЬКО за общение со своим API.
 * Никакой orchestration-логики (выбор, fallback, health) внутри быть не должно.
 */
interface AiProvider {

    val id: ProviderId

    val capabilities: ProviderCapabilities

    /** Сконфигурирован ли провайдер (есть ключ и он включён). */
    fun isConfigured(): Boolean

    suspend fun execute(request: ProviderRequest): ProviderResult
}
