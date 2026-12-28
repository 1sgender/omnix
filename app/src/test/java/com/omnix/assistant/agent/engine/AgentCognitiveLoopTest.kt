package com.omnix.assistant.agent.engine

import com.omnix.assistant.agent.capability.FakeCapabilityRegistry
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.discovery.ToolDiscoveryEngine
import com.omnix.assistant.agent.executor.ToolExecutor
import com.omnix.assistant.agent.memory.WorkingMemory
import com.omnix.assistant.agent.memory.context.ReferenceResolver
import com.omnix.assistant.agent.memory.semantic.SemanticTextMatcher
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.observation.AgentObservationEngine
import com.omnix.assistant.agent.parser.ToolCallParser
import com.omnix.assistant.agent.planner.CognitivePlanner
import com.omnix.assistant.agent.planner.ExecutionPlan
import com.omnix.assistant.agent.planner.PlanStep
import com.omnix.assistant.agent.planner.StepObservation
import com.omnix.assistant.agent.registry.ToolRegistry
import com.omnix.assistant.agent.safety.ToolPermissionManager
import com.omnix.assistant.domain.chat.PhoneOnlyText
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

/**
 * Тесты agent state machine:
 *
 *   PLAN → EXECUTE → OBSERVE → goal achieved? → DONE / REPLAN
 *
 * Проверяются guardrails: MAX_REPLANS = 2 и отсутствие бесконечного цикла.
 */
class AgentCognitiveLoopTest {

    /** Инструмент с программируемым поведением и счётчиком вызовов. */
    private class ScriptedTool(
        override val toolId: String,
        private val results: List<ToolExecutionResult>
    ) : OmniTool {
        var calls = 0
            private set

        override val description: String = "Scripted $toolId"
        override val category: ToolCategory = ToolCategory.DEVICE
        override val riskLevel: ToolRisk = ToolRisk.SAFE
        override val parametersSchema: JsonObject = buildJsonObject { }

        override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
            val result = results[minOf(calls, results.lastIndex)]
            calls++
            return result
        }
    }

    /** Планировщик, который всегда предлагает один и тот же альтернативный шаг. */
    private class AlwaysReplanPlanner(
        private val alternativeToolId: String,
        parser: ToolCallParser
    ) : CognitivePlanner(parser) {
        var replanCalls = 0
            private set

        override fun replan(
            currentPlan: ExecutionPlan,
            failedStep: PlanStep,
            observation: StepObservation.StepFailed,
            attemptNumber: Int
        ): ExecutionPlan? {
            replanCalls++
            if (attemptNumber > 2) return null
            return ExecutionPlan(
                goal = currentPlan.goal,
                explanation = "alternative #$attemptNumber",
                steps = listOf(
                    PlanStep(
                        toolCall = ToolCall(alternativeToolId, buildJsonObject { }),
                        description = "Альтернатива $attemptNumber",
                        isCritical = true
                    )
                )
            )
        }
    }

    private fun buildLoop(
        tools: Set<OmniTool>,
        planner: CognitivePlanner,
        continuation: PlanContinuation = PlanContinuation()
    ): AgentCognitiveLoop {
        val registry = ToolRegistry(tools, ToolDiscoveryEngine(SemanticTextMatcher()))
        val executor = ToolExecutor(registry, ToolPermissionManager(FakeCapabilityRegistry.create()))
        val workingMemory = WorkingMemory(ReferenceResolver())
        return AgentCognitiveLoop(planner, executor, AgentObservationEngine(workingMemory), continuation)
    }

    private fun planOf(vararg toolIds: String, critical: Boolean = true) = ExecutionPlan(
        goal = "test goal",
        steps = toolIds.map {
            PlanStep(toolCall = ToolCall(it, buildJsonObject { }), description = it, isCritical = critical)
        }
    )

    @Test
    fun `successful plan completes without replanning`() = runBlocking {
        val parser = ToolCallParser(Json { ignoreUnknownKeys = true })
        val planner = AlwaysReplanPlanner("device.fallback", parser)
        val tool = ScriptedTool("device.volume", listOf(ToolExecutionResult.success("Громкость установлена")))
        val loop = buildLoop(setOf(tool), planner)

        val summary = loop.runPlan(planOf("device.volume"))

        assertTrue(summary.isAllSuccessful)
        assertEquals(0, planner.replanCalls)
        assertEquals(1, tool.calls)
    }

    @Test
    fun `failing step triggers at most MAX_REPLANS replans`() = runBlocking {
        val parser = ToolCallParser(Json { ignoreUnknownKeys = true })
        val planner = AlwaysReplanPlanner("device.always_fails", parser)
        // Инструмент падает всегда — цикл обязан остановиться по лимиту.
        val tool = ScriptedTool("device.always_fails", listOf(ToolExecutionResult.failure("boom", "E")))
        val loop = buildLoop(setOf(tool), planner)

        val summary = loop.runPlan(planOf("device.always_fails"))

        assertFalse(summary.isAllSuccessful)
        assertEquals(
            "Planner must be asked to replan no more than MAX_REPLANS times",
            AgentCognitiveLoop.MAX_REPLANS,
            planner.replanCalls
        )
        // 1 исходный вызов + по одному на каждый replan
        assertEquals(AgentCognitiveLoop.MAX_REPLANS + 1, tool.calls)
    }

    @Test
    fun `loop terminates and never exceeds step budget`() = runBlocking {
        val parser = ToolCallParser(Json { ignoreUnknownKeys = true })
        val planner = AlwaysReplanPlanner("device.always_fails", parser)
        val tool = ScriptedTool("device.always_fails", listOf(ToolExecutionResult.failure("boom", "E")))
        val loop = buildLoop(setOf(tool), planner)

        val summary = loop.runPlan(planOf("device.always_fails"))

        assertTrue("Loop must terminate", summary.observations.isNotEmpty())
        assertTrue(
            "Step budget must never be exceeded",
            tool.calls <= AgentCognitiveLoop.MAX_TOTAL_STEPS
        )
    }

    @Test
    fun `replan can rescue a failing step`() = runBlocking {
        val parser = ToolCallParser(Json { ignoreUnknownKeys = true })
        val planner = AlwaysReplanPlanner("device.backup", parser)
        val failing = ScriptedTool("device.primary", listOf(ToolExecutionResult.failure("boom", "E")))
        val backup = ScriptedTool("device.backup", listOf(ToolExecutionResult.success("Сработала альтернатива")))
        val loop = buildLoop(setOf(failing, backup), planner)

        val summary = loop.runPlan(planOf("device.primary"))

        assertEquals(1, planner.replanCalls)
        assertEquals(1, backup.calls)
        assertEquals("Не удалось: boom. Сработала альтернатива.", summary.finalVoiceSummary)
    }

    @Test
    fun `the same refusal is said once and a finished sentence keeps one full stop`() = runBlocking {
        val parser = ToolCallParser(Json { ignoreUnknownKeys = true })
        val tool = ScriptedTool("device.always_fails", listOf(ToolExecutionResult.failure("Нет связи.", "E")))
        val loop = buildLoop(setOf(tool), AlwaysReplanPlanner("device.always_fails", parser))

        val summary = loop.runPlan(planOf("device.always_fails"))

        assertEquals("Не удалось: Нет связи.", summary.finalVoiceSummary)
    }

    @Test
    fun `android restriction does not trigger replanning`() = runBlocking {
        val parser = ToolCallParser(Json { ignoreUnknownKeys = true })
        val planner = AlwaysReplanPlanner("device.backup", parser)
        // Bluetooth нельзя включить программно — перепланирование бессмысленно.
        val blocked = ScriptedTool(
            "device.bluetooth",
            listOf(ToolExecutionResult.userActionRequired("Откройте настройки Bluetooth", "REQUIRES_USER"))
        )
        val loop = buildLoop(setOf(blocked), planner)

        val summary = loop.runPlan(planOf("device.bluetooth"))

        assertEquals("Re-plan cannot bypass Android restrictions", 0, planner.replanCalls)
        assertEquals(1, blocked.calls)
        assertFalse(summary.isAllSuccessful)
        assertTrue(summary.finalVoiceSummary.contains("Bluetooth"))
    }

    @Test
    fun `unsupported capability aborts without replanning`() = runBlocking {
        val parser = ToolCallParser(Json { ignoreUnknownKeys = true })
        val planner = AlwaysReplanPlanner("device.backup", parser)
        val unsupported = ScriptedTool(
            "device.screenshot",
            listOf(ToolExecutionResult.unsupported("Android 10 не умеет", "UNSUPPORTED"))
        )
        val loop = buildLoop(setOf(unsupported), planner)

        val summary = loop.runPlan(planOf("device.screenshot"))

        assertEquals(0, planner.replanCalls)
        assertFalse(summary.isAllSuccessful)
    }

    @Test
    fun `non critical failure lets the rest of the plan continue`() = runBlocking {
        val parser = ToolCallParser(Json { ignoreUnknownKeys = true })
        val planner = object : CognitivePlanner(parser) {
            override fun replan(
                currentPlan: ExecutionPlan,
                failedStep: PlanStep,
                observation: StepObservation.StepFailed,
                attemptNumber: Int
            ): ExecutionPlan? = null
        }
        val failing = ScriptedTool("device.flaky", listOf(ToolExecutionResult.failure("boom", "E")))
        val working = ScriptedTool("system.battery", listOf(ToolExecutionResult.success("Заряд 80%")))
        val loop = buildLoop(setOf(failing, working), planner)

        val summary = loop.runPlan(planOf("device.flaky", "system.battery", critical = false))

        assertEquals("Second step must still run", 1, working.calls)
        assertFalse(summary.isAllSuccessful)
    }

    @Test
    fun `confirmation pauses the loop and reports pending call`() = runBlocking {
        val parser = ToolCallParser(Json { ignoreUnknownKeys = true })
        val planner = AlwaysReplanPlanner("device.backup", parser)
        val call = ToolCall("communication.sms", buildJsonObject { })
        val needsConfirmation = ScriptedTool(
            "communication.sms",
            listOf(ToolExecutionResult.requiresConfirmation("Подтвердите отправку", call))
        )
        val loop = buildLoop(setOf(needsConfirmation), planner)

        val summary = loop.runPlan(planOf("communication.sms"))

        assertNotNull(summary.pendingConfirmation)
        assertFalse(summary.isAllSuccessful)
        assertEquals(0, planner.replanCalls)
    }

    @Test
    fun `steps after a confirmation run once it is confirmed`() = runBlocking {
        val parser = ToolCallParser(Json { ignoreUnknownKeys = true })
        val planner = AlwaysReplanPlanner("device.backup", parser)
        val smsCall = ToolCall("communication.sms", buildJsonObject { })
        val sms = ScriptedTool(
            "communication.sms",
            listOf(ToolExecutionResult.requiresConfirmation("Подтвердите отправку", smsCall))
        )
        val volume = ScriptedTool("device.volume", listOf(ToolExecutionResult.success("Громкость 70%")))
        val continuation = PlanContinuation()
        val loop = buildLoop(setOf(sms, volume), planner, continuation)
        val plan = planOf("communication.sms", "device.volume")

        val summary = loop.runPlan(plan)

        assertNotNull(summary.pendingConfirmation)
        assertEquals(0, volume.calls)
        val rest = continuation.take(plan.steps.first().toolCall.callId)
        assertNotNull(rest)
        val restText = rest!!.invoke()
        assertEquals(1, volume.calls)
        assertTrue(restText.contains("Громкость 70%"))
        // Второй раз остаток не выполняется.
        assertNull(continuation.take(plan.steps.first().toolCall.callId))
    }

    @Test
    fun `MAX_REPLANS constant is two`() {
        assertEquals(2, AgentCognitiveLoop.MAX_REPLANS)
    }

    // =========================================================================
    // VERIFY phase: шаг засчитывается только после проверки экрана
    // =========================================================================

    @Test
    fun `step with verify passes when expected text is on screen`() = runBlocking {
        val parser = ToolCallParser(Json { ignoreUnknownKeys = true })
        val planner = AlwaysReplanPlanner("device.backup", parser)
        val openApp = ScriptedTool("device.open_app", listOf(ToolExecutionResult.success("YouTube открыт")))
        // Экран после открытия: поле поиска и результаты присутствуют.
        val screenReader = ScriptedTool(
            "accessibility.screen_reader",
            listOf(ToolExecutionResult.success("YouTube, поиск, UFC, бой вечера"))
        )
        val loop = buildLoop(setOf(openApp, screenReader), planner)

        val plan = ExecutionPlan(
            goal = "Открыть YouTube и найти UFC",
            explanation = "",
            steps = listOf(
                PlanStep(
                    toolCall = ToolCall("device.open_app", buildJsonObject { }),
                    description = "Открыть YouTube",
                    verifyScreenContains = "UFC"
                )
            )
        )

        val summary = loop.runPlan(plan)

        assertTrue("Goal is verified when expected text is on screen", summary.isAllSuccessful)
        assertEquals("VERIFY reads the screen exactly once", 1, screenReader.calls)
        assertEquals("No replan needed when verify passes", 0, planner.replanCalls)
    }

    @Test
    fun `step fails verification when expected text is missing and replans`() = runBlocking {
        val parser = ToolCallParser(Json { ignoreUnknownKeys = true })
        // Планировщик, который НЕ предлагает альтернатив (verify-провал честный).
        val planner = object : CognitivePlanner(parser) {
            override fun replan(
                currentPlan: ExecutionPlan,
                failedStep: PlanStep,
                observation: StepObservation.StepFailed,
                attemptNumber: Int
            ): ExecutionPlan? = null
        }
        val openApp = ScriptedTool("device.open_app", listOf(ToolExecutionResult.success("YouTube открыт")))
        // Экран открылся, но искомого текста НЕТ — цель не достигнута.
        val screenReader = ScriptedTool(
            "accessibility.screen_reader",
            listOf(ToolExecutionResult.success("YouTube, главная страница, без результатов"))
        )
        val loop = buildLoop(setOf(openApp, screenReader), planner)

        val plan = ExecutionPlan(
            goal = "Открыть YouTube и найти UFC",
            explanation = "",
            steps = listOf(
                PlanStep(
                    toolCall = ToolCall("device.open_app", buildJsonObject { }),
                    description = "Открыть YouTube",
                    isCritical = false,
                    verifyScreenContains = "UFC"
                )
            )
        )

        val summary = loop.runPlan(plan)

        assertFalse("Verify failure must not report success", summary.isAllSuccessful)
        assertEquals(1, screenReader.calls)
        assertTrue(
            "Voice summary must honestly report that goal was not confirmed",
            summary.finalVoiceSummary.contains("не найден", ignoreCase = true)
        )
    }
    // ---------------- Accessibility Lockdown: screen content flag ----------------

    @Test
    fun `successful screen reader step marks summary as screen content`() = runBlocking {
        val tool = ScriptedTool(
            "accessibility.screen_reader",
            listOf(ToolExecutionResult.success("Баланс 150 000 на экране"))
        )
        val loop = buildLoop(setOf(tool), AlwaysReplanPlanner("device.fallback", ToolCallParser(Json { ignoreUnknownKeys = true })))

        val summary = loop.runPlan(planOf("accessibility.screen_reader"))

        assertTrue(summary.isAllSuccessful)
        assertTrue(
            "summary обязан быть помечен как экральный контент",
            summary.containsScreenContent
        )
    }

    private class EchoTool(override val toolId: String) : OmniTool {
        val received = mutableListOf<JsonObject>()
        override val description = toolId
        override val category = ToolCategory.DEVICE
        override val riskLevel = ToolRisk.SAFE
        override val parametersSchema: JsonObject = buildJsonObject { }
        override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
            received += arguments
            return ToolExecutionResult.success("Готово")
        }
    }

    private fun lookThenUse(found: ToolExecutionResult): Pair<EchoTool, com.omnix.assistant.agent.planner.PlanExecutionSummary> {
        val use = EchoTool("device.use")
        val planner = object : CognitivePlanner(ToolCallParser(Json { ignoreUnknownKeys = true })) {
            override fun replan(
                currentPlan: ExecutionPlan, failedStep: PlanStep, observation: StepObservation.StepFailed, attemptNumber: Int
            ): ExecutionPlan? = null
        }
        val loop = buildLoop(setOf(ScriptedTool("device.look", listOf(found)), use), planner)
        val steps = listOf(
            ToolCall("device.look", buildJsonObject { }),
            ToolCall("device.use", buildJsonObject { put("text", "номер $1.number") })
        )
        val plan = ExecutionPlan(goal = "", steps = steps.map { PlanStep(toolCall = it) })
        return use to runBlocking { loop.runPlan(plan) }
    }

    @Test
    fun `the second step gets what the first one found and the answer stays on the phone`() {
        val (use, summary) = lookThenUse(ToolExecutionResult.success("Нашёл.", data = buildJsonObject { put("number", "+99365111111") }))
        assertEquals("\"номер +99365111111\"", use.received.single()["text"].toString())
        assertTrue(summary.isAllSuccessful)
        assertTrue(PhoneOnlyText.isMarked(summary.finalVoiceSummary))
    }

    @Test
    fun `a step that needs what was not found is not run`() {
        val (use, summary) = lookThenUse(ToolExecutionResult.success("Пусто."))
        assertTrue(use.received.isEmpty())
        assertFalse(summary.isAllSuccessful)
        assertTrue(summary.finalVoiceSummary, summary.finalVoiceSummary.contains(StepResults.NOT_FOUND))
    }

    @Test
    fun `non screen steps do not mark screen content`() = runBlocking {
        val tool = ScriptedTool("device.volume", listOf(ToolExecutionResult.success("Громкость установлена")))
        val loop = buildLoop(setOf(tool), AlwaysReplanPlanner("device.fallback", ToolCallParser(Json { ignoreUnknownKeys = true })))

        val summary = loop.runPlan(planOf("device.volume"))

        assertTrue(summary.isAllSuccessful)
        assertFalse(summary.containsScreenContent)
    }

}
