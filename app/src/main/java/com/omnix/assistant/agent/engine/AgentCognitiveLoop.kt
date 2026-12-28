package com.omnix.assistant.agent.engine

import android.util.Log
import com.omnix.assistant.agent.executor.ToolExecutor
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.observation.AgentObservationEngine
import com.omnix.assistant.agent.observation.NextActionHint
import com.omnix.assistant.agent.observation.Observation
import com.omnix.assistant.agent.planner.*
import com.omnix.assistant.domain.chat.PhoneOnlyText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Agent state machine:
 *
 *   PLAN → EXECUTE → OBSERVE → goal achieved?
 *                                ├── YES → DONE
 *                                └── NO  → REPLAN → EXECUTE ...
 *
 * Жёсткие guardrails:
 *  - не более [MAX_REPLANS] перепланирований за один запрос;
 *  - не более [MAX_TOTAL_STEPS] выполненных шагов (защита от зацикливания
 *    планов, которые формально «прогрессируют», но не сходятся);
 *  - перепланирование запускается только когда наблюдение говорит, что оно
 *    имеет смысл: если Android требует действия пользователя или возможность
 *    не поддерживается, повторять шаг бессмысленно.
 */
@Singleton
class AgentCognitiveLoop @Inject constructor(
    private val cognitivePlanner: CognitivePlanner,
    private val toolExecutor: ToolExecutor,
    private val observationEngine: AgentObservationEngine,
    private val continuation: PlanContinuation = PlanContinuation()
) {
    companion object {
        private const val TAG = "CognitiveLoop"

        /** Максимум перепланирований за один пользовательский запрос. */
        const val MAX_REPLANS = 2

        /** Абсолютный предел выполненных шагов — страховка от бесконечного цикла. */
        const val MAX_TOTAL_STEPS = 12

        private const val SENTENCE_ENDS = ".!?…:"

        /**
         * AR-03 Part A: жёсткий upper-bound на весь cognitive loop
         * (PLAN → EXECUTE → OBSERVE → REPLAN).
         *
         * Цикл идёт на Dispatchers.IO, не на главном потоке, поэтому ANR-порог к нему не относится.
         * Раньше бюджет был 8 с — меньше таймаутов самих инструментов (поиск до 20 с, музыка
         * до 50 с), и план «найди X и включи музыку» обрывался целиком (аудит 13.12). Каждый
         * шаг и так ограничен своим [OmniTool.executionTimeoutMs], здесь — страховка от зацикливания.
         */
        const val LOOP_BUDGET_MS = 90_000L
    }

    /**
     * AR-03: выполняет [initialPlan] под жёстким wall-clock budget.
     *
     * Таймаут ограничивает ВЕСЬ цикл, а не отдельный tool-call — это защищает
     * от сценариев "по одному быстрому tool call, но 50 шагов подряд", которые
     * обходят per-tool budget. При истечении бюджета корректно возвращается
     * частичный результат; CancellationException пробрасывается в Structured
     * Concurrency и не маскируется как "успех".
     */
    suspend fun runPlan(initialPlan: ExecutionPlan): PlanExecutionSummary = runPlan(initialPlan, StepResults(initialPlan))

    private suspend fun runPlan(initialPlan: ExecutionPlan, results: StepResults): PlanExecutionSummary = withContext(Dispatchers.IO) {
        // Наблюдения и итоги снаружи таймаута: при обрыве говорим, что уже сделано,
        // а не «не удалось» поверх выполненных шагов (музыка играет, а ответ — сбой).
        val stepObservations = mutableListOf<StepObservation>()
        val summaries = mutableListOf<String>()
        try {
            withTimeout(LOOP_BUDGET_MS) {
                runPlanInternal(initialPlan, stepObservations, summaries, results)
            }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Cognitive loop budget exceeded (${LOOP_BUDGET_MS}ms); returning partial result.")
            val done = sentences(summaries)
            PlanExecutionSummary(
                plan = initialPlan,
                observations = stepObservations.toList(),
                finalVoiceSummary = if (done.isEmpty()) {
                    "Не удалось закончить план вовремя."
                } else {
                    "$done Остальное не успел — повторите, если нужно."
                },
                isAllSuccessful = false,
                pendingConfirmation = null,
                timedOut = true
            )
        }
    }

    private suspend fun runPlanInternal(
        initialPlan: ExecutionPlan,
        stepObservations: MutableList<StepObservation>,
        summaries: MutableList<String>,
        results: StepResults
    ): PlanExecutionSummary {
        val blockedNotices = mutableListOf<String>()

        var currentPlan = initialPlan
        var replanAttempts = 0
        var executedSteps = 0
        var isAllSuccessful = true
        var currentStepIdx = 0

        // Accessibility Lockdown: успешное чтение экрана означает, что
        // summaries содержат экральный контент — персистентность обязана
        // сохранить placeholder вместо текста (ScreenContentPrivacy).
        var screenContentSeen = false

        while (currentStepIdx < currentPlan.steps.size) {
            if (executedSteps >= MAX_TOTAL_STEPS) {
                Log.w(TAG, "Step budget exhausted ($MAX_TOTAL_STEPS). Halting loop.")
                isAllSuccessful = false
                blockedNotices.add("Остальное не сделано: слишком много шагов.")
                break
            }

            val step = currentPlan.steps[currentStepIdx]

            // ---------------------------------------------------------- OBSERVE (pre)
            val (shouldRun, skipReason) = observationEngine.shouldExecuteStep(step)
            if (!shouldRun) {
                stepObservations.add(StepObservation.StepSkipped(step, skipReason ?: "Условие не выполнено"))
                currentStepIdx++
                continue
            }

            // ---------------------------------------------------------- EXECUTE
            // «$1.number» — то, что нашёл первый шаг. Ссылка на ненайденное дословно не выполняется.
            val call = results.fill(step.toolCall)
            val outcome = if (call == null) ToolExecutionResult.failure(StepResults.NOT_FOUND, "STEP_RESULT_MISSING") else toolExecutor.execute(call)
            // Чужой номер в вопросе «Отправить …?» пришёл из телефона, а не от человека.
            val result = if (call == null || call === step.toolCall) outcome else outcome.copy(summary = PhoneOnlyText.mark(outcome.summary))
            if (result.isSuccess) results.keep(step.toolCall, result.data)
            executedSteps++

            // ---------------------------------------------------------- OBSERVE (post)
            val observation = observationEngine.observe(step, result)
            stepObservations.add(
                if (observation.success) {
                    StepObservation.StepCompleted(step, result)
                } else {
                    StepObservation.StepFailed(step, observation.error ?: observation.summary)
                }
            )

            // Подтверждение прерывает цикл: решение за пользователем.
            if (observation.nextActionHint == NextActionHint.AWAIT_CONFIRMATION) {
                // Остаток плана выполнится после «да»; без этого шаги после подтверждения терялись.
                val rest = currentPlan.steps.drop(currentStepIdx + 1)
                if (rest.isNotEmpty()) {
                    val remaining = currentPlan.copy(steps = rest)
                    continuation.put(step.toolCall.callId) {
                        val next = runPlan(remaining, results)
                        // Если и в остатке есть шаг с подтверждением, его спросит очередь подтверждений.
                        if (next.pendingConfirmation != null) next.doneSummary else next.finalVoiceSummary
                    }
                }
                return PlanExecutionSummary(
                    plan = currentPlan,
                    observations = stepObservations,
                    finalVoiceSummary = observation.summary,
                    isAllSuccessful = false,
                    pendingConfirmation = (result.pendingCall ?: step.toolCall) to observation.summary,
                    doneSummary = sentences(summaries)
                )
            }

            if (observation.success) {
                // ------------------------------------------------------ VERIFY
                // Цель шага считается достигнутой только после проверки:
                // читаем экран и убеждаемся, что ожидаемое состояние реально
                // наступило (например, поле поиска открылось). Без этого
                // «Открыл YouTube» считалось бы успехом, даже если экран
                // не загрузился или открылось другое приложение.
                val expected = step.verifyScreenContains
                val verified = if (expected != null) {
                    verifyOnScreen(expected, stepObservations, step)
                } else {
                    true
                }

                if (verified) {
                    if (com.omnix.assistant.agent.tools.accessibility.ScreenContentPrivacy.isScreenReaderCall(step.toolCall.toolId)) {
                        screenContentSeen = true
                    }
                    summaries.add(observation.summary)
                    currentStepIdx++
                    continue
                }

                // VERIFY провален: инструмент отработал, но цели на экране нет.
                isAllSuccessful = false
                val verifyObservation = Observation(
                    toolId = step.toolCall.toolId,
                    success = false,
                    stateChanged = false,
                    summary = "Проверил экран: \"$expected\" не найден. Цель шага не подтверждена.",
                    error = "VERIFY_FAILED",
                    nextActionHint = NextActionHint.REPLAN
                )
                Log.w(
                    TAG,
                    "VERIFY failed | stepId=${step.stepId} | tool=${step.toolCall.toolId} | " +
                        "expectedChars=${expected.orEmpty().length}"
                )

                summaries.add(verifyObservation.summary)
                val replanned = tryReplan(currentPlan, step, verifyObservation, replanAttempts)
                if (replanned != null) {
                    replanAttempts++
                    Log.d(TAG, "Re-plan $replanAttempts/$MAX_REPLANS after verify failure")
                    currentPlan = replanned
                    currentStepIdx = 0
                    continue
                }

                if (step.isCritical) {
                    Log.e(TAG, "Critical step failed verification without viable re-plan. Halting plan execution.")
                    break
                }
                currentStepIdx++
                continue
            }

            isAllSuccessful = false
            Log.w(
                TAG,
                "Step not completed | stepId=${step.stepId} | tool=${step.toolCall.toolId} | " +
                    "hint=${observation.nextActionHint}"
            )

            when (observation.nextActionHint) {
                // Android требует пользователя / возможность недоступна:
                // перепланирование не изменит исход — сообщаем честно и идём дальше.
                NextActionHint.REQUEST_PERMISSION,
                NextActionHint.AWAIT_USER_ACTION,
                NextActionHint.ABORT_UNSUPPORTED -> {
                    blockedNotices.add(observation.summary)
                    if (step.isCritical) {
                        Log.i(TAG, "Critical step blocked by Android restrictions. Halting plan.")
                        currentStepIdx = currentPlan.steps.size
                    } else {
                        currentStepIdx++
                    }
                }

                // Обычный сбой — есть смысл попробовать альтернативу.
                else -> {
                    // Запасной шаг просьбу обычно не выполняет (вместо звонка — контакт), поэтому об
                    // отказе говорим и тогда, когда план продолжился.
                    summaries.add("Не удалось: ${observation.summary}")
                    val replanned = tryReplan(currentPlan, step, observation, replanAttempts)
                    if (replanned != null) {
                        replanAttempts++
                        Log.d(TAG, "Re-plan $replanAttempts/$MAX_REPLANS")
                        currentPlan = replanned
                        currentStepIdx = 0
                        continue
                    }

                    if (step.isCritical) {
                        Log.e(TAG, "Critical step failed without viable re-plan. Halting plan execution.")
                        break
                    }
                    currentStepIdx++
                }
            }
        }

        // Явный `return` (а не последняя-выражение): у функции с block body
        // компилятор в этом контексте требовал return-выражение.
        return PlanExecutionSummary(
            plan = currentPlan,
            observations = stepObservations,
            finalVoiceSummary = buildVoiceSummary(summaries, blockedNotices, isAllSuccessful),
            isAllSuccessful = isAllSuccessful,
            pendingConfirmation = null,
            containsScreenContent = screenContentSeen
        )
    }

    /**
     * @return новый план или null, если лимит перепланирований исчерпан
     *         либо планировщик не нашёл альтернативы.
     */
    private fun tryReplan(
        currentPlan: ExecutionPlan,
        failedStep: PlanStep,
        observation: Observation,
        attemptsSoFar: Int
    ): ExecutionPlan? {
        if (attemptsSoFar >= MAX_REPLANS) {
            Log.d(TAG, "Re-plan limit reached ($MAX_REPLANS), no further replanning")
            return null
        }
        if (!observation.isReplanWorthwhile) return null

        val newPlan = cognitivePlanner.replan(
            currentPlan = currentPlan,
            failedStep = failedStep,
            observation = StepObservation.StepFailed(failedStep, observation.error ?: observation.summary),
            attemptNumber = attemptsSoFar + 1
        )
        return newPlan?.takeIf { it.steps.isNotEmpty() }
    }

    /**
     * VERIFY: выполняет чтение экрана и проверяет наличие ожидаемого текста.
     *
     * @return true, если ожидаемый текст найден на экране (цель подтверждена).
     */
    private suspend fun verifyOnScreen(
        expectedText: String,
        stepObservations: MutableList<StepObservation>,
        step: PlanStep
    ): Boolean {
        val readResult = toolExecutor.execute(
            ToolCall(toolId = "accessibility.screen_reader", arguments = kotlinx.serialization.json.JsonObject(emptyMap()))
        )
        val screenContent = readResult.summary

        return if (readResult.isSuccess && screenContent.contains(expectedText, ignoreCase = true)) {
            Log.d(TAG, "VERIFY OK | expectedChars=${expectedText.length}")
            true
        } else {
            Log.w(
                TAG,
                "VERIFY failed | expectedChars=${expectedText.length} | screenChars=${screenContent.length}"
            )
            stepObservations.add(StepObservation.StepFailed(step, "VERIFY_FAILED"))
            false
        }
    }

    /** Итоги шагов подряд, каждый — законченное предложение; одинаковые отказы звучат один раз. */
    private fun sentences(parts: List<String>): String =
        parts.map(String::trim).filter(String::isNotEmpty).distinct()
            .joinToString(" ") { if (it.last() in SENTENCE_ENDS) it else "$it." }

    private fun buildVoiceSummary(
        summaries: List<String>,
        blockedNotices: List<String>,
        isAllSuccessful: Boolean
    ): String {
        val text = sentences(summaries + blockedNotices)
        return when {
            text.isNotEmpty() -> text
            isAllSuccessful -> "Готово."
            else -> "Не удалось выполнить план."
        }
    }
}
