package com.omnix.assistant.agent.executor

import android.util.Log
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.decision.PrivacyClassifier
import com.omnix.assistant.agent.decision.PrivacyContent
import com.omnix.assistant.agent.decision.PrivacyLevel
import com.omnix.assistant.agent.decision.PrivacyReason
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolExecutionStatus
import com.omnix.assistant.core.permission.PermissionPrompts
import com.omnix.assistant.agent.policy.ActionOrigin
import com.omnix.assistant.agent.registry.ToolRegistry
import com.omnix.assistant.agent.safety.PreflightVerdict
import com.omnix.assistant.core.license.ClientPlanGate
import com.omnix.assistant.core.license.ClientQuotaFeature
import com.omnix.assistant.agent.safety.ToolPermissionManager
import kotlinx.coroutines.*
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject
import javax.inject.Singleton

/** Источник, который ожидает подтверждения (UI или голосовой флоу). */
enum class ConfirmationOwner {
    CHAT_UI,
    VOICE
}

/** Вызов инструмента, ожидающий подтверждения пользователя (элемент очереди). */
data class PendingConfirmationRequest(
    val toolCall: ToolCall,
    val promptMessage: String,

    /**
     * Источник (владелец) подтверждения: чат UI или голосовой orchestrator.
     * Пункт аудита #4: ответ «да/нет» по каналу X не должен подтвердить запрос,
     * поставленный в очередь по каналу Y.
     */
    val owner: ConfirmationOwner = ConfirmationOwner.CHAT_UI,

    /**
     * Одноразовый криптографический токен подтверждения (пункт аудита #5).
     *
     * Генерируется при постановке в очередь и передаётся в UI/голосовой флоу
     * ТОЛЬКО через [confirmationTokenFor] (поиск по callId) или [peekPendingConfirmation].
     * [executeWithBypass] выполняет вызов только если токен совпадает.
     */
    val confirmationToken: String = UUID.randomUUID().toString()
)

@Singleton
class ToolExecutor @Inject constructor(
    private val registry: ToolRegistry,
    private val permissionManager: ToolPermissionManager,
    /**
     * Гейт тарифа. Hilt в проде инжектит всегда; null = JVM-юнит-тесты
     * (без Context/SharedPreferences) — гейты пропускаются.
     */
    private val planGate: ClientPlanGate? = null
) {
    companion object {
        private const val TAG = "ToolExecutor"

        /** Предел ожидающих подтверждения вызовов — защита от переполнения. */
        const val MAX_PENDING_CONFIRMATIONS = 8
    }

    /**
     * Очередь вызовов, ожидающих подтверждения (пункт аудита #4 — HIGH).
     *
     * Заменяет одиночное поле `pendingConfirmationCall`: новый confirmation-запрос
     * БОЛЬШЕ НЕ перезаписывает незавершённый предыдущий — он встаёт в конец
     * очереди. Подтверждение/отмена извлекают КОНКРЕТНЫЙ вызов (по callId),
     * не трогая остальные.
     *
     * Thread-safe: ConcurrentLinkedQueue.
     */
    private val pendingConfirmations = ConcurrentLinkedQueue<PendingConfirmationRequest>()

    /**
     * Составные операции «проверить дубликат/лимит + добавить» и
     * «проверить токен + удалить» должны быть атомарными. Одна лишь
     * ConcurrentLinkedQueue этого не гарантирует.
     */
    private val confirmationLock = Any()

    /** Used by routing before any tool that may disclose arguments externally. */
    fun mayDiscloseExternally(toolId: String): Boolean? =
        registry.getTool(toolId)?.mayDiscloseUserContentExternally

    private fun privacyBlockForExternalTool(
        tool: OmniTool,
        call: ToolCall
    ): ToolExecutionResult? {
        if (!tool.mayDiscloseUserContentExternally) return null
        val classification = PrivacyClassifier.classifySafely(
            PrivacyContent(
                text = call.arguments.toString(),
                relatedContent = tool.externalPrivacyContext(call.arguments)
            )
        )
        // Звонок и сообщение контакту: адресат и есть цель действия, а не утечка.
        // Пропускаем, только если других причин (пароли, платежи, токены) нет.
        val onlyRecipient = tool.contactIsRecipient && classification.complete &&
            classification.reasons.isNotEmpty() &&
            classification.reasons.all { it == PrivacyReason.PRIVATE_CONTACT }
        // Погода «здесь»: местоположение и есть то, о чём спросили (владелец 2026-12-07:
        // «какая погода» падала с PRIVATE_LOCATION). Другие причины по-прежнему блокируют.
        val onlyLocation = tool.locationIsPurpose && classification.complete &&
            classification.reasons.isNotEmpty() &&
            classification.reasons.all { it == PrivacyReason.PRIVATE_LOCATION }
        return if (classification.level == PrivacyLevel.NORMAL || onlyRecipient || onlyLocation) {
            null
        } else {
            Log.i(
                TAG,
                "external tool blocked by privacy | tool=${tool.toolId} | " +
                    "privacy=${classification.level} | reasons=" +
                    classification.reasons.joinToString("|") { it.name }
            )
            ToolExecutionResult.failure(
                summary = "Внешний инструмент заблокирован политикой приватности",
                error = "PRIVACY_POLICY_BLOCKED"
            )
        }
    }

    /** @return первый ожидающий подтверждения вызов (голова очереди) или null. */
    fun peekPendingConfirmation(): PendingConfirmationRequest? =
        synchronized(confirmationLock) { pendingConfirmations.peek() }

    fun hasPendingConfirmations(): Boolean =
        synchronized(confirmationLock) { !pendingConfirmations.isEmpty() }

    /** @return запись по callId (для UI: получить токен не-головного элемента) или null. */
    fun findPendingConfirmation(callId: String): PendingConfirmationRequest? =
        synchronized(confirmationLock) {
            pendingConfirmations.firstOrNull { it.toolCall.callId == callId }
        }

    /**
     * CR-04: возвращает одноразовый токен подтверждения по callId, а не по голове
     * очереди. Исключает ошибку, при которой два параллельных confirmation-запроса
     * (например, чат + голос) подтверждали НЕ ТУ запись (голову очереди) вместо той,
     * чей prompt был показан пользователю.
     */
    fun confirmationTokenFor(callId: String): String? =
        synchronized(confirmationLock) {
            pendingConfirmations.firstOrNull { it.toolCall.callId == callId }?.confirmationToken
        }

    /** Количество ожидающих подтверждения вызовов (для диагностики). */
    fun pendingConfirmationCount(): Int = synchronized(confirmationLock) { pendingConfirmations.size }

    /**
     * Добавляет вызов в очередь подтверждений.
     *
     * @return true, если вызов добавлен; false — дубликат или очередь переполнена
     *         (в этом случае вызывающий слой обязан НЕ выдавать запрос на подтверждение).
     */
    private fun enqueuePendingConfirmation(
        call: ToolCall,
        prompt: String,
        owner: ConfirmationOwner = ConfirmationOwner.CHAT_UI
    ): Boolean =
        synchronized(confirmationLock) {
            if (pendingConfirmations.any { it.toolCall.callId == call.callId }) {
                Log.w(TAG, "Call ${call.callId} уже ожидает подтверждения — дубликат отклонён")
                return@synchronized false
            }
            if (pendingConfirmations.size >= MAX_PENDING_CONFIRMATIONS) {
                Log.w(TAG, "Очередь подтверждений переполнена ($MAX_PENDING_CONFIRMATIONS) — вызов ${call.callId} отклонён")
                return@synchronized false
            }
            pendingConfirmations.add(
                PendingConfirmationRequest(toolCall = call, promptMessage = prompt, owner = owner)
            )
            Log.d(
                TAG,
                "Confirmation enqueued: ${call.toolId} (${call.callId}) owner=$owner, queue=${pendingConfirmations.size}"
            )
            true
        }

    /**
     * CR-04: «заявляет права» на уже стоящий в очереди вызов от имени конкретного
     * владельца (голосовой orchestrator). Используется, когда ConfirmationRequired
     * приходит из голосового контура: вызов встаёт в очередь с дефолтным
     * CHAT_UI-владельцем, но голос должен немедленно перехватить его, иначе
     * ответ «да» из TTS-потока сможет подтвердить запрос из текстового чата.
     *
     * @return true, если запись найдена и владелец обновлён.
     */
    fun claimPendingConfirmation(callId: String, owner: ConfirmationOwner): Boolean =
        synchronized(confirmationLock) {
            val iter = pendingConfirmations.iterator()
            while (iter.hasNext()) {
                val req = iter.next()
                if (req.toolCall.callId == callId) {
                    iter.remove()
                    pendingConfirmations.add(req.copy(owner = owner))
                    return@synchronized true
                }
            }
            false
        }

    /**
     * Извлекает вызов из очереди подтверждений (подтверждение или отмена).
     *
     * @return true, если вызов был в очереди и извлечён.
     */
    /**
     * Потребляет запись из очереди: ищет вызов по callId И совпадение токена.
     *
     * @return true, если запись найдена с ВАЛИДНЫМ токеном (или токен совпал)
     *         и удалена; false — запись отсутствует или токен не совпал.
     */
    private fun consumePendingConfirmation(call: ToolCall, confirmationToken: String?): Boolean {
        if (confirmationToken == null) return false
        return synchronized(confirmationLock) {
            val iterator = pendingConfirmations.iterator()
            while (iterator.hasNext()) {
                val request = iterator.next()
                if (request.toolCall.callId == call.callId) {
                    val tokenMatches = request.confirmationToken == confirmationToken
                    // Подтверждение привязано не только к callId, но и к
                    // неизменным toolId/arguments. Иначе после показа SMS
                    // «маме: привет» можно было тем же токеном выполнить вызов
                    // с иным получателем или даже другим опасным инструментом.
                    val callMatches = request.toolCall == call
                    return@synchronized if (tokenMatches && callMatches) {
                        iterator.remove()
                        true
                    } else {
                        Log.w(
                            TAG,
                            "Подтверждение НЕ совпало для ${call.toolId} (${call.callId}): " +
                                "token=$tokenMatches call=$callMatches"
                        )
                        false
                    }
                }
            }
            false
        }
    }

    /**
     * Обязательный audit-лог bypass-вызовов (пункт аудита #5).
     * Формат: [AUDIT] timestamp | source | toolId | callId | tokenValid | outcome
     */
    private fun logBypassAudit(source: String, call: ToolCall, tokenValid: Boolean) {
        val outcome = if (tokenValid) "EXECUTED" else "REJECTED"
        Log.i(
            TAG,
            "[AUDIT] ${System.currentTimeMillis()} | source=$source | tool=${call.toolId} | " +
                "callId=${call.callId} | tokenValid=$tokenValid | outcome=$outcome"
        )
    }

    fun removePendingConfirmation(call: ToolCall): Boolean = synchronized(confirmationLock) {
        val iterator = pendingConfirmations.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().toolCall == call) {
                iterator.remove()
                return@synchronized true
            }
        }
        Log.w(TAG, "removePendingConfirmation: call ${call.callId} (${call.toolId}) не найден в очереди")
        false
    }

    /** Очищает ВСЮ очередь (полный сброс — смена режима, выход из приложения). */
    fun clearPendingConfirmation() {
        synchronized(confirmationLock) {
            val size = pendingConfirmations.size
            pendingConfirmations.clear()
            if (size > 0) Log.d(TAG, "Pending confirmations cleared ($size)")
        }
    }

    /**
     * Единая фаза Execution → Verification пайплайна Tool Registry 2.0.
     *
     * withTimeout накрывает ОБЕ фазы: верификация не может выйти за пределы
     * [com.omnix.assistant.agent.core.OmniTool.executionTimeoutMs].
     * Verification — обязательный шаг после КАЖДОГО успешного execute
     * (инструменты без собственной верификации наследуют pass-through из
     * контракта). Неожиданные исключения проходят через контрактный
     * [com.omnix.assistant.agent.core.OmniTool.mapError] (единый error
     * mapping реестра), CancellationException пробрасывается
     * (structured concurrency).
     */
    private suspend fun runVerified(
        tool: OmniTool,
        call: ToolCall,
        startTime: Long
    ): ToolExecutionResult = try {
        // Bypass-путь идёт сюда напрямую, минуя execute(): гейт дешёвый,
        // перепроверяем (тариф могли понизить между validate).
        if (planGate?.isToolAllowed(tool.toolId) == false) {
            ToolExecutionResult.failure(
                summary = "«${tool.name}» недоступен на вашем тарифе. Обновите план.",
                error = ClientPlanGate.ERROR_PLAN_LIMIT
            )
        } else {
            withTimeout(tool.executionTimeoutMs) {
                val draft = tool.execute(call.arguments)
                val verified = if (draft.isSuccess) tool.verify(call.arguments, draft) else draft
                // Квоту тратят только УСПЕШНЫЕ вызовы (как серверные voice/base).
                // Гонка check-then-act даёт максимум +1 сверх лимита — допустимо
                // для клиентских soft-квот (сервер их вообще не считает).
                if (verified.isSuccess) consumeQuota(tool.toolId)
                verified.copy(executionTimeMs = System.currentTimeMillis() - startTime)
            }
        }
    } catch (e: TimeoutCancellationException) {
        ToolExecutionResult.timeout(tool.name, tool.executionTimeoutMs)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val duration = System.currentTimeMillis() - startTime
        tool.mapError(call.arguments, e).copy(executionTimeMs = duration)
    }

    /**
     * Списание дневных квот за успешный вызов.
     * Каждый tool = 1 agent action; web-поиск дополнительно ест свою корзину.
     * Ear-минуты здесь НЕ списываем: там минуты, а не вызовы — их отчитывает
     * EarBriefingTool через [ClientPlanGate.tryConsume].
     */
    private fun consumeQuota(toolId: String) {
        val gate = planGate ?: return
        if (!gate.tryConsume(ClientQuotaFeature.AGENT_ACTIONS)) {
            Log.i(TAG, "agent actions quota exhausted | tool=$toolId")
        }
        if (toolId == "intelligence.web_search" &&
            !gate.tryConsume(ClientQuotaFeature.WEB_SEARCH)
        ) {
            Log.i(TAG, "web search quota exhausted")
        }
    }

    /**
     * Выполняет одиночный вызов инструмента с проверкой безопасности и таймаутом.
     *
     * @param origin источник вызова для Policy Engine: прямые запросы —
     *        USER_REQUEST, автоматизации обязаны передавать AUTOMATION
     *        (коммуникации из автоматизации всегда требуют подтверждения).
     */
    suspend fun execute(
        call: ToolCall,
        origin: ActionOrigin = ActionOrigin.USER_REQUEST,
        promptOnPermission: Boolean = true
    ): ToolExecutionResult {
        val result = executeChecked(call, origin)
        // Не хватило доступа: системный запрос показываем сразу, а не только текстом.
        // После выдачи доступа команда повторяется сама («позвони маме»), но только
        // если её дал пользователь: автоматизация без человека рядом не должна
        // «оживать» по случайной выдаче доступа (ключ повтора = callId вызова).
        if (promptOnPermission && result.status == ToolExecutionStatus.PERMISSION_REQUIRED) {
            if (origin == ActionOrigin.USER_REQUEST) {
                PermissionPrompts.request(result.missingPermissions, key = call.callId) {
                    retryAfterGrant(call, origin)
                }
            } else {
                PermissionPrompts.request(result.missingPermissions, key = call.callId)
            }
        }
        return result
    }

    /**
     * Повтор команды после выдачи доступа. Если теперь нужно подтверждение
     * (звонок, SMS), его очередь чистим и просим повторить фразу: голосовой и
     * чат-слой о таком вызове не знают. Возвращает текст итога либо null.
     */
    internal suspend fun retryAfterGrant(call: ToolCall, origin: ActionOrigin): String? {
        val result = execute(call, origin, promptOnPermission = false)
        if (result.status == ToolExecutionStatus.REQUIRES_USER_CONFIRMATION) {
            removePendingConfirmation(call)
            return null
        }
        return result.summary
    }

    /**
     * Повтор уже подтверждённого вызова после выдачи доступа. Подтверждение
     * относилось к тому моменту и к тому составу действия: если политика и
     * теперь требует подтверждения (звонок, SMS), вызов НЕ выполняется молча,
     * а пользователя просят повторить фразу (null → «доступ выдан, повторите»).
     */
    internal suspend fun rerunConfirmedAfterGrant(call: ToolCall): String? = withContext(Dispatchers.IO) {
        val tool = registry.getTool(call.toolId) ?: return@withContext null
        when (val preflight = permissionManager.preflight(tool, call, ActionOrigin.USER_REQUEST)) {
            is PreflightVerdict.PermissionsMissing -> preflight.explanation
            is PreflightVerdict.Unsupported -> preflight.reason
            is PreflightVerdict.ConfirmationRequired -> null
            PreflightVerdict.Allowed ->
                runVerified(tool, call, System.currentTimeMillis()).summary
        }
    }

    /** Подтверждённый вызов упёрся в разрешение: просим его и запоминаем повтор. */
    private fun promptForConfirmedCall(call: ToolCall, result: ToolExecutionResult): ToolExecutionResult {
        if (result.status == ToolExecutionStatus.PERMISSION_REQUIRED) {
            PermissionPrompts.request(result.missingPermissions, key = call.callId) {
                rerunConfirmedAfterGrant(call)
            }
        }
        return result
    }

    private suspend fun executeChecked(
        call: ToolCall,
        origin: ActionOrigin
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        val tool = registry.getTool(call.toolId)
            ?: return@withContext ToolExecutionResult.failure(
                summary = "Инструмент '${call.toolId}' не зарегистрирован в системе",
                error = "TOOL_NOT_FOUND"
            )
        // Гейт тарифа (часть 2): чтение экрана / управление UI — только на
        // платных тарифах. Fail-fast до permission-префлайта и подтверждений.
        // planGate==null только в JVM-тестах — там гейты пропускаются.
        if (planGate?.isToolAllowed(tool.toolId) == false) {
            Log.i(TAG, "tool blocked by plan gate | tool=${tool.toolId}")
            return@withContext ToolExecutionResult.failure(
                summary = "«${tool.name}» недоступен на вашем тарифе. Обновите план.",
                error = ClientPlanGate.ERROR_PLAN_LIMIT
            )
        }
        privacyBlockForExternalTool(tool, call)?.let { return@withContext it }

        when (val preflight = permissionManager.preflight(tool, call, origin)) {
            PreflightVerdict.Allowed -> Unit

            is PreflightVerdict.PermissionsMissing ->
                return@withContext ToolExecutionResult.permissionRequired(
                    summary = preflight.explanation,
                    permissions = preflight.permissions
                )

            is PreflightVerdict.Unsupported ->
                return@withContext ToolExecutionResult.unsupported(
                    summary = preflight.reason,
                    reason = "CAPABILITY_UNSUPPORTED"
                )

            is PreflightVerdict.ConfirmationRequired -> {
                // Пункт аудита #4: встаём в очередь, а не перезаписываем предыдущий.
                // Если очередь переполнена или вызов уже в ней — честный отказ.
                if (!enqueuePendingConfirmation(call, preflight.prompt)) {
                    return@withContext ToolExecutionResult.failure(
                        summary = "Слишком много действий ожидают подтверждения. Сначала подтвердите или отмените предыдущие.",
                        error = "CONFIRMATION_QUEUE_FULL"
                    )
                }
                return@withContext ToolExecutionResult.requiresConfirmation(
                    message = preflight.prompt,
                    pendingCall = call
                )
            }
        }

        runVerified(tool, call, System.currentTimeMillis())
    }

    /**
     * Выполняет инструмент БЕЗ повторной проверки PermissionManager (после голосового/UI-подтверждения пользователя)
     *
     * Пункт аудита #5 (HIGH): каждый bypass-вызов
     *  1) фиксируется в audit-логе (timestamp, toolCall, источник, валидность токена);
     *  2) выполняется ТОЛЬКО при совпадении одноразового токена подтверждения,
     *     полученного из очереди через [peekPendingConfirmation].
     *
     * @param confirmationToken одноразовый токен из PendingConfirmationRequest.
     *                          null/неверный → вызов ОТКЛОНЯЕТСЯ (failure).
     * @param source            источник вызова ("voice_orchestrator", "chat_ui", ...).
     */
    suspend fun executeWithBypass(
        call: ToolCall,
        confirmationToken: String?,
        source: String
    ): ToolExecutionResult = withContext(Dispatchers.IO) {
        // 1. Audit-лог: фиксируем ПОПЫТКУ до проверки токена.
        val tokenValid = consumePendingConfirmation(call, confirmationToken)
        logBypassAudit(source = source, call = call, tokenValid = tokenValid)

        // 2. Токен не совпал — отказ. Пункт аудита #5: bypass без реального
        //    подтверждения НЕ выполняется.
        if (!tokenValid) {
            return@withContext ToolExecutionResult.failure(
                summary = "Действие не подтверждено: выполнение без валидного подтверждения запрещено.",
                error = "CONFIRMATION_TOKEN_INVALID"
            )
        }

        val tool = registry.getTool(call.toolId)
            ?: return@withContext ToolExecutionResult.failure(
                summary = "Инструмент '${call.toolId}' не найден",
                error = "TOOL_NOT_FOUND"
            )
        privacyBlockForExternalTool(tool, call)?.let { return@withContext it }

        // Между показом prompt и ответом пользователя состояние устройства
        // могло измениться. Повторяем capability-часть preflight; валидный
        // одноразовый токен заменяет только confirmation, но не разрешения
        // (и не политику: форсированные правила возвращают ConfirmationRequired,
        // который bypass легитимно consumes; origin — USER_REQUEST, т.к. без
        // валидного подтверждения пользователя мы сюда не доходим).
        when (val preflight = permissionManager.preflight(tool, call, ActionOrigin.USER_REQUEST)) {
            is PreflightVerdict.PermissionsMissing ->
                return@withContext promptForConfirmedCall(
                    call,
                    ToolExecutionResult.permissionRequired(
                        preflight.explanation,
                        preflight.permissions
                    )
                )
            is PreflightVerdict.Unsupported ->
                return@withContext ToolExecutionResult.unsupported(
                    preflight.reason,
                    "CAPABILITY_UNSUPPORTED"
                )
            PreflightVerdict.Allowed,
            is PreflightVerdict.ConfirmationRequired -> Unit
        }

        val startTime = System.currentTimeMillis()
        promptForConfirmedCall(call, runVerified(tool, call, startTime))
    }

    /**
     * Выполняет цепочку инструментов с поддержкой параллелизма и транзакционного отката (Rollback)
     */
    suspend fun executeAll(
        calls: List<ToolCall>,
        origin: ActionOrigin = ActionOrigin.USER_REQUEST
    ): List<ToolExecutionResult> = withContext(Dispatchers.IO) {
        val results = mutableListOf<ToolExecutionResult>()
        val executedHistory = mutableListOf<Pair<OmniTool, ToolExecutionResult>>()

        try {
            for (call in calls) {
                val tool = registry.getTool(call.toolId)
                val result = execute(call, origin)
                results.add(result)

                if (result.isSuccess && tool != null) {
                    executedHistory.add(tool to result)
                } else if (!result.isSuccess) {
                    // Если шаг упал с ошибкой -> запускаем транзакционный откат (Rollback)
                    performRollback(executedHistory)
                    break
                }

            }
            results
        } catch (e: CancellationException) {
            // Structured cancellation не превращаем в обычный failure, но уже
            // выполненные шаги обязаны откатиться даже в cancelled context.
            withContext(NonCancellable) { performRollback(executedHistory) }
            throw e
        }
    }

    /**
     * Транзакционный откат выполненных действий в обратном порядке при сбое
     */
    private suspend fun performRollback(executedHistory: List<Pair<OmniTool, ToolExecutionResult>>) {
        for (i in executedHistory.indices.reversed()) {
            val (tool, result) = executedHistory[i]
            if (result.rollbackData != null) {
                try {
                    tool.rollback(result.data ?: kotlinx.serialization.json.JsonObject(emptyMap()), result.rollbackData)
                } catch (e: Exception) {
                    Log.w(
                        TAG,
                        "performRollback failed | tool=${tool.toolId} | type=${e.javaClass.simpleName}"
                    )
                }
            }
        }
    }
}
