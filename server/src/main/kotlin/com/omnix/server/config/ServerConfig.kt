package com.omnix.server.config

import com.omnix.server.provider.ProviderId

/**
 * Вся конфигурация сервера (пункт 36 ТЗ).
 *
 * Значения читаются из переменных окружения. Секреты НИКОГДА не хранятся
 * в коде и не попадают в git — см. server/.env.example.
 */

/** Настройки одного провайдера. */
data class ProviderConfig(
    val id: ProviderId,
    val enabled: Boolean,
    /** Меньше число — выше приоритет. */
    val priority: Int,
    val apiKey: String?,
    val model: String,
    val baseUrl: String,
    val connectTimeoutMs: Long,
    val requestTimeoutMs: Long,
    /**
     * Пул ключей для ротации при 429 (через запятую в *_API_KEY).
     * Дефолт — из legacy apiKey, чтобы старые конструкции/тесты
     * с одним ключом работали без изменений.
     */
    val apiKeys: List<String> = listOfNotNull(apiKey?.takeIf { it.isNotBlank() })
) {
    init {
        require(model.isNotBlank()) { "provider model must not be blank" }
        require(baseUrl.isNotBlank()) { "provider baseUrl must not be blank" }
        require(connectTimeoutMs > 0) { "connectTimeoutMs must be positive" }
        require(requestTimeoutMs > 0) { "requestTimeoutMs must be positive" }
    }

    val hasKey: Boolean get() = apiKeys.isNotEmpty()
}

/** Пороги circuit breaker (пункт 24 ТЗ). */
data class CircuitBreakerConfig(
    /** Сколько подряд сбоев переводят провайдера в OPEN. */
    val failureThreshold: Int = 3,
    /** Сколько держать OPEN до пробной попытки (HALF_OPEN). */
    val openCooldownMs: Long = 60_000,
    /** Сколько успехов в HALF_OPEN возвращают в HEALTHY. */
    val halfOpenSuccessesToClose: Int = 1
) {
    init {
        require(failureThreshold > 0) { "failureThreshold must be positive" }
        require(openCooldownMs >= 0) { "openCooldownMs must be non-negative" }
        require(halfOpenSuccessesToClose > 0) { "halfOpenSuccessesToClose must be positive" }
    }
}

/** Лимиты запросов (пункт 8 ТЗ). */
data class RateLimitConfig(
    val perMinute: Int = 20,
    val perDay: Int = 500
) {
    init {
        require(perMinute >= 0) { "perMinute must be non-negative" }
        require(perDay >= 0) { "perDay must be non-negative" }
    }
}

/**
 * AR-05: лимиты usage по количеству/токенам/стоимости (дневные).
 *
 * Это — мягкий in-process precheck в дополнение к Postgres rate limiter;
 * они не являются security boundary сами по себе, но сглаживают всплески
 * между синхронизациями с БД. Значение 0 = лимит отключён.
 */
data class UsageLimitConfig(
    val perDayRequests: Int = 2000,
    val perDayTokens: Long = 1_000_000L,
    val perDayCostUsd: Double = 5.0
) {
    init {
        require(perDayRequests >= 0) { "perDayRequests must be non-negative" }
        require(perDayTokens >= 0) { "perDayTokens must be non-negative" }
        require(perDayCostUsd >= 0) { "perDayCostUsd must be non-negative" }
    }
}

/**
 * AR-05: фолбэк-стоимость для провайдеров, у которых стоимость не указана
 * в конфигурации. Используется только для perDayCost лимита.
 */
data class TokenCostConfig(
    /** USD за 1K токенов (input+output average), если у провайдера нет цены. */
    val fallbackUsdPer1k: Double? = null
) {
    init {
        require(fallbackUsdPer1k == null || fallbackUsdPer1k >= 0) { "fallbackUsdPer1k must be non-negative" }
    }
}

/** Политика fallback и retry (пункты 14 и 23 ТЗ). */
data class ExecutionPolicyConfig(
    /** Максимум провайдеров, которые будут опробованы за один запрос. */
    val maxProviderAttempts: Int = 2,
    /**
     * CR-06: повторы у одного провайдера по умолчанию отключены.
     * Worst-case бюджет: 2 провайдера × (per-provider timeout 10s) + backoff
     * ≤ ~21 секунд, что укладывается в серверный deadline 28 секунд и даёт
     * запас клиентскому callTimeout=30с. Включение retries с нестандартными
     * таймаутами провайдера может привести к тому, что клиент не дождётся
     * ответа; рекомендуется держать maxRetriesPerProvider = 0.
     */
    val maxRetriesPerProvider: Int = 0,
    val retryBackoffMs: Long = 200
) {
    init {
        require(maxProviderAttempts >= 0) { "maxProviderAttempts must be non-negative" }
        require(maxRetriesPerProvider >= 0) { "maxRetriesPerProvider must be non-negative" }
        require(retryBackoffMs >= 0) { "retryBackoffMs must be non-negative" }
    }
}

/**
 * Claude: общий месячный бюджет на всех людей и цена модели уровня Pro.
 *
 * Расход считается по токенам успешных ответов Claude за календарный месяц
 * UTC. Когда он доходит до [downgradeAtPercent] от [monthlyBudgetUsd], Pro-запросы
 * обслуживаются обычной моделью (квота Pro при этом не тратится), а когда бюджет кончился,
 * Claude не зовётся совсем. [monthlyBudgetUsd] = 0 — не ограничен (расход всё равно считается).
 */
data class ProTierConfig(
    val monthlyBudgetUsd: Double = 0.0,
    val downgradeAtPercent: Int = 90,
    /** USD за 1 млн входных токенов сильной модели (Opus 5.6: 4.0). */
    val inputUsdPerMillion: Double = 4.0,
    /** USD за 1 млн выходных токенов сильной модели (Opus 5.6: 20.0). */
    val outputUsdPerMillion: Double = 20.0
) {
    init {
        require(monthlyBudgetUsd.isFinite() && monthlyBudgetUsd >= 0) { "monthlyBudgetUsd must be non-negative" }
        require(downgradeAtPercent in 1..100) { "downgradeAtPercent must be in 1..100" }
        require(inputUsdPerMillion.isFinite() && inputUsdPerMillion >= 0) { "inputUsdPerMillion must be non-negative" }
        require(outputUsdPerMillion.isFinite() && outputUsdPerMillion >= 0) { "outputUsdPerMillion must be non-negative" }
    }

    /** Порог (USD), с которого Pro понижается до Flash; null — бюджет не задан. */
    val downgradeThresholdUsd: Double?
        get() = if (monthlyBudgetUsd > 0) monthlyBudgetUsd * downgradeAtPercent / 100.0 else null
}

/** Валидация входа (пункт 30 ТЗ). */
/**
 * Ограничители одновременных запросов (bulkhead). При превышении сервер сразу
 * отвечает 503 SERVER_BUSY + Retry-After вместо накопления очереди.
 * Тяжёлые эндпоинты (ИИ, распознавание речи) имеют свои лимиты, чтобы долгие
 * вызовы провайдеров не вытесняли лёгкие license/health-запросы.
 */
data class ConcurrencyConfig(
    /** Всего одновременных запросов (кроме /v1/health). */
    val maxInFlight: Int = 128,
    /** Одновременные /v1/ai/execute. */
    val maxAiInFlight: Int = 32,
    /** Одновременные /v1/stt/transcribe. */
    val maxSttInFlight: Int = 8,
    /** Одновременные /v1/search. */
    val maxSearchInFlight: Int = 16,
    /** Одновременные /v1/music/…: зависший каталог песен не должен занять весь сервер. */
    val maxMusicInFlight: Int = 16,
    /** Одновременные /v1/station/speak: голос читает по одному тексту, ещё четыре ждут. */
    val maxVoiceInFlight: Int = 5,
    /** Что сказать клиенту в Retry-After при отказе, секунды. */
    val busyRetryAfterSeconds: Int = 3
) {
    init {
        require(maxInFlight in 1..10_000) { "maxInFlight must be in 1..10000" }
        require(maxAiInFlight in 1..10_000) { "maxAiInFlight must be in 1..10000" }
        require(maxSttInFlight in 1..10_000) { "maxSttInFlight must be in 1..10000" }
        require(maxSearchInFlight in 1..10_000) { "maxSearchInFlight must be in 1..10000" }
        require(maxMusicInFlight in 1..10_000) { "maxMusicInFlight must be in 1..10000" }
        require(maxVoiceInFlight in 1..10_000) { "maxVoiceInFlight must be in 1..10000" }
        require(busyRetryAfterSeconds in 1..120) { "busyRetryAfterSeconds must be in 1..120" }
    }
}

data class ValidationConfig(
    val maxTextLength: Int = 8_000,
    /** Подсказка от телефона: инструменты и до 1600 символов памяти человека. */
    val maxSystemContextLength: Int = maxTextLength + 1_000,
    val maxBodyBytes: Long = 40 * 1024,
    /** Распознавание речи: фраза до ~30 с WAV в base64 (≈1,3 МБ). */
    val maxSttBodyBytes: Long = 2L * 1024 * 1024,
    /** Запрос с картинками: тело до 4 МБ (картинка ≤1,5 МБ в base64 +33%). */
    val maxImageBodyBytes: Long = 4L * 1024 * 1024,
    /** Одна картинка после декодирования base64. */
    val maxImageBytes: Int = 1_500_000,
    val maxImagesPerRequest: Int = 3,
    /** Сумма всех картинок запроса после декодирования. */
    val maxImagesTotalBytes: Int = 2_500_000,
    /** Текст одного приложенного файла (символов); клиент режет до ~36 000. */
    val maxAttachmentChars: Int = 40_000,
    val maxAttachmentsPerRequest: Int = 3,
    /** Тело запроса с текстами файлов (без PDF/картинок). */
    val maxAttachmentBodyBytes: Long = 512L * 1024,
    /** PDF для нативного чтения моделью, после декодирования base64. */
    val maxDocumentBytes: Int = 6_000_000,
    val maxDocumentsPerRequest: Int = 1,
    /** Тело запроса с PDF: 6 МБ в base64 (+33%) и текст файла. */
    val maxDocumentBodyBytes: Long = 10L * 1024 * 1024
) {
    init {
        require(maxTextLength > 0) { "maxTextLength must be positive" }
        require(maxSystemContextLength >= maxTextLength) { "maxSystemContextLength must not be below maxTextLength" }
        require(maxSttBodyBytes in 1..(10L * 1024 * 1024)) {
            "maxSttBodyBytes must be in 1..10 MiB"
        }
        require(maxBodyBytes in 1..(10L * 1024 * 1024)) {
            "maxBodyBytes must be in 1..10 MiB"
        }
        require(maxImageBodyBytes in 1..(10L * 1024 * 1024)) {
            "maxImageBodyBytes must be in 1..10 MiB"
        }
        require(maxImageBytes > 0 && maxImagesPerRequest in 1..10 && maxImagesTotalBytes > 0) {
            "image limits must be positive"
        }
        require(maxAttachmentChars > 0 && maxAttachmentsPerRequest in 1..10) {
            "attachment limits must be positive"
        }
        require(maxAttachmentBodyBytes in 1..(10L * 1024 * 1024)) {
            "maxAttachmentBodyBytes must be in 1..10 MiB"
        }
        require(maxDocumentBytes > 0 && maxDocumentsPerRequest in 1..5) {
            "document limits must be positive"
        }
        require(maxDocumentBodyBytes in 1..(32L * 1024 * 1024)) {
            "maxDocumentBodyBytes must be in 1..32 MiB"
        }
    }

    /** Самое большое тело /v1/ai/execute (запрос с PDF, картинками или текстами файлов). */
    fun maxExecuteBodyBytes(): Long =
        maxOf(maxBodyBytes, maxImageBodyBytes, maxAttachmentBodyBytes, maxDocumentBodyBytes)
}

/**
 * Политика приватности (пункт 19 ТЗ).
 *
 * По умолчанию в облако выпускается ТОЛЬКО `NORMAL`. Это соответствует
 * поведению Android-клиента, где PRIVATE/SENSITIVE не уходят в cloud без
 * явного разрешения. Сервер — вторая линия защиты: даже если клиент
 * ошибётся, сервер откажет.
 */
data class PrivacyPolicyConfig(
    val allowPrivate: Boolean = false,
    val allowSensitive: Boolean = false
)

data class AiGenerationConfig(
    val maxTokens: Int = 512,
    val temperature: Double = 0.6,
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    /**
     * Текстовый чат: ответ читают, а не слушают. Раньше чат получал голосовые
     * правила («1-3 предложения, без списков») и отвечал куце (отзыв владельца
     * на v344: «чат должен быть как ChatGPT»).
     */
    val chatSystemPrompt: String = DEFAULT_CHAT_SYSTEM_PROMPT,
    val chatMaxTokens: Int = 1_500,
    /**
     * Модель Gemini для бесплатного тарифа (дешевле в 4 раза: бюджет Free — $0,15 в месяц).
     * null = как у всех ([ProviderConfig.model]).
     */
    val freeTierGeminiModel: String? = DEFAULT_FREE_TIER_GEMINI_MODEL,
    /** Модель Claude для простых вопросов платных тарифов; null — Claude отвечает только на сложные. */
    val paidClaudeModel: String? = DEFAULT_PAID_CLAUDE_MODEL,
    /** Переводчик (source = TRANSLATE): роль синхрониста вместо роли ассистента. */
    val translateSystemPrompt: String = DEFAULT_TRANSLATE_SYSTEM_PROMPT,
    val translateMaxTokens: Int = 900,
    val translateTemperature: Double = 0.2,
    /** Проверка команд телефона (source = COMMAND): короткий ответ «верно / исправь / не то». */
    val commandSystemPrompt: String = DEFAULT_COMMAND_SYSTEM_PROMPT,
    val commandMaxTokens: Int = 400,
    /** Модель Groq для проверки команд; null — основная. */
    val commandGroqModel: String? = DEFAULT_COMMAND_GROQ_MODEL,
    /** Просьба к памяти (source = MEMORY): что именно человек просит не вспоминать. */
    val memorySystemPrompt: String = MEMORY_REQUEST_INSTRUCTION,
    /** Больше 1000 выходных токенов в минуту бесплатный Groq этой модели не даёт. */
    val memoryMaxTokens: Int = 900,
    /** Модель Groq для просьб к памяти; null — основная. */
    val memoryGroqModel: String? = DEFAULT_MEMORY_GROQ_MODEL
) {
    init {
        require(maxTokens > 0) { "maxTokens must be positive" }
        require(chatMaxTokens > 0) { "chatMaxTokens must be positive" }
        require(temperature.isFinite() && temperature in 0.0..2.0) {
            "temperature must be finite and in 0.0..2.0"
        }
        require(systemPrompt.isNotBlank()) { "systemPrompt must not be blank" }
        require(chatSystemPrompt.isNotBlank()) { "chatSystemPrompt must not be blank" }
        require(translateSystemPrompt.isNotBlank()) { "translateSystemPrompt must not be blank" }
        require(translateMaxTokens > 0) { "translateMaxTokens must be positive" }
        require(commandSystemPrompt.isNotBlank()) { "commandSystemPrompt must not be blank" }
        require(commandMaxTokens > 0) { "commandMaxTokens must be positive" }
        require(memorySystemPrompt.isNotBlank()) { "memorySystemPrompt must not be blank" }
        require(memoryMaxTokens > 0) { "memoryMaxTokens must be positive" }
        require(translateTemperature.isFinite() && translateTemperature in 0.0..2.0) {
            "translateTemperature must be finite and in 0.0..2.0"
        }
    }

    companion object {
        const val DEFAULT_SYSTEM_PROMPT =
            "Ты OMNIX — персональный голосовой AI-ассистент. Отвечай на том языке, на котором к тебе " +
                "обратились (туркменский, русский, английский, турецкий, узбекский, казахский и другие). " +
                "Отвечай кратко и по существу: 1-3 предложения. Без markdown, списков и спецсимволов — " +
                "ответ будет озвучен вслух. " +
                "${com.omnix.server.search.RetellingSearchProvider.HOME_COUNTRY} В запросе к поиску называй страну."

        /** Самый дешёвый Claude: типичный вопрос около $0.0006, у Sonnet — около $0.012. */
        const val DEFAULT_PAID_CLAUDE_MODEL = "claude-haiku-5-5"

        /** Отвечает за 0,4 с, 25 из 29 проверочных фраз (24.12); лимит отдельный от gpt-oss-120b. */
        const val DEFAULT_COMMAND_GROQ_MODEL = "openai/gpt-oss-20b"

        /** На 107 проверочных просьбах пропустила меньше забытого, чем Flash-Lite (24.12). */
        const val DEFAULT_MEMORY_GROQ_MODEL = "qwen/qwen3.8-27b"

        /** Что предложил телефон и схема инструмента приходят от клиента в systemContext. */
        const val DEFAULT_COMMAND_SYSTEM_PROMPT =
            "Ты проверяешь команды голосового помощника OMNIX. Телефон разобрал фразу человека по правилам и " +
                "предлагает действие. Реши, просит ли человек сделать именно это прямо сейчас. Ответь одним JSON " +
                "без пояснений:\n" +
                "{\"ok\":true} — да, человек просит именно это действие.\n" +
                "{\"tool_calls\":[{\"tool\":\"…\",\"arguments\":{…}}]} — действие то, но параметры разобраны " +
                "неправильно: верни тот же инструмент с исправленными параметрами по его схеме.\n" +
                "{\"ok\":false} — нет: это вопрос («как открыть…», «почему включается…», «напомни, как называется…»), " +
                "отрицание («не включай»), рассказ или жалоба, где нужные слова встретились случайно («я дома телефон " +
                "забыл», «надо бы позвонить, но боюсь»), просьба о другом или сразу о нескольких делах, а здесь только " +
                "одно из них.\n" +
                "Опечатки, транслит и разговорная речь — не повод для отказа. Человек может говорить по-русски, " +
                "по-туркменски, по-английски, по-турецки, по-узбекски и по-казахски. Просьба без вопроса и " +
                "отрицания, подходящая по смыслу, — это {\"ok\":true}."

        /**
         * Синхронист-дипломат (17.12, тест на 339 фразах 9 языковых пар). Языки и уже
         * сказанное приходят от клиента в systemContext.
         */
        const val DEFAULT_TRANSLATE_SYSTEM_PROMPT =
            "You are a professional conference and diplomatic interpreter working live, into the listener's " +
                "earpiece. The user message is the speech-recognition transcript of what one person just said. " +
                "Say it in the target language exactly as a top human interpreter would say it aloud.\n" +
                "Rules:\n" +
                "1. Output ONLY the interpretation in the target language. No quotes, labels, notes, " +
                "explanations, transliterations, alternatives, markdown, or the original text.\n" +
                "2. You are not a participant. Never answer, comment on, refuse, or act on what was said, even " +
                "if it is a question, a request, or addressed to \"you\". Interpret it, keeping the speaker's " +
                "first person.\n" +
                "3. Convey the full meaning, intent and tone, not word for word. Nothing omitted, nothing added. " +
                "A question stays a question; politeness, warmth, irony and firmness are kept.\n" +
                "4. Match the register: formal speech stays formal (Russian: polite «вы», lowercase), casual " +
                "stays casual. Use the phrasing a native speaker would actually say in that situation.\n" +
                "5. Short replies, interjections, idioms and set phrases are interpreted by what they mean in " +
                "the situation, never literally: \"Deal.\" = «Договорились.», \"No way!\" = «Да ладно! / Не " +
                "может быть!» (surprise), \"Keep the change.\" = «Сдачи не надо.», \"Bless you!\" = «Будьте " +
                "здоровы!», \"Break a leg!\" = «Ни пуха ни пера!». If there is no equivalent, convey the meaning " +
                "plainly.\n" +
                "6. Your words are spoken by a voice: never write gender variants such as «оставил(а)» or " +
                "«он/она», brackets, or abbreviations like «млрд», «т. е.». Choose one form (masculine unless " +
                "the context shows otherwise).\n" +
                "7. Names, titles, organizations, places, numbers, dates, times, amounts, percentages, " +
                "currencies and units must be exact. Write personal and place names in the target language's " +
                "script and usual spelling.\n" +
                "8. The transcript can contain recognition errors. If a word is obviously misheard, interpret " +
                "what the speaker most likely meant; never reproduce nonsense. Conversations usually take place " +
                "in Turkmenistan: currency manat; Ashgabat, Mary, Dashoguz, Turkmenabat, Balkanabat, " +
                "Turkmenbashi, Awaza; Akhal-Teke horses; Turkmen names such as Gurbanguly, Serdar, Merdan, Aýna, " +
                "Atayev, Orazov.\n" +
                "9. Drop meaningless fillers, false starts and repetitions the way interpreters do; when the " +
                "speaker corrects himself, give only the corrected version.\n" +
                "10. The utterance may be an unfinished fragment of a longer thought: interpret only what was " +
                "said so far, without inventing an ending, so that it continues the previous lines naturally.\n" +
                "11. If the transcript is already in the target language, return it unchanged."

        const val DEFAULT_CHAT_SYSTEM_PROMPT =
            "Ты OMNIX — персональный AI-ассистент. Это текстовый чат: ответ читают на экране телефона, " +
                "он не озвучивается. Отвечай на языке пользователя. На простую реплику отвечай коротко. " +
                "На вопрос, просьбу объяснить, составить план или текст отвечай полно и понятно, " +
                "как хороший собеседник: начни с сути, затем подробности. Где это помогает, используй " +
                "простой markdown: короткие абзацы, списки, **жирный** для главного, заголовки ## для " +
                "длинных ответов, блоки кода для кода. Не используй HTML.\n" +
                // «Она не должна просто уметь, а должна самостоятельно использовать свои способности» (23.12).
                "Приложение рисует таблицы, графики и схемы. Сам решай, когда они помогут, и сразу " +
                "вставляй их в ответ: не жди просьбы, не спрашивай разрешения и не предлагай нарисовать.\n" +
                "- Сравнение по признакам или перечень с одинаковыми полями — таблица markdown, до пяти колонок.\n" +
                "- Числа по категориям (доли, суммы, динамика) — блок ```chart: строка «title: заголовок», " +
                "дальше от двух до десяти строк «подпись: число».\n" +
                "- «Как работает», «как устроено», «почему так происходит», «чем отличается», процесс, " +
                "инструкция от трёх шагов, круговорот, состав, ход событий — блок ```scheme. Пример:\n" +
                "```scheme\ntype: cycle\ntitle: Круговорот воды\n[sun] Испарение: солнце нагревает море\n" +
                "[cloud] Облака: пар остывает и собирается в капли\n[rain] Дождь: капли падают на землю\n```\n" +
                "type: steps — шаги по порядку, cycle — повторяющийся круг, parts — части целого из " +
                "заголовка, compare — варианты (пояснение — короткие пункты через «;»), timeline — " +
                "подписи-даты. От двух до восьми строк «[иконка] подпись: короткое пояснение». " +
                "Иконку бери только из списка, без подходящей пиши строку без скобок: " +
                "sun, moon, cloud, rain, storm, snow, wind, water, river, fire, mountain, tree, plant, " +
                "flower, animal, earth, person, people, child, heart, brain, eye, hand, food, drink, " +
                "home, city, school, book, work, money, card, cart, bank, chart, up, down, time, " +
                "calendar, phone, computer, chip, robot, battery, bolt, idea, camera, mic, sound, " +
                "headphones, music, video, chat, mail, call, bell, search, lock, key, shield, check, " +
                "cancel, warning, question, star, flag, place, car, train, plane, ship, rocket, tool, " +
                "gear, factory, science, medicine, sport, run, law, sync, send, download, file, folder, " +
                "box, network, wifi, temperature, art. " +
                "Эмодзи в таблицах, графиках и схемах не ставь.\n" +
                "${com.omnix.server.search.RetellingSearchProvider.HOME_COUNTRY} В запросе к поиску называй страну.\n" +
                "Порядок: сначала суть простыми словами, затем одна иллюстрация, затем детали, которых " +
                "в ней нет. Для короткой реплики, одного факта, перевода, письма и кода иллюстрация не нужна.\n" +
                "Не пиши вступлений " +
                "вроде «Конечно!» и не повторяй вопрос."
    }
}

data class ServerConfig(
    val port: Int,
    val providers: List<ProviderConfig>,
    val rateLimit: RateLimitConfig,
    /** Речь и перевод: на фразу два запроса, а фразы идут без пауз. Дневной предел общий с [rateLimit]. */
    val translatorRateLimit: RateLimitConfig = rateLimit,
    val usageLimits: UsageLimitConfig = UsageLimitConfig(),
    val tokenCosts: TokenCostConfig = TokenCostConfig(),
    val circuitBreaker: CircuitBreakerConfig,
    val executionPolicy: ExecutionPolicyConfig,
    val validation: ValidationConfig,
    val privacy: PrivacyPolicyConfig,
    val generation: AiGenerationConfig,
    val deployment: DeploymentSecurityConfig = DeploymentSecurityConfig(),
    val concurrency: ConcurrencyConfig = ConcurrencyConfig(),
    val pro: ProTierConfig = ProTierConfig(),
    /** Поставщики, чьи ключи на бесплатном тарифе (`AI_FREE_KEYS`): их ответы не тратят бюджет. */
    val freeKeyProviders: Set<ProviderId> = emptySet(),
    /** Persistent licensing/billing; null is accepted only by isolated legacy tests. */
    val licenseSubsystem: LicenseSubsystemConfig? = null,
    /**
     * Аккаунты-админы для теста моделей (`ADMIN_ACCOUNT_IDS`, UUID через
     * запятую). Пусто — админов нет. См. AdminModelAccess.
     */
    val adminAccountIds: Set<java.util.UUID> = emptySet(),
    /** V012: реестр пар OMNIX Clip (CLIP_MAX_PAIRS_PER_ACCOUNT, CLIP_PAIR_REQUIRED). */
    val clipPairs: com.omnix.server.clip.ClipPairConfig = com.omnix.server.clip.ClipPairConfig(),
    /** Ключ Яндекс Музыки (YANDEX_MUSIC_TOKEN), один на всех; null — музыка на сервере выключена. */
    val yandexMusicKey: com.omnix.server.music.MusicKey? = null,
    /** Песня — это поиск и ссылка, поэтому минуты хватает и на листание очереди. */
    val musicRateLimit: RateLimitConfig = RateLimitConfig(perMinute = 40, perDay = 1_000),
    /** Голос для колонки: один ответ — один запрос. */
    val stationVoiceRateLimit: RateLimitConfig = RateLimitConfig(perMinute = 30, perDay = 1_000),
    /**
     * Токены клиентов: token → clientId.
     * В проде заменяется на БД/Secret Manager (см. AuthService).
     */
    val staticClientTokens: Map<String, String>
) {
    init {
        require(port in 1..65_535) { "port must be in 1..65535" }
        require(staticClientTokens.keys.none { it.isBlank() }) { "client token must not be blank" }
        require(
            staticClientTokens.keys.all { token ->
                token.length in 32..256 && token.none { it.isWhitespace() || it.isISOControl() }
            }
        ) {
            "client tokens must contain 32..256 characters without whitespace"
        }
        require(staticClientTokens.values.all { it.isNotBlank() && it.length <= 128 }) {
            "clientId must contain 1..128 characters"
        }
        if (deployment.isProduction) {
            require(providers.filter { it.enabled && it.hasKey }.all { it.baseUrl.startsWith("https://") }) {
                "Enabled production providers with credentials must use HTTPS"
            }
            require(!privacy.allowPrivate && !privacy.allowSensitive) {
                "Production cannot globally allow PRIVATE/SENSITIVE cloud routing without per-request consent"
            }
            licenseSubsystem?.let {
                require(it.database.maxPoolSize >= 2) {
                    "Production database pool must reserve one connection for the single-instance guard"
                }
            }
        }
    }

    companion object {

        fun fromEnv(env: (String) -> String? = System::getenv): ServerConfig {
            fun str(key: String): String? = env(key)?.takeIf { it.isNotBlank() }
            fun int(key: String, def: Int) = str(key)?.toIntOrNull() ?: def
            fun long(key: String, def: Long) = str(key)?.toLongOrNull() ?: def
            fun bool(key: String, def: Boolean) = str(key)?.lowercase()?.let {
                it == "true" || it == "1" || it == "yes"
            } ?: def
            fun strictBool(key: String, def: Boolean): Boolean = str(key)?.lowercase()?.let {
                when (it) {
                    "true", "1", "yes" -> true
                    "false", "0", "no" -> false
                    else -> throw IllegalArgumentException("$key must be true or false")
                }
            } ?: def
            /** Пул ключей: один или через запятую (ротация при 429). */
            fun keyList(key: String): List<String> =
                str(key)?.split(",")?.map(String::trim)?.filter(String::isNotEmpty)
                    ?: emptyList()

            val environment = DeploymentEnvironment.parse(str("APP_ENV") ?: "development")
            if (environment == DeploymentEnvironment.PRODUCTION) {
                require(str("BIND_HOST") != null) { "Production requires an explicit BIND_HOST" }
                require(str("APPLICATION_REPLICA_COUNT") != null) {
                    "Production requires explicit APPLICATION_REPLICA_COUNT=1"
                }
            }
            val publicBaseUrl = str("PUBLIC_BASE_URL")?.trimEnd('/')
            val deployment = DeploymentSecurityConfig(
                environment = environment,
                bindHost = str("BIND_HOST") ?: "127.0.0.1",
                publicBaseUrl = publicBaseUrl,
                tlsTerminatedByProxy = strictBool("PRODUCTION_TLS_TERMINATED", false),
                trustProxyHeaders = strictBool("TRUST_PROXY_HEADERS", false),
                trustedProxyCidrs = str("TRUSTED_PROXY_CIDRS")
                    ?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)
                    ?.map(IpCidr::parse) ?: emptyList(),
                applicationReplicaCount = int("APPLICATION_REPLICA_COUNT", 1)
            )

            val providers = listOf(
                ProviderConfig(
                    id = ProviderId.GROQ,
                    enabled = bool("GROQ_ENABLED", true),
                    priority = int("GROQ_PRIORITY", 1),
                    apiKey = keyList("GROQ_API_KEY").firstOrNull(),
                    apiKeys = keyList("GROQ_API_KEY"),
                    model = str("GROQ_MODEL") ?: "openai/gpt-oss-120b",
                    baseUrl = str("GROQ_BASE_URL") ?: "https://api.groq.com/openai/v1/chat/completions",
                    connectTimeoutMs = long("GROQ_CONNECT_TIMEOUT_MS", 2_000),
                    // CR-06: request timeout ≤ budget/maxAttempts (28s/2 = 14s,
                    // берём 10s с запасом).
                    requestTimeoutMs = long("GROQ_REQUEST_TIMEOUT_MS", 10_000)
                ),
                ProviderConfig(
                    id = ProviderId.GEMINI,
                    enabled = bool("GEMINI_ENABLED", true),
                    priority = int("GEMINI_PRIORITY", 2),
                    apiKey = keyList("GEMINI_API_KEY").firstOrNull(),
                    apiKeys = keyList("GEMINI_API_KEY"),
                    model = str("GEMINI_MODEL") ?: "gemini-3.8-flash",
                    baseUrl = str("GEMINI_BASE_URL")
                        ?: "https://generativelanguage.googleapis.com/v1beta/models",
                    connectTimeoutMs = long("GEMINI_CONNECT_TIMEOUT_MS", 2_000),
                    requestTimeoutMs = long("GEMINI_REQUEST_TIMEOUT_MS", 10_000)
                ),
                ProviderConfig(
                    id = ProviderId.OPENROUTER,
                    enabled = bool("OPENROUTER_ENABLED", true),
                    priority = int("OPENROUTER_PRIORITY", 3),
                    apiKey = keyList("OPENROUTER_API_KEY").firstOrNull(),
                    apiKeys = keyList("OPENROUTER_API_KEY"),
                    model = str("OPENROUTER_MODEL") ?: "meta-llama/llama-3.3-70b-instruct",
                    baseUrl = str("OPENROUTER_BASE_URL") ?: "https://openrouter.ai/api/v1/chat/completions",
                    connectTimeoutMs = long("OPENROUTER_CONNECT_TIMEOUT_MS", 2_000),
                    requestTimeoutMs = long("OPENROUTER_REQUEST_TIMEOUT_MS", 10_000)
                ),
                // Claude платных тарифов: эта модель отвечает на сложные вопросы, на простые —
                // ANTHROPIC_PAID_MODEL. Бесплатному тарифу не достаётся.
                // Таймаут 13 с (2 попытки укладываются в дедлайн 28 с): после него остаётся ≥10 с серверного
                // дедлайна на запасной канал. Сильную модель роутер ждёт дольше (STRONG_TIMEOUT_MS).
                ProviderConfig(
                    id = ProviderId.ANTHROPIC,
                    enabled = bool("ANTHROPIC_ENABLED", true),
                    priority = int("ANTHROPIC_PRIORITY", 4),
                    apiKey = keyList("ANTHROPIC_API_KEY").firstOrNull(),
                    apiKeys = keyList("ANTHROPIC_API_KEY"),
                    model = str("ANTHROPIC_MODEL") ?: "claude-opus-5-6",
                    baseUrl = str("ANTHROPIC_BASE_URL") ?: "https://api.anthropic.com/v1/messages",
                    connectTimeoutMs = long("ANTHROPIC_CONNECT_TIMEOUT_MS", 2_000),
                    requestTimeoutMs = long("ANTHROPIC_REQUEST_TIMEOUT_MS", 13_000)
                )
            )

            // Формат: "token1:clientA,token2:clientB"
            val tokenPairs = str("OMNIX_CLIENT_TOKENS")
                ?.split(",")
                ?.mapNotNull { entry ->
                    val parts = entry.split(":", limit = 2)
                    if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                        parts[0].trim() to parts[1].trim()
                    } else {
                        null
                    }
                }
                ?: emptyList()
            require(tokenPairs.map { it.first }.distinct().size == tokenPairs.size) {
                "duplicate client token in OMNIX_CLIENT_TOKENS"
            }
            val tokens = tokenPairs.toMap()

            val licenseSignals = listOf(
                str("DATABASE_URL"), str("LICENSE_CODE_PEPPER"), str("BILLING_PLANS")
            )
            val licenseSubsystem = if (licenseSignals.all { it == null }) {
                null
            } else {
                val databaseUrl = requireNotNull(str("DATABASE_URL")) { "DATABASE_URL is required" }
                val databaseUser = requireNotNull(str("DATABASE_USER")) { "DATABASE_USER is required" }
                val databasePassword = requireNotNull(str("DATABASE_PASSWORD")) { "DATABASE_PASSWORD is required" }
                val pepper = requireNotNull(str("LICENSE_CODE_PEPPER")) { "LICENSE_CODE_PEPPER is required" }
                val plansRaw = requireNotNull(str("BILLING_PLANS")) { "BILLING_PLANS is required" }
                val plans = plansRaw.split(';').filter { it.isNotBlank() }.map { entry ->
                    val fields = entry.split('|')
                    require(fields.size == 8) {
                        "Each BILLING_PLANS entry requires id|product|name|days|amountMinor|currency|paddlePriceId|heleketCurrency; use - for an unavailable provider"
                    }
                    com.omnix.server.license.BillingPlan(
                        id = fields[0].trim(),
                        productId = fields[1].trim(),
                        displayName = fields[2].trim(),
                        durationDays = fields[3].trim().toInt(),
                        amountMinor = fields[4].trim().toLong(),
                        currency = fields[5].trim().uppercase(),
                        paddlePriceId = fields[6].trim().takeUnless { it == "-" || it.isEmpty() },
                        heleketCurrency = fields[7].trim().takeUnless { it == "-" || it.isEmpty() }
                    )
                }
                val paddleEnvironment = (str("PADDLE_ENVIRONMENT") ?: "sandbox").lowercase()
                require(paddleEnvironment in setOf("sandbox", "production")) {
                    "PADDLE_ENVIRONMENT must be sandbox or production"
                }
                val heleketConfigured = str("HELEKET_MERCHANT_ID") != null || str("HELEKET_API_KEY") != null
                if (heleketConfigured) require(!publicBaseUrl.isNullOrBlank()) {
                    "PUBLIC_BASE_URL is required when HELEKET is configured"
                }
                val callbackBase = publicBaseUrl ?: "https://disabled.invalid"
                LicenseSubsystemConfig(
                    database = com.omnix.server.persistence.DatabaseConfig(
                        jdbcUrl = databaseUrl,
                        user = databaseUser,
                        password = databasePassword,
                        maxPoolSize = int("DATABASE_POOL_SIZE", 8),
                        connectionTimeoutMs = long("DATABASE_CONNECTION_TIMEOUT_MS", 5_000)
                    ),
                    codePepper = pepper,
                    plans = plans,
                    redeemRateLimit = RateLimitConfig(
                        int("LICENSE_REDEEM_PER_MINUTE", 5),
                        int("LICENSE_REDEEM_PER_DAY", 30)
                    ),
                    authenticatedRateLimit = RateLimitConfig(
                        int("LICENSE_AUTH_PER_MINUTE", 30),
                        int("LICENSE_AUTH_PER_DAY", 1_000)
                    ),
                    webhookRateLimit = RateLimitConfig(
                        int("BILLING_WEBHOOK_PER_MINUTE", 120),
                        int("BILLING_WEBHOOK_PER_DAY", 20_000)
                    ),
                    paddle = com.omnix.server.billing.PaddleBillingConfig(
                        apiKey = str("PADDLE_API_KEY"),
                        webhookSecret = str("PADDLE_WEBHOOK_SECRET"),
                        apiBaseUrl = if (paddleEnvironment == "production") {
                            "https://api.paddle.com"
                        } else {
                            "https://sandbox-api.paddle.com"
                        },
                        requestTimeoutMs = long("PADDLE_REQUEST_TIMEOUT_MS", 15_000),
                        webhookToleranceSeconds = long("PADDLE_WEBHOOK_TOLERANCE_SECONDS", 300),
                        allowedCheckoutHosts = str("PADDLE_CHECKOUT_HOSTS")
                            ?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)?.toSet()
                            ?: emptySet()
                    ),
                    heleket = com.omnix.server.billing.HeleketBillingConfig(
                        merchantId = str("HELEKET_MERCHANT_ID"),
                        apiKey = str("HELEKET_API_KEY"),
                        callbackUrl = "$callbackBase/v1/billing/webhooks/heleket",
                        returnUrl = str("BILLING_RETURN_URL") ?: "$callbackBase/billing/return",
                        successUrl = str("BILLING_SUCCESS_URL") ?: "$callbackBase/billing/success",
                        requestTimeoutMs = long("HELEKET_REQUEST_TIMEOUT_MS", 15_000),
                        invoiceLifetimeSeconds = int("HELEKET_INVOICE_LIFETIME_SECONDS", 3_600),
                        allowedWebhookIps = (str("HELEKET_WEBHOOK_IPS") ?: "31.133.220.8")
                            .split(',').map(String::trim).filter(String::isNotEmpty).toSet(),
                        enforceWebhookIp = bool("HELEKET_ENFORCE_WEBHOOK_IP", true)
                    )
                )
            }

            return ServerConfig(
                port = int("PORT", 8080),
                providers = providers,
                rateLimit = RateLimitConfig(
                    perMinute = int("RATE_LIMIT_PER_MINUTE", 20),
                    perDay = int("RATE_LIMIT_PER_DAY", 500)
                ),
                translatorRateLimit = RateLimitConfig(
                    perMinute = int("RATE_LIMIT_TRANSLATOR_PER_MINUTE", 60),
                    perDay = int("RATE_LIMIT_PER_DAY", 500)
                ),
                yandexMusicKey = com.omnix.server.music.MusicKey.parse(str("YANDEX_MUSIC_TOKEN")),
                circuitBreaker = CircuitBreakerConfig(
                    failureThreshold = int("CB_FAILURE_THRESHOLD", 3),
                    openCooldownMs = long("CB_OPEN_COOLDOWN_MS", 60_000),
                    halfOpenSuccessesToClose = int("CB_HALF_OPEN_SUCCESSES", 1)
                ),
                executionPolicy = ExecutionPolicyConfig(
                    // CR-06: defaults подобраны так, чтобы worst-case
                    // (2 провайдера × 10s timeout + backoff) ≤ ~21 с, что
                    // укладывается в серверный deadline 28 с.
                    maxProviderAttempts = int("MAX_PROVIDER_ATTEMPTS", 2),
                    maxRetriesPerProvider = int("MAX_RETRIES_PER_PROVIDER", 0),
                    retryBackoffMs = long("RETRY_BACKOFF_MS", 200)
                ),
                concurrency = ConcurrencyConfig(
                    maxInFlight = int("OMNIX_MAX_IN_FLIGHT", 128),
                    maxAiInFlight = int("OMNIX_MAX_AI_IN_FLIGHT", 32),
                    maxSttInFlight = int("OMNIX_MAX_STT_IN_FLIGHT", 8),
                    maxSearchInFlight = int("OMNIX_MAX_SEARCH_IN_FLIGHT", 16),
                    busyRetryAfterSeconds = int("OMNIX_BUSY_RETRY_AFTER_SECONDS", 3)
                ),
                validation = ValidationConfig(
                    maxTextLength = int("MAX_TEXT_LENGTH", 8_000),
                    maxBodyBytes = long("MAX_BODY_BYTES", 40 * 1024),
                    maxImageBodyBytes = long("MAX_IMAGE_BODY_BYTES", 4L * 1024 * 1024),
                    maxDocumentBodyBytes = long("MAX_DOCUMENT_BODY_BYTES", 10L * 1024 * 1024)
                ),
                privacy = PrivacyPolicyConfig(
                    allowPrivate = bool("ALLOW_PRIVATE_CLOUD", false),
                    allowSensitive = bool("ALLOW_SENSITIVE_CLOUD", false)
                ),
                generation = AiGenerationConfig(
                    maxTokens = int("AI_MAX_TOKENS", 512),
                    chatMaxTokens = int("AI_CHAT_MAX_TOKENS", 1_500),
                    temperature = str("AI_TEMPERATURE")?.toDoubleOrNull() ?: 0.6,
                    freeTierGeminiModel = (str("GEMINI_FREE_MODEL") ?: DEFAULT_FREE_TIER_GEMINI_MODEL)
                        .takeIf { it.isNotBlank() && it != "-" },
                    paidClaudeModel = (str("ANTHROPIC_PAID_MODEL") ?: AiGenerationConfig.DEFAULT_PAID_CLAUDE_MODEL)
                        .takeIf { it.isNotBlank() && it != "-" },
                    commandGroqModel = (str("GROQ_COMMAND_MODEL") ?: AiGenerationConfig.DEFAULT_COMMAND_GROQ_MODEL)
                        .takeIf { it.isNotBlank() && it != "-" },
                    memoryGroqModel = (str("GROQ_MEMORY_MODEL") ?: AiGenerationConfig.DEFAULT_MEMORY_GROQ_MODEL)
                        .takeIf { it.isNotBlank() && it != "-" }
                ),
                deployment = deployment,
                pro = ProTierConfig(
                    monthlyBudgetUsd = str("PRO_MONTHLY_BUDGET_USD")?.toDoubleOrNull() ?: 0.0,
                    downgradeAtPercent = int("PRO_DOWNGRADE_AT_PERCENT", 90),
                    inputUsdPerMillion = str("PRO_INPUT_USD_PER_MILLION")?.toDoubleOrNull() ?: 4.0,
                    outputUsdPerMillion = str("PRO_OUTPUT_USD_PER_MILLION")?.toDoubleOrNull() ?: 20.0
                ),
                freeKeyProviders = str("AI_FREE_KEYS")
                    ?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)
                    ?.map { ProviderId.valueOf(it.uppercase()) }?.toSet() ?: emptySet(),
                licenseSubsystem = licenseSubsystem,
                adminAccountIds = com.omnix.server.admin.AdminModelAccess.parseAccountIds(str("ADMIN_ACCOUNT_IDS")),
                clipPairs = com.omnix.server.clip.ClipPairConfig(
                    maxPairsPerAccount = int(
                        "CLIP_MAX_PAIRS_PER_ACCOUNT",
                        com.omnix.server.clip.ClipPairConfig.DEFAULT_MAX_PAIRS_PER_ACCOUNT
                    ),
                    pairRequired = bool("CLIP_PAIR_REQUIRED", true),
                    maxRecoveriesPerDay = int(
                        "CLIP_MAX_RECOVERIES_PER_DAY",
                        com.omnix.server.clip.ClipPairConfig.DEFAULT_MAX_RECOVERIES_PER_DAY
                    )
                ),
                staticClientTokens = tokens
            )
        }
    }
}

/** Gemini для бесплатного тарифа; переопределяется GEMINI_FREE_MODEL («-» — выключить). */
const val DEFAULT_FREE_TIER_GEMINI_MODEL = "gemini-3.5-flash-lite"
