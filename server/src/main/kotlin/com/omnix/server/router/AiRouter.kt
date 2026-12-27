package com.omnix.server.router

import com.omnix.server.admin.AdminModelAccess
import com.omnix.server.api.AiExecutionRequest
import com.omnix.server.api.ApiErrorCode
import com.omnix.server.api.ApiPrivacyLevel
import com.omnix.server.api.ApiRequestSource
import com.omnix.server.api.isService
import com.omnix.server.auth.AuthenticatedClient
import com.omnix.server.config.AiGenerationConfig
import com.omnix.server.config.PrivacyPolicyConfig
import com.omnix.server.config.ValidationConfig
import com.omnix.server.cost.AnswerCostEstimator
import com.omnix.server.cost.QuestionDifficulty
import com.omnix.server.license.AiBudgetGate
import com.omnix.server.license.AiLeft
import com.omnix.server.license.AiPrices
import com.omnix.server.license.ClaudeAllowance
import com.omnix.server.license.PersonalAllowance
import com.omnix.server.license.PlanCatalog
import com.omnix.server.license.PlanFeature
import com.omnix.server.license.PlanQuotaGate
import com.omnix.server.license.ProBudgetGuard
import com.omnix.server.observability.LogSanitizer
import com.omnix.server.observability.Metrics
import com.omnix.server.observability.StructuredLogger
import com.omnix.server.provider.ManagerOutcome
import com.omnix.server.provider.ProviderFailureKind
import com.omnix.server.provider.ProviderId
import com.omnix.server.provider.ProviderManager
import com.omnix.server.provider.ProviderRequest
import com.omnix.server.provider.ProviderRequirements
import com.omnix.server.privacy.PrivacyContent
import com.omnix.server.privacy.PromptPrivacyClassifier
import com.omnix.server.privacy.ServerPrivacyClassifier
import com.omnix.server.usage.AiUsageRecord
import com.omnix.server.usage.AsyncUsageTracker
import com.omnix.server.usage.TimedTokens
import com.omnix.server.usage.UsageLimitResult
import com.omnix.server.usage.UsageRepository
import java.time.Instant

/** Rough characters-per-token ratio used only when a provider reports no token usage. */
private const val APPROX_CHARS_PER_TOKEN = 4

/** Сложный вопрос платного тарифа: Claude Opus, затем запасные каналы. */
private val PRO_CHAIN = listOf(ProviderId.ANTHROPIC, ProviderId.GEMINI, ProviderId.GROQ)

/**
 * Перевод: сначала Gemini Flash-Lite. На бесплатном Groq у gpt-oss-120b всего 100 запросов
 * в сутки (17.12): разговор через переводчика съедал их за полчаса, и голосовой ассистент
 * оставался без модели. Lite переводит идиомы и имена не хуже, отвечает за полсекунды.
 */
private val TRANSLATE_CHAIN = listOf(ProviderId.GEMINI, ProviderId.GROQ, ProviderId.OPENROUTER)

/** Перевод платного тарифа — Claude Haiku: часовой разговор иначе съел бы всю бесплатную норму Gemini за день. */
private val PAID_TRANSLATE_CHAIN = listOf(ProviderId.ANTHROPIC) + TRANSLATE_CHAIN

/** Проверка команды телефона: человек ждёт, поэтому сначала быстрая модель Groq, затем Flash-Lite. */
private val COMMAND_CHAIN = listOf(ProviderId.GROQ, ProviderId.GEMINI)

/** Дольше телефон не ждёт и выполняет команду сам: искать ответ дальше незачем. */
private const val COMMAND_DEADLINE_MS = 6_000L

/** Просьба к памяти: модель Groq со своим суточным счётчиком точнее находит слова, Flash-Lite — запасная. */
private val MEMORY_CHAIN = listOf(ProviderId.GROQ, ProviderId.GEMINI)
private const val MEMORY_DEADLINE_MS = 8_000L

/** Сильная модель думает перед ответом; после неё запасной ещё успевает в серверные 28 секунд. */
private const val STRONG_TIMEOUT_MS = 19_000L

/** Кому отвечает бесплатный тариф: Claude в этот список не входит. */
private val FLASH_PROVIDERS: Set<ProviderId> = ProviderId.entries.toSet() - ProviderId.ANTHROPIC

/** Результат работы роутера — уже нормализован для отдачи клиенту. */
/** Сильной модели на тарифе нет: клиент предложит обычный ответ. */
const val QUOTA_SCOPE_PRO = "pro"

/** Кончились проверки команд на сегодня. */
const val QUOTA_SCOPE_FLASH = "flash"

/** Кончилась порция ИИ (AiBudgetGate: 5 часов, сутки, неделя или месяц); когда откроется — Retry-After. */
const val QUOTA_SCOPE_BUDGET = "budget"

sealed class RouterResult {
    data class Success(
        val text: String,
        val requestId: String,
        /** Только для админа (тест моделей); обычному клиенту — null. */
        val provider: String? = null,
        val model: String? = null,
        /** Фактический уровень ответа: "pro" — ответила сильная модель, иначе "flash". */
        val tier: String = "flash",
        /** Остаток порции после ответа; null — у клиента нет бюджета. */
        val aiLeft: AiLeft? = null
    ) : RouterResult()
    data class Failure(
        val code: ApiErrorCode,
        val requestId: String,
        /** QUOTA_EXCEEDED: через сколько секунд квота обновится (заголовок Retry-After). */
        val retryAfterSeconds: Long? = null,
        /** QUOTA_EXCEEDED: какая корзина кончилась — "pro" или "flash" (заголовок X-Quota-Scope). */
        val quotaScope: String? = null
    ) : RouterResult()
}

/**
 * AI Router (пункт 9 ТЗ).
 *
 * Ответственность:
 *  1. валидация запроса;
 *  2. применение privacy-политики;
 *  3. определение требований к провайдеру;
 *  4. делегирование в [ProviderManager];
 *  5. нормализация ошибок провайдеров в коды API;
 *  6. usage tracking.
 *
 * Внутри НЕТ ни строчки provider-specific HTTP-кода — это принципиально
 * (пункт 9 ТЗ): роутер знает «какая стратегия», менеджер знает «какие
 * провайдеры», провайдер знает «какой HTTP».
 */
class AiRouter(
    private val providerManager: ProviderManager,
    private val usageRepository: UsageRepository? = null,
    private val usageTracker: AsyncUsageTracker? = null,
    private val validation: ValidationConfig,
    private val privacyPolicy: PrivacyPolicyConfig,
    private val generation: AiGenerationConfig,
    private val logger: StructuredLogger,
    private val metrics: Metrics,
    private val privacyClassifier: ServerPrivacyClassifier = PromptPrivacyClassifier,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Квоты тарифа в штуках; null = гейт отключён (тесты без квот). */
    private val planQuotaGate: PlanQuotaGate? = null,
    /** Тест моделей админом; null = админов нет, поле запроса игнорируется. */
    private val adminAccess: AdminModelAccess? = null,
    /** Предохранитель общего бюджета на Claude; null = без понижения по бюджету. */
    private val proBudgetGuard: ProBudgetGuard? = null,
    /** Месячный бюджет ИИ на человека в деньгах; null = без бюджета (тесты). */
    private val aiBudgetGate: AiBudgetGate? = null,
    /** Поставщики с бесплатными ключами: они отвечают, когда бюджет человека кончился. */
    private val freeKeyProviders: Set<ProviderId> = emptySet()
) {
    init {
        require(usageRepository != null || usageTracker != null) {
            "AiRouter requires at least one of usageRepository or usageTracker"
        }
    }

    suspend fun execute(
        request: AiExecutionRequest,
        client: AuthenticatedClient,
        requestId: String,
        deadlineEpochMs: Long? = null
    ): RouterResult {
        // Места квоты и отложенные деньги этого запроса освобождаются при любом исходе: ответ
        // записан в usage или запрос не удался.
        val held = mutableListOf<PlanFeature>()
        val money = aiBudgetGate?.hold(client)
        try {
            return executeWithQuota(request, client, requestId, deadlineEpochMs, held, money)
        } finally {
            held.forEach { planQuotaGate?.release(client, it) }
            money?.release()
        }
    }

    private suspend fun executeWithQuota(
        request: AiExecutionRequest,
        client: AuthenticatedClient,
        requestId: String,
        deadlineEpochMs: Long?,
        held: MutableList<PlanFeature>,
        money: AiBudgetGate.Hold?
    ): RouterResult {
        val startedAt = clock()
        metrics.recordRequest()

        // ------------------------------------------------------- 1. Валидация
        val validationError = validate(request)
        if (validationError != null) {
            logger.warn(
                "request validation failed",
                "requestId" to requestId,
                "clientId" to client.clientId,
                "code" to validationError.name
            )
            metrics.recordFailure()
            recordUsage(requestId, client, null, null, clock() - startedAt, null, request, 0, validationError.name)
            return RouterResult.Failure(validationError, requestId)
        }

        // AR-05: быстрый in-memory precheck лимитов (tokens/cost/requests).
        // PostgresRateLimiter остаётся authoritative по perMinute/perDay
        // request-лимиту; эта проверка дополняет его token/cost счётчиками.
        if (usageTracker != null) {
            when (val limit = usageTracker.preflight(client.clientId)) {
                is UsageLimitResult.Limited -> {
                    logger.warn(
                        "usage limit exceeded",
                        "requestId" to requestId,
                        "clientId" to client.clientId,
                        "scope" to limit.scope,
                        "retryAfter" to limit.retryAfterSeconds.toString()
                    )
                    recordUsage(requestId, client, null, null, clock() - startedAt, null, request, 0, "USAGE_LIMIT_${limit.scope.uppercase()}")
                    // Суточный лимит — это исчерпанная квота до полуночи UTC, а не «подождите
                    // немного»: клиент показывает, когда лимит обновится (аудит 13.12).
                    return RouterResult.Failure(
                        ApiErrorCode.QUOTA_EXCEEDED,
                        requestId,
                        retryAfterSeconds = limit.retryAfterSeconds,
                        quotaScope = QUOTA_SCOPE_BUDGET
                    )
                }
                UsageLimitResult.Allowed -> Unit
            }
        }

        val pinned = pinnedProvider(request, client, requestId)

        // Кто ответит: решают тариф, остаток порции человека и сложность вопроса. Админский pin
        // провайдера обходит уровни: это тест конкретной модели, а не продуктовый запрос.
        // Отклонённые здесь запросы не пишутся в usage и ничего не тратят.
        val systemPrompt = buildSystemPrompt(request)
        val plan = if (pinned != null) {
            AnswerPlan()
        } else {
            planAnswer(request, client, requestId, systemPrompt.length, money)
        }
        if (plan.refusal != null) {
            metrics.recordFailure()
            return plan.refusal
        }
        val basic = plan.level == AnswerLevel.BASIC
        val servePro = plan.level == AnswerLevel.STRONG
        if (basic) held += PlanFeature.BASIC_AI

        // Команды телефона считаются штуками, вопросы — деньгами (выше).
        if (planQuotaGate != null && !basic) {
            val feature = quotaFeature(request.source)
            when (val quota = planQuotaGate.acquire(client, feature)) {
                is PlanQuotaGate.Verdict.Limited -> {
                    logQuota("plan quota exceeded", client, requestId, feature, quota)
                    metrics.recordFailure()
                    return RouterResult.Failure(
                        ApiErrorCode.QUOTA_EXCEEDED,
                        requestId,
                        retryAfterSeconds = quota.retryAfterSeconds,
                        quotaScope = QUOTA_SCOPE_FLASH
                    )
                }
                PlanQuotaGate.Verdict.Allowed -> held += feature
            }
        }

        // -------------------------------------------------- 2. Privacy policy
        // Вторая линия защиты: сервер не доверяет клиентской метке NORMAL.
        // Явный уровень усиливается локальной классификацией текста и никогда
        // не понижается автоматически.
        val relatedForClassification = buildList {
            addAll(request.history.map { it.content })
            request.systemContext?.let { add(it) }
            // Файлы проверяются наравне с текстом: приватное в документе не должно уйти незаметно.
            addAll(request.attachments.map { it.text })
            addAll(request.documents.map { it.fallbackText }.filter { it.isNotBlank() })
        }
        val automaticPrivacy = PromptPrivacyClassifier.classifySafely(
            content = PrivacyContent(
                text = request.text,
                relatedContent = relatedForClassification
            ),
            classifier = privacyClassifier
        )
        val effectivePrivacy = PromptPrivacyClassifier.effective(
            declared = request.privacyLevel,
            automatic = automaticPrivacy
        )
        if (!isPrivacyAllowed(effectivePrivacy, request.cloudExplicitlyAllowed)) {
            logger.warn(
                "privacy policy blocked cloud execution",
                "requestId" to requestId,
                "clientId" to client.clientId,
                "privacyLevel" to effectivePrivacy.name,
                "declaredPrivacyLevel" to request.privacyLevel.name,
                "privacyReasons" to automaticPrivacy.reasons.joinToString("|") { it.name }
            )
            metrics.recordFailure()
            metrics.recordPrivacyBlocked()
            recordUsage(
                requestId, client, null, null, clock() - startedAt, null, request, 0,
                ApiErrorCode.PRIVACY_POLICY_VIOLATION.name
            )
            return RouterResult.Failure(ApiErrorCode.PRIVACY_POLICY_VIOLATION, requestId)
        }

        // ------------------------------------------------ 3. Execution policy
        // --------------------------------------- 3.5 Cost estimation + budget
        // Request → Cost estimation → Budget policy → Provider. Класс
        // детерминирован по форме запроса (без LLM); влияет на веса отбора
        // провайдера и бюджет ответа. Считается ДО менеджера — лог для
        // наблюдаемости стоимости.
        val historyChars = request.history.sumOf { it.content.length }
        val fileChars = request.attachments.sumOf { it.text.length } +
            request.documents.sumOf { it.fallbackText.length }
        val costClass = com.omnix.server.cost.RequestCostEstimator.classify(
            promptChars = request.text.length + fileChars,
            historyChars = historyChars,
            requiresWeb = request.requiresWeb
        ).let { cls ->
            // Вопрос по картинке не бывает «короткой репликой» для самого дешёвого пути.
            if (request.documents.isNotEmpty()) {
                com.omnix.server.cost.CostClass.HARD
            } else if (request.images.isNotEmpty() && cls == com.omnix.server.cost.CostClass.SIMPLE) {
                com.omnix.server.cost.CostClass.MEDIUM
            } else {
                cls
            }
        }
        logger.info(
            "cost estimation",
            "requestId" to requestId,
            "costClass" to costClass.name,
            "approxInputTokens" to com.omnix.server.cost.RequestCostEstimator.approximateInputTokens(
                request.text.length, historyChars, request.systemContext?.length ?: 0
            ).toString()
        )
        val isAdmin = adminAccess?.isAdmin(client.accountId) == true
        // Простой вопрос и перевод платного тарифа — Claude Haiku, пока цел общий бюджет.
        val paidClaude = generation.paidClaudeModel?.takeIf {
            pinned == null && !servePro && !basic && !request.source.isService && isPaid(client.planId) &&
                claudeAllowance() != ClaudeAllowance.NONE
        }
        val requirements = ProviderRequirements(
            requiresWeb = request.requiresWeb,
            requiresVision = request.images.isNotEmpty(),
            requiresDocuments = request.documents.any { it.fallbackText.isBlank() },
            costClass = costClass,
            pinnedProvider = pinned,
            allowedProviders = when {
                pinned != null -> null
                servePro -> PRO_CHAIN.toSet()
                basic -> FLASH_PROVIDERS intersect freeKeyProviders
                paidClaude != null -> FLASH_PROVIDERS + ProviderId.ANTHROPIC
                else -> FLASH_PROVIDERS
            },
            chain = providerChain(request.source, pinned, servePro, paidClaude != null),
            // Бесплатный тариф — Gemini Flash-Lite, платный — Claude; остальные в запасе.
            preferred = when {
                paidClaude != null -> ProviderId.ANTHROPIC
                basic || !isPaid(client.planId) -> ProviderId.GEMINI
                else -> null
            }
        )

        logger.info(
            "ai request accepted",
            "requestId" to requestId,
            "clientId" to client.clientId,
            "source" to request.source.name,
            "privacyLevel" to effectivePrivacy.name,
            "requiresWeb" to request.requiresWeb.toString(),
            // Текст промпта НЕ логируется — только его размер.
            "promptSize" to LogSanitizer.describeText(request.text),
            "images" to request.images.size.toString(),
            "attachments" to request.attachments.size.toString(),
            "documents" to request.documents.size.toString()
        )

        val providerRequest = ProviderRequest(
            requestId = requestId,
            prompt = request.text,
            systemPrompt = systemPrompt,
            history = providerHistory(request, requestId),
            requiresWeb = request.requiresWeb,
            images = request.images.map {
                com.omnix.server.provider.ProviderImage(it.mimeType.trim().lowercase(), it.data)
            },
            attachments = request.attachments.map {
                com.omnix.server.provider.ProviderAttachment(it.name.trim(), it.text, it.kind)
            },
            documents = request.documents.map {
                com.omnix.server.provider.ProviderDocument(
                    com.omnix.server.api.AttachmentValidator.PDF_MIME, it.data, it.name.trim(), it.fallbackText
                )
            },
            // Cost Control: SIMPLE-класс получает урезанный бюджет ответа —
            // короткая реплика не должна платить за длинный вывод.
            maxTokens = when (request.source) {
                ApiRequestSource.CHAT ->
                    com.omnix.server.cost.RequestCostEstimator.chatOutputBudget(costClass, generation.chatMaxTokens)
                // Перевод не урезается по «простоте» фразы: рассуждение gpt-oss тратит те же токены,
                // и урезанный бюджет давал пустой перевод длинной фразы.
                ApiRequestSource.TRANSLATE -> generation.translateMaxTokens
                ApiRequestSource.COMMAND -> generation.commandMaxTokens
                ApiRequestSource.MEMORY -> generation.memoryMaxTokens
                ApiRequestSource.VOICE ->
                    com.omnix.server.cost.RequestCostEstimator.outputBudget(costClass, generation.maxTokens)
            },
            temperature = when (request.source) {
                ApiRequestSource.TRANSLATE -> generation.translateTemperature
                ApiRequestSource.COMMAND, ApiRequestSource.MEMORY -> 0.0
                ApiRequestSource.VOICE, ApiRequestSource.CHAT -> generation.temperature
            },
            // Переводчику и проверке команд важна скорость: рассуждение — минимальное.
            reasoningEffort = when (request.source) {
                ApiRequestSource.TRANSLATE, ApiRequestSource.COMMAND, ApiRequestSource.MEMORY -> "low"
                ApiRequestSource.VOICE, ApiRequestSource.CHAT -> null
            },
            // Бесплатный тариф отвечает на Gemini Flash-Lite (в 4 раза дешевле Flash).
            // Перевод на любом тарифе — тоже Lite: быстрее, а квота у Flash меньше.
            modelOverride = generation.freeTierGeminiModel
                ?.takeIf { pinned == null && !servePro && (basic || servesLite(request.source, client.planId)) },
            quickModel = generation.freeTierGeminiModel,
            claudeModel = paidClaude,
            claudeTimeoutMs = STRONG_TIMEOUT_MS.takeIf { servePro },
            smallGroqModel = when (request.source) {
                ApiRequestSource.COMMAND -> generation.commandGroqModel
                ApiRequestSource.MEMORY -> generation.memoryGroqModel
                else -> null
            }?.takeIf { pinned == null },
            jsonAnswer = request.source == ApiRequestSource.MEMORY,
            // CR-06: прокидываем общий deadline до менеджера провайдеров,
            // чтобы он мог делать early-out между fallback'ами и подрезать
            // per-provider timeout оставшимся бюджетом.
            deadlineEpochMs = when (request.source) {
                ApiRequestSource.COMMAND -> minOf(deadlineEpochMs ?: Long.MAX_VALUE, startedAt + COMMAND_DEADLINE_MS)
                ApiRequestSource.MEMORY -> minOf(deadlineEpochMs ?: Long.MAX_VALUE, startedAt + MEMORY_DEADLINE_MS)
                else -> deadlineEpochMs
            }
        )

        // ----------------------------------------------- 4. Provider Manager
        val outcome = providerManager.execute(providerRequest, requirements)
        val totalLatency = clock() - startedAt

        return when (outcome) {
            is ManagerOutcome.Success -> {
                // Сильной клиент видит только ответ самой сильной модели: запасной канал — обычный ответ.
                val servedPro = servePro && outcome.providerId == ProviderId.ANTHROPIC
                metrics.recordSuccess(outcome.totalTokens)
                // Feed the in-memory daily caps (requests / tokens / cost) that preflight()
                // reads at the top of execute(). Without this call the counters stay at zero
                // and those caps can never trigger (audit finding OMX-003). Token counts the
                // provider did not report are approximated from the text sizes.
                usageTracker?.accountFor(
                    clientId = client.clientId,
                    inputTokens = outcome.inputTokens
                        ?: com.omnix.server.cost.RequestCostEstimator.approximateInputTokens(
                            request.text.length, historyChars, request.systemContext?.length ?: 0
                        ),
                    outputTokens = outcome.outputTokens ?: (outcome.text.length / APPROX_CHARS_PER_TOKEN).toLong(),
                    providerCostPer1k = null
                )
                val bucket = when {
                    servedPro -> PlanFeature.PRO_AI
                    basic -> PlanFeature.BASIC_AI
                    else -> quotaFeature(request.source)
                }
                // Gemini с поиском Google платит за сам поиск: метка в модели, бюджет добавит его цену.
                val billedModel = if (request.requiresWeb && outcome.providerId == ProviderId.GEMINI) {
                    AiPrices.withSearch(outcome.model)
                } else {
                    outcome.model
                }
                recordUsage(
                    requestId = requestId,
                    client = client,
                    provider = outcome.providerId.name,
                    model = billedModel,
                    latencyMs = totalLatency,
                    tokens = Triple(outcome.inputTokens, outcome.outputTokens, outcome.totalTokens),
                    request = request,
                    responseChars = outcome.text.length,
                    errorCode = null,
                    bucket = bucket
                )
                logger.info(
                    "ai request completed",
                    "requestId" to requestId,
                    "clientId" to client.clientId,
                    "provider" to outcome.providerId.name,
                    "model" to outcome.model,
                    "latencyMs" to totalLatency.toString(),
                    "totalTokens" to (outcome.totalTokens?.toString() ?: "-"),
                    "status" to "success"
                )
                RouterResult.Success(
                    text = outcome.text,
                    requestId = requestId,
                    provider = if (isAdmin) outcome.providerId.name else null,
                    model = if (isAdmin) outcome.model else null,
                    tier = if (servedPro) "pro" else "flash",
                    aiLeft = leftAfter(
                        plan.allowance,
                        client,
                        TimedTokens(
                            at = Instant.ofEpochMilli(clock()),
                            provider = outcome.providerId.name,
                            model = billedModel,
                            inputTokens = outcome.inputTokens ?: 0,
                            outputTokens = outcome.outputTokens ?: 0,
                            feature = bucket.key
                        )
                    )
                )
            }

            is ManagerOutcome.Failure -> {
                val code = mapFailure(outcome)
                metrics.recordFailure()
                recordUsage(
                    requestId = requestId,
                    client = client,
                    provider = outcome.attempted.lastOrNull()?.name,
                    model = null,
                    latencyMs = totalLatency,
                    tokens = null,
                    request = request,
                    responseChars = 0,
                    errorCode = code.name
                )
                logger.error(
                    "ai request failed",
                    "requestId" to requestId,
                    "clientId" to client.clientId,
                    "attemptedProviders" to outcome.attempted.joinToString("|") { it.name },
                    "errorCode" to code.name,
                    "latencyMs" to totalLatency.toString(),
                    "status" to "failure"
                )
                RouterResult.Failure(code, requestId)
            }
        }
    }

    private enum class AnswerLevel {
        /** Сильная модель: сложный вопрос или просьба человека. */
        STRONG,

        /** Обычная модель тарифа. */
        ORDINARY,

        /** Порция кончилась: простой ответ на бесплатном ключе. */
        BASIC
    }

    private class AnswerPlan(
        val level: AnswerLevel = AnswerLevel.ORDINARY,
        /** Остаток до ответа; null — у клиента нет бюджета. */
        val allowance: PersonalAllowance? = null,
        val refusal: RouterResult.Failure? = null
    )

    /**
     * Деньги на ответ откладываются до вопроса к модели, по оценке. Не хватает на сильную модель —
     * отвечает обычная, кончилась порция — простые ответы на бесплатных ключах: отказ только в конце.
     */
    private suspend fun planAnswer(
        request: AiExecutionRequest,
        client: AuthenticatedClient,
        requestId: String,
        systemPromptChars: Int,
        money: AiBudgetGate.Hold?
    ): AnswerPlan {
        val asksStrong = asksStrong(request)
        if (asksStrong) {
            val verdict = planQuotaGate?.check(client, PlanFeature.PRO_AI)
            if (verdict is PlanQuotaGate.Verdict.Limited) {
                logQuota("strong model is not in the plan", client, requestId, PlanFeature.PRO_AI, verdict)
                return AnswerPlan(refusal = quotaRefusal(requestId, verdict.retryAfterSeconds, QUOTA_SCOPE_PRO))
            }
        }
        val strong = (asksStrong || seemsHard(request, client)) && claudeAllowance() == ClaudeAllowance.FULL
        val level = if (strong) AnswerLevel.STRONG else AnswerLevel.ORDINARY
        // Команды проверяются на бесплатных ключах, у них свой счётчик: порция ни при чём.
        if (money == null || aiBudgetGate == null || (request.source.isService && servedForFree(COMMAND_CHAIN))) {
            return AnswerPlan(level)
        }

        val inputTokens = AnswerCostEstimator.inputTokens(request, systemPromptChars)
        val ordinaryUsd = AnswerCostEstimator.ordinaryUsd(AiPrices.ordinary(inputTokens), inputTokens)
        val strongUsd = AnswerCostEstimator.strongUsd(aiBudgetGate.prices.strong, inputTokens)
        money.keep(if (strong) strongUsd else ordinaryUsd)
        val allowance = money.allowance() ?: return AnswerPlan(level)
        if (strong && allowance.fitsStrong(strongUsd)) return AnswerPlan(level, allowance)
        money.keep(ordinaryUsd)

        val verdict = aiBudgetGate.verdict(allowance, client.planId)
        val exhausted = verdict as? AiBudgetGate.Verdict.Exhausted
        if ((exhausted != null || ordinaryUsd > allowance.leftUsd) && canAnswerForFree(request) &&
            planQuotaGate?.acquire(client, PlanFeature.BASIC_AI) == PlanQuotaGate.Verdict.Allowed
        ) {
            money.release()
            return AnswerPlan(AnswerLevel.BASIC, allowance)
        }
        if (exhausted == null) return AnswerPlan(AnswerLevel.ORDINARY, allowance)
        logger.warn(
            "ai budget exhausted",
            "requestId" to requestId,
            "clientId" to client.clientId,
            "planId" to (client.planId ?: "free"),
            "window" to exhausted.window.key,
            "spentUsd" to "%.4f".format(java.util.Locale.US, exhausted.spentUsd),
            "budgetUsd" to "%.4f".format(java.util.Locale.US, exhausted.budgetUsd),
            "retryAfter" to exhausted.retryAfterSeconds.toString()
        )
        return AnswerPlan(refusal = quotaRefusal(requestId, exhausted.retryAfterSeconds, QUOTA_SCOPE_BUDGET))
    }

    private fun quotaRefusal(requestId: String, retryAfterSeconds: Long, scope: String) = RouterResult.Failure(
        ApiErrorCode.QUOTA_EXCEEDED,
        requestId,
        retryAfterSeconds = retryAfterSeconds,
        quotaScope = scope
    )

    /** Человек сам выбрал сильную модель. Перевод и служебные запросы ею не отвечают. */
    private fun asksStrong(request: AiExecutionRequest): Boolean =
        isQuestion(request.source) && request.tier?.trim()?.equals("pro", ignoreCase = true) == true

    /** Модель выбирает сервер (уровень не задан), тариф платный, а вопрос сложный. */
    private fun seemsHard(request: AiExecutionRequest, client: AuthenticatedClient): Boolean =
        request.tier.isNullOrBlank() && isPaid(client.planId) && QuestionDifficulty.isHard(request)

    /** Остаток после [answer]; ответ ещё не записан в базу, поэтому его цена добавляется здесь. */
    private suspend fun leftAfter(before: PersonalAllowance?, client: AuthenticatedClient, answer: TimedTokens): AiLeft? {
        if (before == null || aiBudgetGate == null) return null
        return aiBudgetGate.left(
            before.after(aiBudgetGate.costUsd(answer, client.planId)),
            client.planId,
            strongAvailable = claudeAllowance() == ClaudeAllowance.FULL
        )
    }

    private fun logQuota(
        message: String,
        client: AuthenticatedClient,
        requestId: String,
        feature: PlanFeature,
        verdict: PlanQuotaGate.Verdict.Limited
    ) = logger.warn(
        message,
        "requestId" to requestId,
        "clientId" to client.clientId,
        "planId" to (client.planId ?: "free"),
        "feature" to feature.key,
        "used" to verdict.used.toString(),
        "limit" to verdict.limit.toString(),
        "retryAfter" to verdict.retryAfterSeconds.toString()
    )

    /** Кого и в каком порядке спрашивать; null — порядок выбирает менеджер провайдеров. */
    private fun providerChain(
        source: ApiRequestSource,
        pinned: ProviderId?,
        servePro: Boolean,
        paidClaude: Boolean
    ): List<ProviderId>? =
        when {
            pinned != null -> null
            servePro -> PRO_CHAIN
            source == ApiRequestSource.TRANSLATE -> if (paidClaude) PAID_TRANSLATE_CHAIN else TRANSLATE_CHAIN
            source == ApiRequestSource.COMMAND -> COMMAND_CHAIN
            source == ApiRequestSource.MEMORY -> MEMORY_CHAIN
            else -> null
        }

    /** Корзина учёта: голос, чат и служебные запросы телефона записываются раздельно. */
    private fun quotaFeature(source: ApiRequestSource): PlanFeature = when (source) {
        ApiRequestSource.VOICE -> PlanFeature.VOICE_AI
        ApiRequestSource.COMMAND, ApiRequestSource.MEMORY -> PlanFeature.COMMAND_AI
        ApiRequestSource.CHAT, ApiRequestSource.TRANSLATE -> PlanFeature.BASE_AI
    }

    private fun servesLite(source: ApiRequestSource, planId: String?): Boolean =
        source == ApiRequestSource.TRANSLATE || source.isService || !isPaid(planId)

    private fun isPaid(planId: String?): Boolean =
        PlanCatalog.forPlanId(planId ?: PlanCatalog.FREE).strongModel

    private fun isQuestion(source: ApiRequestSource): Boolean =
        source == ApiRequestSource.VOICE || source == ApiRequestSource.CHAT

    private fun servedForFree(chain: List<ProviderId>): Boolean = freeKeyProviders.containsAll(chain)

    /** Без общего предохранителя (тесты) Claude не ограничен. */
    private suspend fun claudeAllowance(): ClaudeAllowance = proBudgetGuard?.allowance() ?: ClaudeAllowance.FULL

    /**
     * Можно ли ответить, не потратив ни цента: вопрос голосом или в чате, без поиска Google
     * (он платный и на бесплатном ключе). Команды телефон выполнит сам, перевод умеет без сети.
     */
    private fun canAnswerForFree(request: AiExecutionRequest): Boolean =
        freeKeyProviders.isNotEmpty() && !request.requiresWeb && isQuestion(request.source)

    /**
     * Провайдер, закреплённый админом за запросом (тест моделей); null — обычный
     * выбор сервера. Просьба не-админа логируется и игнорируется.
     */
    private fun pinnedProvider(
        request: AiExecutionRequest,
        client: AuthenticatedClient,
        requestId: String
    ): ProviderId? = when (val pin = adminAccess?.pin(request.adminProvider, client.accountId)) {
        is AdminModelAccess.Pin.Pinned -> {
            logger.info(
                "admin pinned provider",
                "requestId" to requestId,
                "clientId" to client.clientId,
                "provider" to pin.provider.name
            )
            pin.provider
        }
        is AdminModelAccess.Pin.Ignored -> {
            logger.warn(
                "admin provider request ignored",
                "requestId" to requestId,
                "clientId" to client.clientId,
                "reason" to pin.reason
            )
            null
        }
        AdminModelAccess.Pin.None, null -> {
            if (adminAccess == null && request.adminProvider != null) {
                logger.warn(
                    "admin provider request ignored",
                    "requestId" to requestId,
                    "clientId" to client.clientId,
                    "reason" to "admin access not configured"
                )
            }
            null
        }
    }

    private fun validate(request: AiExecutionRequest): ApiErrorCode? = when {
        request.text.isBlank() -> ApiErrorCode.INVALID_REQUEST
        // Слишком длинный текст — это 413 PAYLOAD_TOO_LARGE, а не «некорректный запрос»:
        // приложение тогда говорит «Запрос слишком длинный» (аудит 13.12).
        request.text.length > validation.maxTextLength -> ApiErrorCode.PAYLOAD_TOO_LARGE
        // Клиентский контекст валидируется наравне с основным текстом,
        // иначе он стал бы способом обойти лимит размера.
        (request.systemContext?.length ?: 0) > validation.maxSystemContextLength ->
            ApiErrorCode.PAYLOAD_TOO_LARGE
        // CR-03: длинное сообщение истории не валит запрос, а обрезается до того же предела
        // (providerHistory). Раньше один длинный ответ в истории ломал весь разговор.
        // Пустые сообщения и неизвестные роли не валят запрос: их отбрасывает
        // сборка ProviderRequest. Раньше один красный пузырь ошибки (role
        // "error") в истории ломал разговор: каждый следующий запрос получал
        // INVALID_REQUEST (v344, 2026-10-22).
        // Картинки: тип, размер и сигнатура файла.
        else -> com.omnix.server.api.ImageValidator.validate(request.images, validation)
            ?: com.omnix.server.api.AttachmentValidator.validate(request.attachments, request.documents, validation)
    }

    /**
     * История для провайдера: только user/assistant/system с непустым текстом.
     * Остальное (например, клиентская роль "error") отбрасывается с warning —
     * опечатка в истории не повод отказывать во всём ответе.
     */
    private fun providerHistory(request: AiExecutionRequest, requestId: String) =
        request.history.mapNotNull { msg ->
            val role = normalizeRole(msg.role)
            if (role == null || msg.content.isBlank()) {
                logger.warn(
                    "history message dropped",
                    "requestId" to requestId,
                    "role" to LogSanitizer.describeText(msg.role)
                )
                null
            } else {
                val content = if (msg.content.length > validation.maxTextLength) {
                    logger.warn(
                        "history message truncated",
                        "requestId" to requestId,
                        "chars" to msg.content.length.toString()
                    )
                    msg.content.take(validation.maxTextLength)
                } else {
                    msg.content
                }
                com.omnix.server.provider.ProviderMessage(role = role, content = content)
            }
        }

    /**
     * CR-03/16: приводит клиентскую роль к каноническому виду
     * (user/assistant/system). Gemini "model" мапится в assistant, и наоборот.
     */
    private fun normalizeRole(raw: String): String? = when (raw.trim().lowercase()) {
        "user" -> "user"
        "assistant", "model" -> "assistant"
        "system" -> "system"
        else -> null
    }

    /**
     * Базовый system prompt сервера ДОПОЛНЯЕТСЯ клиентским контекстом,
     * а не заменяется им: правила ассистента остаются под контролем сервера.
     */
    private fun buildSystemPrompt(request: AiExecutionRequest): String {
        // Голос и чат — разные правила ответа: голос короткий и без разметки,
        // чат развёрнутый и с markdown.
        // Переводчик получает роль переводчика, а не ассистента: с ролью ассистента модель
        // отвечала на фразу вместо перевода, пересказывала и добавляла markdown (17.12).
        val base = when (request.source) {
            ApiRequestSource.CHAT -> generation.chatSystemPrompt
            ApiRequestSource.TRANSLATE -> generation.translateSystemPrompt
            ApiRequestSource.COMMAND -> generation.commandSystemPrompt
            ApiRequestSource.MEMORY -> generation.memorySystemPrompt
            ApiRequestSource.VOICE -> generation.systemPrompt
        }
        val parts = mutableListOf(base)

        val clientContext = request.systemContext?.trim()
        if (!clientContext.isNullOrEmpty()) {
            parts += clientContext
        }

        return parts.joinToString("\n\n")
    }

    private fun isPrivacyAllowed(
        level: ApiPrivacyLevel,
        cloudExplicitlyAllowed: Boolean
    ): Boolean = when (level) {
        ApiPrivacyLevel.UNKNOWN -> false
        ApiPrivacyLevel.NORMAL -> true
        ApiPrivacyLevel.PRIVATE -> cloudExplicitlyAllowed || privacyPolicy.allowPrivate
        ApiPrivacyLevel.SENSITIVE -> cloudExplicitlyAllowed || privacyPolicy.allowSensitive
    }

    /**
     * Нормализация сбоев провайдеров (пункт 22 ТЗ).
     *
     * Наружу уходит только код из [ApiErrorCode]; ни статусы провайдеров,
     * ни их сообщения клиенту не показываются.
     */
    private fun mapFailure(failure: ManagerOutcome.Failure): ApiErrorCode {
        // Вопрос добрался до сервера так поздно, что ИИ уже не успевал ответить: дело в связи,
        // «ИИ перегружен, попробуйте через минуту» здесь неправда (23.12, медленный VPN).
        if (failure.noCandidates && failure.lastKind == ProviderFailureKind.TIMEOUT) return ApiErrorCode.PROVIDER_TIMEOUT
        if (failure.noCandidates) return ApiErrorCode.ALL_PROVIDERS_UNAVAILABLE

        // Пробовали нескольких и все упали — это ALL_PROVIDERS_UNAVAILABLE.
        if (failure.attempted.size > 1) return ApiErrorCode.ALL_PROVIDERS_UNAVAILABLE

        return when (failure.lastKind) {
            ProviderFailureKind.TIMEOUT -> ApiErrorCode.PROVIDER_TIMEOUT
            // 429 от облачного провайдера (квота ключа) — не вина клиента:
            // для приложения это «ИИ перегружен», а не «вы шлёте слишком часто».
            ProviderFailureKind.RATE_LIMITED,
            ProviderFailureKind.CONNECTION,
            ProviderFailureKind.SERVER_ERROR,
            ProviderFailureKind.NOT_CONFIGURED -> ApiErrorCode.PROVIDER_UNAVAILABLE
            ProviderFailureKind.AUTH,
            ProviderFailureKind.BAD_REQUEST,
            ProviderFailureKind.UNKNOWN -> ApiErrorCode.PROVIDER_ERROR
            null -> ApiErrorCode.ALL_PROVIDERS_UNAVAILABLE
        }
    }

    /** Usage пишется всегда — и на успех, и на ошибку (пункт 32 ТЗ). */
    private suspend fun recordUsage(
        requestId: String,
        client: AuthenticatedClient,
        provider: String?,
        model: String?,
        latencyMs: Long,
        tokens: Triple<Long?, Long?, Long?>?,
        request: AiExecutionRequest,
        responseChars: Int,
        errorCode: String?,
        /** Корзина вместо обычной по источнику: ответ Pro или простой ответ сверх бюджета. */
        bucket: PlanFeature? = null
    ) {
        val record = AiUsageRecord(
            requestId = requestId,
            clientId = client.clientId,
            provider = provider,
            model = model,
            latencyMs = latencyMs,
            inputTokens = tokens?.first,
            outputTokens = tokens?.second,
            totalTokens = tokens?.third,
            success = errorCode == null,
            errorCode = errorCode,
            // Сохраняем только размеры, не сам текст (privacy).
            promptChars = request.text.length,
            responseChars = responseChars,
            timestamp = Instant.ofEpochMilli(clock()),
            feature = (bucket ?: quotaFeature(request.source)).key
        )
        // AR-05: предпочитаем асинхронный pipeline; если он не подключён
        // (тесты/старый wiring), используем синхронный repository.
        if (usageTracker != null) {
            usageTracker.record(record)
        } else {
            // fallback path (should be avoided in production)
            usageRepository?.record(record)
        }
    }
}
