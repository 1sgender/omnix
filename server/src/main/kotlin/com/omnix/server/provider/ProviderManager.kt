package com.omnix.server.provider

import com.omnix.server.config.ExecutionPolicyConfig
import com.omnix.server.config.ProviderConfig
import com.omnix.server.observability.Metrics
import com.omnix.server.observability.StructuredLogger
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/**
 * Требования запроса к провайдеру (пункт 16 ТЗ).
 *
 * @param costClass класс стоимости запроса (Cost Control): влияет на веса
 *        Smart-политики отбора — SIMPLE хочет дешёвого, HARD — лучшего
 *        (см. [com.omnix.server.cost.RequestCostEstimator]). Дефолт MEDIUM
 *        сохраняет прежнее поведение всем существующим вызовам/тестам.
 */
data class ProviderRequirements(
    val requiresWeb: Boolean = false,
    val requiresToolCalling: Boolean = false,
    /** В запросе есть картинки: подходят только провайдеры с vision. */
    val requiresVision: Boolean = false,
    /** PDF без текста (скан): прочесть может только модель с чтением документов. */
    val requiresDocuments: Boolean = false,
    val costClass: com.omnix.server.cost.CostClass = com.omnix.server.cost.CostClass.MEDIUM,
    /**
     * Тест моделей админом: только этот провайдер, без fallback на другие —
     * иначе ответ «модели X» мог бы прийти от модели Y. Политика отбора
     * по-прежнему решает, доступен ли он (выключен/нездоров → нет кандидатов).
     */
    val pinnedProvider: ProviderId? = null,
    /**
     * Уровень ответа: если задан, отбор ограничивается этим набором
     * (Flash исключает Claude, чтобы дорогая модель не включалась сама).
     * null — без ограничений (прежнее поведение).
     */
    val allowedProviders: Set<ProviderId>? = null,
    /**
     * Жёсткий порядок цепочки (Pro: Claude → Gemini → Groq). Провайдеры
     * вне цепочки отбрасываются, остальные идут строго в этом порядке.
     * null — порядок задаёт политика отбора.
     */
    val chain: List<ProviderId>? = null,
    /** Этого провайдера спросить первым, остальные — в порядке политики отбора. С [chain] не нужен. */
    val preferred: ProviderId? = null
)

/**
 * AR-02: политика отбора провайдеров (пункт 15 ТЗ).
 *
 * Политика решает, КАКОЙ порядок провайдеров использовать для данного
 * запроса, опираясь на их [CapabilityProfile], конфигурацию и health.
 *
 * Конкретные стратегии:
 *  - [DefaultProviderSelectionPolicy] — текущая семантика: по здоровью +
 *    приоритету из конфига, с фильтром по обязательным capabilities
 *    (web/toolCalling). Это дефолт и единственная стратегия, которая
 *    используется на проде сегодня;
 *  - в будущем сюда могут добавиться FastestProviderSelectionPolicy,
 *    CheapestProviderSelectionPolicy, BalancedProviderSelectionPolicy без
 *    изменений в [ProviderManager].
 *
 * Execution code (ProviderManager) не привязан к конкретной стратегии —
 * он только вызывает [select].
 */
interface ProviderSelectionPolicy {
    /**
     * @return упорядоченный список кандидатов. Пустой список = нет
     *         подходящего провайдера для запроса.
     */
    fun select(
        providers: List<AiProvider>,
        requirements: ProviderRequirements
    ): List<AiProvider>
}

/**
 * Дефолтная политика отбора: HEALTHY → DEGRADED → по приоритету из конфига.
 *
 * Это та самая логика, что жила в ProviderSelectionPolicy-классе до AR-02;
 * сохранена без изменений семантики.
 */
class DefaultProviderSelectionPolicy(
    private val configs: Map<ProviderId, ProviderConfig>,
    private val health: ProviderHealthTracker,
    /** Control Plane §12: runtime-overrides priority/enabled (admin settings). */
    private val overrides: com.omnix.server.admin.ProviderRuntimeOverrides =
        com.omnix.server.admin.ProviderRuntimeOverrides()
) : ProviderSelectionPolicy {
    override fun select(
        providers: List<AiProvider>,
        requirements: ProviderRequirements
    ): List<AiProvider> = providers
        .asSequence()
        .filter { provider ->
            val cfg = configs[provider.id]
            val runtimeEnabled = overrides.enabled(provider.id)
            cfg != null && cfg.enabled && (runtimeEnabled ?: true) && provider.isConfigured()
        }
        .filter { provider ->
            val caps = provider.capabilities
            (!requirements.requiresWeb || caps.supportsWeb) &&
                (!requirements.requiresToolCalling || caps.supportsToolCalling) &&
                (!requirements.requiresVision || caps.supportsVision) &&
                (!requirements.requiresDocuments || caps.supportsDocuments)
        }
        .filter { health.isAvailable(it.id) }
        .sortedWith(
            compareBy(
                { if (health.status(it.id) == HealthStatus.HEALTHY) 0 else 1 },
                { overrides.priority(it.id) ?: configs[it.id]?.priority ?: Int.MAX_VALUE }
            )
        )
        .toList()
}

/** Итог работы менеджера — уже нормализованный, без деталей провайдера. */
sealed class ManagerOutcome {

    data class Success(
        val providerId: ProviderId,
        val model: String,
        val text: String,
        val inputTokens: Long?,
        val outputTokens: Long?,
        val totalTokens: Long?,
        val providerLatencyMs: Long
    ) : ManagerOutcome()

    /**
     * Все кандидаты исчерпаны.
     * @param lastKind вид последнего сбоя — маппится в код ошибки API.
     * @param attempted какие провайдеры реально пробовались.
     */
    data class Failure(
        val lastKind: ProviderFailureKind?,
        val attempted: List<ProviderId>,
        val noCandidates: Boolean = false
    ) : ManagerOutcome()
}

/**
 * Provider Manager (пункт 11 ТЗ).
 *
 * Отвечает за: registry, отбор, timeout, retry, fallback, health.
 * НЕ содержит HTTP-кода конкретных провайдеров — только оркестрацию.
 *
 * ```
 * AI Router → ProviderManager → [Groq | Gemini | OpenRouter]
 * ```
 */
class ProviderManager(
    private val providers: List<AiProvider>,
    private val configs: Map<ProviderId, ProviderConfig>,
    private val health: ProviderHealthTracker,
    private val policy: ExecutionPolicyConfig,
    private val selectionPolicy: ProviderSelectionPolicy,
    private val logger: StructuredLogger,
    private val metrics: Metrics,
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * Smart Router: измеренные latency/errors/429 (питают
     * SmartProviderSelectionPolicy). Здесь ЕДИНСТВЕННОЕ место, где проходят
     * реальные исходы вызовов провайдеров.
     */
    private val performance: ProviderPerformanceTracker = ProviderPerformanceTracker()
) {

    /** До этого времени вопросы к Gemini идут сразу быстрой модели: основная только что не ответила. */
    @Volatile
    private var mainModelSilentUntil = 0L

    /** Сколько раз подряд она не ответила: с каждым разом отдых вдвое длиннее. */
    @Volatile
    private var mainModelFailures = 0

    suspend fun execute(
        request: ProviderRequest,
        requirements: ProviderRequirements
    ): ManagerOutcome {
        val candidates = selectionPolicy.select(providers, requirements).let { selected ->
            val pinned = requirements.pinnedProvider
            if (pinned == null) selected else selected.filter { it.id == pinned }
        }.let { selected ->
            val allowed = requirements.allowedProviders
            if (allowed == null) selected else selected.filter { it.id in allowed }
        }.let { selected ->
            val chain = requirements.chain
            if (chain == null) {
                selected.sortedBy { it.id != requirements.preferred }
            } else {
                selected.filter { it.id in chain }.sortedBy { chain.indexOf(it.id) }
            }
        }

        if (candidates.isEmpty()) {
            logger.warn(
                "no provider candidates",
                "requestId" to request.requestId,
                "requiresWeb" to requirements.requiresWeb.toString()
            )
            return ManagerOutcome.Failure(lastKind = null, attempted = emptyList(), noCandidates = true)
        }

        val attempted = mutableListOf<ProviderId>()
        var lastKind: ProviderFailureKind? = null

        // Fallback: считаем только реально зарезервированные/вызванные
        // провайдеры. tryAcquire() особенно важен для HALF_OPEN: ровно один
        // конкурентный запрос получает право на пробу после cooldown.
        val maxProviderAttempts = policy.maxProviderAttempts.coerceAtLeast(0)
        for (provider in candidates) {
            if (attempted.size >= maxProviderAttempts) break

            // CR-06: сперва проверяем бюджет. Бюджетный early-out НЕ должен
            // тратить HALF_OPEN-слот провайдера и не должен дёргать
            // health.tryAcquire — мы заранее знаем, что у нас нет шансов
            // дождаться ответа.
            val providerTimeoutMs = configs[provider.id]?.requestTimeoutMs
                ?.coerceAtLeast(1L)
                ?: 30_000L
            val remainingMs = request.deadlineEpochMs?.let { it - clock() }
            // Медленный первый ИИ съедал время, и запасной не запускался, хотя обычно отвечает за 1–2 с
            // (23.12). Полный таймаут не нужен: попытка всё равно обрезается по остатку.
            if (remainingMs != null && remainingMs < minOf(providerTimeoutMs, MIN_ATTEMPT_MS)) {
                logger.warn(
                    "insufficient remaining budget for next provider; failing fast",
                    "requestId" to request.requestId,
                    "provider" to provider.id.name,
                    "remainingMs" to remainingMs.toString(),
                    "providerTimeoutMs" to providerTimeoutMs.toString()
                )
                lastKind = ProviderFailureKind.TIMEOUT
                break
            }

            if (!request.usesSmallModel(provider.id) && !health.tryAcquire(provider.id)) continue

            val asked = if (attempted.isNotEmpty() || clock() < mainModelSilentUntil) request.onQuickModel() else request
            attempted += provider.id

            when (val outcome = executeOrAskQuickModel(provider, asked)) {
                is ManagerOutcome.Success -> return outcome
                is ManagerOutcome.Failure -> {
                    lastKind = outcome.lastKind
                    logger.warn(
                        "provider failed, trying fallback",
                        "requestId" to request.requestId,
                        "provider" to provider.id.name,
                        "failureKind" to (lastKind?.name ?: "UNKNOWN")
                    )
                }
            }
        }

        return ManagerOutcome.Failure(
            lastKind = lastKind,
            attempted = attempted,
            noCandidates = attempted.isEmpty()
        )
    }

    /** Основная модель Gemini не ответила — тот же вопрос быстрой модели, пока человек ещё ждёт. */
    private suspend fun executeOrAskQuickModel(provider: AiProvider, request: ProviderRequest): ManagerOutcome {
        val first = executeWithRetry(provider, request)
        val quick = request.onQuickModel()
        if (provider.id != ProviderId.GEMINI || quick == request) return first
        if (first !is ManagerOutcome.Failure) mainModelFailures = 0
        if (first !is ManagerOutcome.Failure || first.lastKind !in QUICK_MODEL_HELPS) return first
        // Следующие вопросы не должны ждать ту же молчащую модель.
        mainModelSilentUntil = clock() + (MAIN_MODEL_REST_MS shl mainModelFailures.coerceAtMost(MAIN_MODEL_REST_DOUBLINGS))
        mainModelFailures++
        val remainingMs = request.deadlineEpochMs?.let { it - clock() }
        if (remainingMs != null && remainingMs < MIN_ATTEMPT_MS) return first
        logger.warn("main model failed, asking the quick one", "requestId" to request.requestId, "provider" to provider.id.name)
        return executeWithRetry(provider, quick)
    }

    private fun ProviderRequest.onQuickModel(): ProviderRequest =
        if (modelOverride != null || quickModel == null) this else copy(modelOverride = quickModel)

    /**
     * Ограниченный retry у ОДНОГО провайдера (пункт 23 ТЗ).
     *
     * Повторяем только transient-сбои (timeout, connection, 5xx).
     * AUTH / BAD_REQUEST / NOT_CONFIGURED / RATE_LIMITED не ретраятся:
     * повтор ничего не изменит и только потратит время пользователя.
     */
    private suspend fun executeWithRetry(
        provider: AiProvider,
        request: ProviderRequest
    ): ManagerOutcome {
        var lastKind: ProviderFailureKind? = null
        val maxAttempts = 1 + policy.maxRetriesPerProvider.coerceAtLeast(0)

        for (attempt in 1..maxAttempts) {
            val startedAt = clock()

            val result = try {
                // Менеджер обеспечивает timeout независимо от качества
                // реализации провайдера. HTTP-транспорт имеет собственный
                // callTimeout, но fake/будущий SDK-провайдер тоже не должен
                // иметь возможность зависнуть навсегда.
                // CR-06: берём min(per-provider timeout, оставшийся общий
                // deadline), чтобы не стартовать попытку, которая гарантированно
                // истечёт по общему deadline раньше, чем закончится таймаут
                // провайдера.
                val providerTimeoutMs = configs[provider.id]?.requestTimeoutMs
                    ?.let { request.timeoutMs(provider.id, it) }
                    ?.coerceAtLeast(1L)
                    ?: 30_000L
                val remainingMs = request.deadlineEpochMs?.let { it - clock() }
                val effectiveTimeoutMs = when {
                    remainingMs == null -> providerTimeoutMs
                    else -> minOf(providerTimeoutMs, remainingMs).coerceAtLeast(1L)
                }
                withTimeout(effectiveTimeoutMs) {
                    val first = provider.execute(request)
                    // Пустой ответ приходит за полсекунды: переспросить быстрее, чем ждать запасной ИИ
                    // (23.12 тот не успел за 10 с, и человек прочёл «ИИ перегружен»).
                    // Повтор — с коротким рассуждением: 23.12 обычный повтор тоже вернулся пустым.
                    if (first is ProviderResult.Failure && first.detail.startsWith(EMPTY_COMPLETION)) {
                        logger.warn(
                            "empty answer, asking again",
                            "requestId" to request.requestId,
                            "provider" to provider.id.name,
                            "detail" to first.detail
                        )
                        provider.execute(request.copy(reasoningEffort = "low"))
                    } else {
                        first
                    }
                }
            } catch (_: TimeoutCancellationException) {
                ProviderResult.Failure(
                    kind = ProviderFailureKind.TIMEOUT,
                    detail = "manager timeout"
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Провайдер не имеет права уронить сервер.
                ProviderResult.Failure(
                    kind = ProviderFailureKind.UNKNOWN,
                    detail = e.javaClass.simpleName
                )
            }

            val latency = clock() - startedAt
            // Маленькая модель не говорит ничего об основной: ни сбоем, ни успехом.
            val mainModel = !request.usesSmallModel(provider.id)

            when (result) {
                is ProviderResult.Success -> {
                    if (mainModel) health.recordSuccess(provider.id)
                    metrics.recordProviderSuccess(provider.id, latency)
                    if (mainModel) performance.recordSuccess(provider.id, latency)
                    logger.info(
                        "provider success",
                        "requestId" to request.requestId,
                        "provider" to provider.id.name,
                        "model" to result.model,
                        "latencyMs" to latency.toString(),
                        "attempt" to attempt.toString()
                    )
                    return ManagerOutcome.Success(
                        providerId = provider.id,
                        model = result.model,
                        text = result.text,
                        inputTokens = result.inputTokens,
                        outputTokens = result.outputTokens,
                        totalTokens = result.totalTokens,
                        providerLatencyMs = latency
                    )
                }

                is ProviderResult.Failure -> {
                    lastKind = result.kind
                    if (mainModel) health.recordFailure(provider.id, result.kind, result.detail)
                    metrics.recordProviderFailure(provider.id, result.kind)
                    if (mainModel) performance.recordFailure(provider.id, result.kind)
                    logger.warn(
                        "provider failure",
                        "requestId" to request.requestId,
                        "provider" to provider.id.name,
                        "failureKind" to result.kind.name,
                        "httpStatus" to (result.httpStatus?.toString() ?: "-"),
                        "latencyMs" to latency.toString(),
                        "attempt" to attempt.toString(),
                        // detail — техническая деталь, остаётся в логах сервера
                        "detail" to result.detail
                    )

                    if (!result.kind.isRetryable || attempt == maxAttempts) {
                        return ManagerOutcome.Failure(lastKind, listOf(provider.id))
                    }

                    // CR-06: не ждём backoff, если общий deadline уже истечёт
                    // за время ожидания — бессмысленно тратить время.
                    val remainingMs = request.deadlineEpochMs?.let { it - clock() }
                    if (remainingMs != null && remainingMs <= policy.retryBackoffMs + 100) {
                        logger.warn(
                            "skipping retry backoff; deadline too near",
                            "requestId" to request.requestId,
                            "provider" to provider.id.name,
                            "remainingMs" to remainingMs.toString()
                        )
                        return ManagerOutcome.Failure(
                            lastKind = ProviderFailureKind.TIMEOUT,
                            attempted = listOf(provider.id)
                        )
                    }

                    delay(policy.retryBackoffMs)
                }
            }
        }

        return ManagerOutcome.Failure(lastKind, listOf(provider.id))
    }

    fun healthSnapshot(): Map<ProviderId, HealthSnapshot> = health.snapshot()

    /** Измеренные показатели провайдеров (админ-диагностика, тесты). */
    fun performanceSnapshot(): Map<ProviderId, ProviderPerformanceTracker.PerformanceSnapshot> =
        performance.snapshotAll()

    private companion object {
        /** Меньше этого остатка запасной ИИ ответить не успеет. */
        const val MIN_ATTEMPT_MS = 3_000L

        /** Сколько не обращаться к основной модели Gemini после сбоя. */
        const val MAIN_MODEL_REST_MS = 10 * 60_000L

        /** 10 минут, 20, 40 … и не больше 5 часов 20 минут. */
        const val MAIN_MODEL_REST_DOUBLINGS = 5

        /** Сбои, при которых другая модель того же провайдера может ответить (ключ и запрос ни при чём). */
        val QUICK_MODEL_HELPS = setOf(
            ProviderFailureKind.TIMEOUT,
            ProviderFailureKind.CONNECTION,
            ProviderFailureKind.SERVER_ERROR,
            ProviderFailureKind.RATE_LIMITED,
            ProviderFailureKind.UNKNOWN
        )
    }
}
