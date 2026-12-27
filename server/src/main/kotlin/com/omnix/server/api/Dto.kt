package com.omnix.server.api

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Публичный контракт OMNIX API v1.
 *
 * Контракт НЕ привязан к конкретному AI-провайдеру: клиент не знает и не может
 * выбрать, кто выполнит запрос. Выбор провайдера — исключительно server-side.
 */

/** Источник запроса (зеркалит Android `RequestSource`). */
/**
 * Откуда запрос. TRANSLATE — переводчик: модель получает роль переводчика вместо роли
 * ассистента (иначе она отвечала на переведённую фразу и пересказывала её, 17.12).
 * COMMAND — телефон разобрал команду сам и спрашивает, правильно ли он понял человека (24.12).
 * MEMORY — «забудь …»: телефон спрашивает, какие слова накрывает просьба, и прячет их у себя.
 */
enum class ApiRequestSource { VOICE, CHAT, TRANSLATE, COMMAND, MEMORY }

/** Служебный запрос телефона: ответ читает приложение, а не человек. */
val ApiRequestSource.isService: Boolean get() = this == ApiRequestSource.COMMAND || this == ApiRequestSource.MEMORY

/** Уровень приватности (зеркалит Android `PrivacyLevel`). */
enum class ApiPrivacyLevel { UNKNOWN, NORMAL, PRIVATE, SENSITIVE }

/** Как был выполнен запрос (зеркалит Android `ExecutionType`). */
enum class ApiExecutionType { CLOUD_AI }

/**
 * Одно сообщение диалога (CR-03).
 *
 * `role` использует OpenAI-совместимые строки: `user` / `assistant` / `system`.
 * Пустая история (`emptyList()`) эквивалентна поведению до CR-03.
 */
@Serializable
data class MessageDto(
    @SerialName("role") val role: String,
    @SerialName("content") val content: String
)

/**
 * Картинка к сообщению: уже сжатая клиентом (JPEG/PNG/WebP), в base64 без
 * префикса `data:`. Тип и размер проверяет [ImageValidator].
 */
@Serializable
data class ImageDto(
    @SerialName("mimeType") val mimeType: String,
    @SerialName("data") val data: String
)

/**
 * Текст приложенного файла (docx, xlsx, pptx, текст, расшифровка аудио),
 * уже извлечённый клиентом. `kind` — подсказка для подписи (`audio`, `xlsx`…).
 */
@Serializable
data class AttachmentDto(
    @SerialName("name") val name: String,
    @SerialName("text") val text: String,
    @SerialName("kind") val kind: String? = null
)

/**
 * PDF целиком для моделей, которые читают документы (Gemini, Claude).
 * [fallbackText] — его текст для остальных; пустой (скан) — только модели с
 * поддержкой документов.
 */
@Serializable
data class DocumentDto(
    @SerialName("mimeType") val mimeType: String,
    @SerialName("data") val data: String,
    @SerialName("name") val name: String,
    @SerialName("fallbackText") val fallbackText: String = ""
)

/**
 * Запрос на выполнение.
 *
 * Намеренно НЕТ поля `provider`: клиент не имеет права выбирать провайдера
 * (пункт 29 ТЗ). Любое такое поле было бы проигнорировано.
 */
@Serializable
data class AiExecutionRequest(
    @SerialName("text") val text: String,

    @SerialName("source") val source: ApiRequestSource = ApiRequestSource.CHAT,

    @SerialName("privacyLevel") val privacyLevel: ApiPrivacyLevel = ApiPrivacyLevel.UNKNOWN,

    /**
     * P2-cleanup (Этап 5): серверная инфраструктура requiresWeb уже
     * подключена (ProviderManager.capabilities.supportsWeb +
     * google_search_retrieval у Gemini). Android-клиент ОТПРАВЛЯЕТ поле
     * в DTO, но UI-кнопки «искать в вебе» пока нет (v1) — фактически
     * всегда false. Оставляем поле в контракте как forward-compatible:
     * при появлении кнопки отправки контекста из UI его достаточно
     * просто выставить в true без нового контракта.
     */
    @SerialName("requiresWeb") val requiresWeb: Boolean = false,

    /** Per-request user consent. It never overrides UNKNOWN or classifier failure. */
    @SerialName("cloudExplicitlyAllowed") val cloudExplicitlyAllowed: Boolean = false,

    /**
     * Клиентский correlation id. Если не передан — сервер сгенерирует свой.
     * Позволяет сопоставить логи Android и сервера.
     */
    @SerialName("requestId") val requestId: String? = null,

    /**
     * Дополнительный контекст ассистента от клиента (Tool Discovery, персона).
     *
     * Зачем это нужно: Android-агент подмешивает описания доступных на КОНКРЕТНОМ
     * устройстве инструментов, чтобы модель могла вернуть tool_calls. Сервер
     * физически не знает набор инструментов данного телефона, поэтому контекст
     * приходит от клиента.
     *
     * Ограничения безопасности:
     *  - это НЕ выбор провайдера и НЕ выбор модели (они остаются server-side);
     *  - длина валидируется наравне с [text];
     *  - сервер добавляет свой базовый system prompt поверх, а не заменяет его.
     */
    @SerialName("systemContext") val systemContext: String? = null,

    /**
     * История диалога (CR-03). Последние сообщения пользователя и ассистента,
     * которые проксируются в провайдера как messages, а не как одиночный prompt.
     *
     * Порядок: от старых к новым. Текущий пользовательский запрос ([text])
     * добавляется последним и НЕ должен дублироваться в history.
     *
     * При `history == emptyList()` поведение идентично прежнему.
     */
    @SerialName("history") val history: List<MessageDto> = emptyList(),

    /**
     * Тест моделей админом: GROQ / GEMINI / OPENROUTER — только этот провайдер,
     * без fallback. Сервер учитывает поле лишь для аккаунтов из
     * ADMIN_ACCOUNT_IDS ([com.omnix.server.admin.AdminModelAccess]); для всех
     * остальных модель по-прежнему выбирает сервер, а поле игнорируется.
     */
    @SerialName("adminProvider") val adminProvider: String? = null,

    /**
     * Уровень ответа: "flash" (быстрый, по умолчанию) или "pro" (сильная модель).
     * Это пожелание клиента, а не право: Pro доступен только по тарифу и
     * внутри месячного бюджета, иначе сервер вернёт QUOTA_EXCEEDED или
     * ответит уровнем Flash. Фактический уровень приходит в [AiExecutionResponse.tier].
     * Неизвестное значение трактуется как "flash".
     */
    @SerialName("tier") val tier: String? = null,

    /**
     * Картинки к текущему сообщению (фото из галереи/камеры). Только для
     * провайдеров с vision (Gemini, Claude); остальные из отбора исключаются.
     * Пустой список = прежнее поведение.
     */
    @SerialName("images") val images: List<ImageDto> = emptyList(),

    /** Тексты приложенных файлов; у них свой лимит, отдельный от [text]. */
    @SerialName("attachments") val attachments: List<AttachmentDto> = emptyList(),

    /** PDF для нативного чтения моделью. */
    @SerialName("documents") val documents: List<DocumentDto> = emptyList()
) {
    companion object {
        // P2-cleanup (Этап 5): компактный memory-контекст (AR-04) был полуготовым
        // контрактом, который ни Android-клиент ни server-side memory system
        // никогда не заполняли. Поле и валидация удалены; при появлении
        // реального источника фактов (Room memory) — вернуть отдельным PR
        // вместе с клиентской отправкой.
    }
}

/**
 * Успешный ответ.
 *
 * Какой провайдер отработал — server-side telemetry (пункт 3 ТЗ): обычному
 * клиенту `provider`/`model` не отдаются (null и опускаются). Исключение —
 * админ, тестирующий модели (решение владельца 2026-10-21): ему они нужны,
 * чтобы сравнивать ответы.
 */
@Serializable
data class AiExecutionResponse(
    @SerialName("success") val success: Boolean = true,
    @SerialName("text") val text: String,
    @SerialName("executionType") val executionType: ApiExecutionType = ApiExecutionType.CLOUD_AI,
    @SerialName("requestId") val requestId: String,
    /** Только для админа (тест моделей): какой провайдер и модель ответили. */
    @SerialName("provider") val provider: String? = null,
    @SerialName("model") val model: String? = null,
    /** Фактический уровень ответа: "pro" — ответила сильная модель, иначе "flash". */
    @SerialName("tier") val tier: String = "flash",
    /** Остаток порции после этого ответа; null — у клиента нет бюджета. */
    @SerialName("aiLeft") val aiLeft: AiLeftDto? = null
)

/** Одна фраза для распознавания: WAV PCM 16 кГц моно или Opus в Ogg, в base64. */
@Serializable
data class SttRequest(
    @SerialName("audio") val audioBase64: String,
    /** Подсказка языка (код ISO); null — Whisper определяет язык сам. */
    @SerialName("languageHint") val languageHint: String? = null,
    @SerialName("requestId") val requestId: String? = null,
    /** Необязательная подсказка словаря для Whisper (слово вызова, названия функций); старые клиенты не шлют. */
    @SerialName("prompt") val prompt: String? = null
)

@Serializable
data class SttResponse(
    @SerialName("success") val success: Boolean = true,
    @SerialName("text") val text: String,
    /** Код языка ISO 639-1 (ru, tk, en…); null — Whisper не сказал. */
    @SerialName("language") val language: String? = null,
    @SerialName("requestId") val requestId: String
)

/** Веб-поиск: запрос и язык пользователя (ISO-код, подсказка провайдеру). */
@Serializable
data class SearchRequest(
    @SerialName("query") val query: String,
    @SerialName("lang") val lang: String? = null,
    @SerialName("requestId") val requestId: String? = null
)

@Serializable
data class SearchResultDto(
    @SerialName("title") val title: String,
    @SerialName("url") val url: String,
    @SerialName("snippet") val snippet: String
)

@Serializable
data class SearchResponse(
    @SerialName("success") val success: Boolean = true,
    @SerialName("results") val results: List<SearchResultDto>,
    /** Готовый краткий ответ, если провайдер его дал (Gemini); иначе null. */
    @SerialName("answer") val answer: String? = null,
    @SerialName("requestId") val requestId: String
)

/** Поиск песни: слова человека без «включи». */
@Serializable
data class MusicSearchRequest(
    @SerialName("query") val query: String,
    @SerialName("requestId") val requestId: String? = null
)

@Serializable
data class MusicTrackDto(
    @SerialName("id") val id: String,
    @SerialName("title") val title: String,
    @SerialName("artists") val artists: List<String>,
    @SerialName("durationMs") val durationMs: Long? = null,
    @SerialName("coverUrl") val coverUrl: String? = null,
    @SerialName("thumbUrl") val thumbUrl: String? = null
)

@Serializable
data class MusicSearchResponse(
    /** Пустой список — песни в каталоге нет. */
    @SerialName("tracks") val tracks: List<MusicTrackDto>,
    @SerialName("success") val success: Boolean = true,
    @SerialName("requestId") val requestId: String
)

@Serializable
data class MusicLinkRequest(
    @SerialName("trackId") val trackId: String,
    @SerialName("requestId") val requestId: String? = null
)

/** Временная ссылка на файл: телефон играет её сразу и не хранит. */
@Serializable
data class MusicLinkResponse(
    @SerialName("url") val url: String,
    /** Длина звука по размеру файла; намного короче песни — это отрывок. */
    @SerialName("soundMs") val soundMs: Long? = null,
    @SerialName("success") val success: Boolean = true,
    @SerialName("requestId") val requestId: String
)

/** Облачная модель, доступная админу для теста (см. AdminModelAccess). */
@Serializable
data class AdminCloudModelDto(
    @SerialName("provider") val provider: String,
    @SerialName("model") val model: String
)

/**
 * Тело ошибки — единый формат для всех сбоев. [retryAfter] (секунды) заполняется
 * только для перегрузки/квот и в остальных ответах в JSON не попадает.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ApiErrorBody(
    @SerialName("code") val code: String,
    @SerialName("message") val message: String,
    @SerialName("requestId") val requestId: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("retry_after") val retryAfter: Int? = null
)

@Serializable
data class ApiErrorResponse(
    @SerialName("success") val success: Boolean = false,
    @SerialName("error") val error: ApiErrorBody
)

/**
 * Machine-readable коды ошибок.
 *
 * Клиенту НИКОГДА не уходят: stack trace, ключи провайдеров, внутренние
 * сообщения исключений, ошибки БД (пункт 5 ТЗ). [message] — это заранее
 * заданный безопасный текст, а не `e.message`.
 */
enum class ApiErrorCode(val httpStatus: Int, val safeMessage: String) {
    INVALID_REQUEST(400, "Request validation failed"),
    UNAUTHORIZED(401, "Authentication required"),
    FORBIDDEN(403, "Client is not allowed to perform this operation"),
    RATE_LIMITED(429, "Rate limit exceeded"),
    QUOTA_EXCEEDED(429, "Daily plan quota exceeded"),
    PRIVACY_POLICY_VIOLATION(403, "Request privacy level forbids cloud execution"),
    LICENSE_NOT_REDEEMABLE(404, "License cannot be redeemed"),
    LICENSE_EXPIRED(410, "License expired"),
    LICENSE_REVOKED(403, "License revoked or disabled"),
    LICENSE_INVALID_STATE(409, "License state does not allow this operation"),
    LICENSE_WRONG_DEVICE(403, "License is bound to another device"),
    PAYMENT_REQUIRED(402, "Active billing entitlement required"),
    BILLING_PROVIDER_UNAVAILABLE(503, "Billing provider unavailable"),
    BILLING_EVENT_INVALID(401, "Billing event verification failed"),
    PROVIDER_UNAVAILABLE(503, "AI provider unavailable"),
    PROVIDER_TIMEOUT(504, "AI provider timeout"),
    PROVIDER_ERROR(502, "AI provider error"),
    ALL_PROVIDERS_UNAVAILABLE(503, "No AI provider is currently available"),
    /** Сервер перегружен (bulkhead/пул БД): быстрый отказ вместо очереди, повторить позже. */
    SERVER_BUSY(503, "Server is busy, retry later"),
    PAYLOAD_TOO_LARGE(413, "Request payload too large"),
    /** Веб-поиск не настроен или все его провайдеры недоступны: клиент уходит на запасной путь. */
    SEARCH_UNAVAILABLE(503, "Web search is not available"),
    /** Музыка на сервере не подключена: телефон сразу идёт во второй каталог. */
    MUSIC_DISABLED(503, "Music is not configured"),
    /** Каталог закрыт для страны сервера: повторять скоро нет смысла. */
    MUSIC_REGION_BLOCKED(503, "Music catalog is not available in this region"),
    /** Одна песня закрыта, остальные могут играть. */
    MUSIC_TRACK_UNAVAILABLE(404, "Track is not available"),
    /** Вместо песен отдаются отрывки. */
    MUSIC_PREVIEW_ONLY(503, "Only track previews are available"),
    MUSIC_UNAVAILABLE(503, "Music catalog is not available"),
    CLIP_UNKNOWN(404, "Clip is not provisioned"),
    CLIP_ALREADY_PROVISIONED(409, "Clip identity is already provisioned"),
    CLIP_REVOKED(403, "Clip identity is revoked"),
    CLIP_CHALLENGE_INVALID(401, "Attestation challenge expired, used or unknown"),
    CLIP_BAD_SIGNATURE(401, "Attestation signature verification failed"),
    CLIP_OWNER_MISMATCH(403, "Clip is bound to another account"),
    CLIP_PAIR_LIMIT(409, "Earbud pair limit reached for this account"),
    CLIP_RECOVERY_LIMIT(429, "Earbuds were moved between phones too often today"),
    CLIP_ALREADY_REGISTERED(409, "Earbuds with this serial or address are already registered"),
    STATION_LIMIT(409, "Too many speakers are connected to this account"),
    INTERNAL_ERROR(500, "Internal server error");

    fun toResponse(requestId: String, overrideMessage: String? = null, retryAfterSeconds: Int? = null) = ApiErrorResponse(
        error = ApiErrorBody(
            code = name,
            message = overrideMessage ?: safeMessage,
            requestId = requestId,
            retryAfter = retryAfterSeconds
        )
    )
}
