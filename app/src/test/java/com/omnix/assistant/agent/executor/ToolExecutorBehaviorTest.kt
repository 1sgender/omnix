package com.omnix.assistant.agent.executor

import com.omnix.assistant.agent.capability.FakeCapabilityRegistry
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.discovery.ToolDiscoveryEngine
import com.omnix.assistant.agent.memory.semantic.SemanticTextMatcher
import com.omnix.assistant.agent.model.ToolCall
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolExecutionStatus
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.registry.ToolRegistry
import com.omnix.assistant.agent.safety.ToolPermissionManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.omnix.assistant.agent.policy.ActionOrigin
import com.omnix.assistant.core.permission.PermissionPrompts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ToolExecutorBehaviorTest {

    private class ScriptedTool(
        override val toolId: String,
        override val executionTimeoutMs: Long = 4_000,
        override val isOffline: Boolean = true,
        override val mayDiscloseUserContentExternally: Boolean = !isOffline,
        override val requiredPermissions: List<String> = emptyList(),
        riskLevelForPolicy: ToolRisk = ToolRisk.SAFE,
        private val implicitPrivacyContext: List<String> = emptyList(),
        override val contactIsRecipient: Boolean = false,
        override val locationIsPurpose: Boolean = false,
        private val run: suspend () -> ToolExecutionResult
    ) : OmniTool {
        override val description = toolId
        override val category = ToolCategory.SYSTEM
        override val parametersSchema: JsonObject = buildJsonObject { }
        override val riskLevel = riskLevelForPolicy
        val rollbacks = AtomicInteger(0)
        val verifications = AtomicInteger(0)

        /** Трансформация draft в verify(): по умолчанию pass-through (как в контракте). */
        var verifyTransform: (ToolExecutionResult) -> ToolExecutionResult = { it }

        override fun externalPrivacyContext(arguments: JsonObject): List<String> = implicitPrivacyContext
        override suspend fun execute(arguments: JsonObject) = run()
        override suspend fun verify(arguments: JsonObject, draft: ToolExecutionResult): ToolExecutionResult {
            verifications.incrementAndGet()
            return verifyTransform(draft)
        }
        override suspend fun rollback(arguments: JsonObject, rollbackData: JsonObject?): Boolean {
            rollbacks.incrementAndGet()
            return true
        }
    }

    private fun executor(vararg tools: OmniTool): ToolExecutor {
        val registry = ToolRegistry(
            tools.toSet(),
            ToolDiscoveryEngine(SemanticTextMatcher())
        )
        return ToolExecutor(registry, ToolPermissionManager(FakeCapabilityRegistry.create()))
    }

    private fun call(id: String) = ToolCall(id, buildJsonObject { })

    @Test
    fun `tool timeout is normalized without escaping exception`() = runBlocking {
        val slow = ScriptedTool("slow", executionTimeoutMs = 20) {
            delay(200)
            ToolExecutionResult.success("late")
        }

        val result = executor(slow).execute(call("slow"))

        assertEquals(ToolExecutionStatus.TIMEOUT, result.status)
        assertEquals("ExecutionTimeoutException", result.error)
    }

    @Test
    fun `background or direct external tool cannot bypass privacy classification`() = runBlocking {
        val calls = AtomicInteger(0)
        val external = ScriptedTool("intelligence.web_search", isOffline = false) {
            calls.incrementAndGet()
            ToolExecutionResult.success("must not execute")
        }
        val result = executor(external).execute(
            ToolCall(
                external.toolId,
                buildJsonObject { put("query", "password=background-secret") }
            )
        )

        assertEquals(ToolExecutionStatus.FAILURE, result.status)
        assertEquals("PRIVACY_POLICY_BLOCKED", result.error)
        assertEquals(0, calls.get())
    }

    @Test
    fun `offline handoff and implicit device data are still externally guarded`() = runBlocking {
        val calls = AtomicInteger(0)
        val share = ScriptedTool(
            toolId = "communication.share",
            isOffline = true,
            mayDiscloseUserContentExternally = true
        ) {
            calls.incrementAndGet()
            ToolExecutionResult.success("must not execute")
        }
        val location = ScriptedTool(
            toolId = "intelligence.weather",
            isOffline = false,
            implicitPrivacyContext = listOf("my current device location")
        ) {
            calls.incrementAndGet()
            ToolExecutionResult.success("must not execute")
        }
        val executor = executor(share, location)

        val shareResult = executor.execute(
            ToolCall(share.toolId, buildJsonObject { put("text", "password=handoff-secret") })
        )
        val locationResult = executor.execute(ToolCall(location.toolId, buildJsonObject { }))

        assertEquals("PRIVACY_POLICY_BLOCKED", shareResult.error)
        assertEquals("PRIVACY_POLICY_BLOCKED", locationResult.error)
        assertEquals(0, calls.get())
    }

    @Test
    fun `weather here is allowed for a location-purpose tool but secrets still block`() = runBlocking {
        val calls = AtomicInteger(0)
        val weather = ScriptedTool(
            toolId = "test.weather_here",
            isOffline = false,
            implicitPrivacyContext = listOf("my current device location"),
            locationIsPurpose = true
        ) {
            calls.incrementAndGet()
            ToolExecutionResult.success("weather")
        }
        val executor = executor(weather)

        val allowed = executor.execute(ToolCall(weather.toolId, buildJsonObject { }))
        val blocked = executor.execute(
            ToolCall(weather.toolId, buildJsonObject { put("location", "password=weather-secret") })
        )

        assertEquals(
            "allowed: status=${allowed.status} error=${allowed.error} summary=${allowed.summary}",
            ToolExecutionStatus.SUCCESS,
            allowed.status
        )
        assertEquals("blocked: status=${blocked.status}", "PRIVACY_POLICY_BLOCKED", blocked.error)
        assertEquals("tool runs", 1, calls.get())
    }

    @Test
    fun `call to a named contact is not blocked but secrets in a call still are`() = runBlocking {
        val calls = AtomicInteger(0)
        val callTool = ScriptedTool(
            toolId = "test.recipient_handoff",
            isOffline = true,
            mayDiscloseUserContentExternally = true,
            contactIsRecipient = true
        ) {
            calls.incrementAndGet()
            ToolExecutionResult.success("calling")
        }
        val executor = executor(callTool)

        val allowed = executor.execute(
            ToolCall(callTool.toolId, buildJsonObject { put("contact", "мама") })
        )
        val blocked = executor.execute(
            ToolCall(
                callTool.toolId,
                buildJsonObject {
                    put("contact", "мама")
                    put("note", "password=call-secret")
                }
            )
        )

        assertEquals(
            "allowed: status=${allowed.status} error=${allowed.error} summary=${allowed.summary}",
            ToolExecutionStatus.SUCCESS,
            allowed.status
        )
        assertEquals("blocked: status=${blocked.status}", "PRIVACY_POLICY_BLOCKED", blocked.error)
        assertEquals("tool runs", 1, calls.get())
    }

    @Test
    fun `batch execution cannot bypass external tool privacy classification`() = runBlocking {
        val calls = AtomicInteger(0)
        val external = ScriptedTool("intelligence.web_search", isOffline = false) {
            calls.incrementAndGet()
            ToolExecutionResult.success("must not execute")
        }

        val results = executor(external).executeAll(
            listOf(
                ToolCall(
                    external.toolId,
                    buildJsonObject { put("query", "Bearer batch-sensitive-token") }
                )
            )
        )

        assertEquals(ToolExecutionStatus.FAILURE, results.single().status)
        assertEquals("PRIVACY_POLICY_BLOCKED", results.single().error)
        assertEquals(0, calls.get())
    }

    @Test
    fun `normal external tool arguments remain allowed`() = runBlocking {
        val calls = AtomicInteger(0)
        val external = ScriptedTool("intelligence.web_search", isOffline = false) {
            calls.incrementAndGet()
            ToolExecutionResult.success("ok")
        }
        val result = executor(external).execute(
            ToolCall(external.toolId, buildJsonObject { put("query", "weather tomorrow") })
        )

        assertTrue(result.isSuccess)
        assertEquals(1, calls.get())
    }

    @Test
    fun `caller cancellation propagates and rolls back completed workflow steps`() = runBlocking {
        val first = ScriptedTool("first") {
            ToolExecutionResult.success(
                "first done",
                data = buildJsonObject { put("changed", true) },
                rollbackData = buildJsonObject { put("previous", false) }
            )
        }
        val secondStarted = CompletableDeferred<Unit>()
        val second = ScriptedTool("second") {
            secondStarted.complete(Unit)
            awaitCancellation()
        }
        val executor = executor(first, second)

        val job = launch {
            executor.executeAll(listOf(call("first"), call("second")))
        }
        secondStarted.await()
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertEquals(1, first.rollbacks.get())
        assertEquals(0, second.rollbacks.get())
    }

    // ============================================================
    // Единый контракт: Execution → Verification → Result
    // ============================================================

    @Test
    fun `executor runs verification after successful execution and returns its verdict`() = runBlocking {
        val tool = ScriptedTool("verify.tool") {
            ToolExecutionResult.success("draft: applied")
        }
        tool.verifyTransform = { draft -> ToolExecutionResult.success("verified: " + draft.summary) }
        val result = executor(tool).execute(call("verify.tool"))

        assertEquals(ToolExecutionStatus.SUCCESS, result.status)
        // Финальный результат — вердикт verify(), а не draft execute().
        assertEquals("verified: draft: applied", result.summary)
        assertEquals(1, tool.verifications.get())
    }

    @Test
    fun `executor skips verification when execution did not succeed`() = runBlocking {
        val tool = ScriptedTool("verify.tool") {
            ToolExecutionResult.failure("boom", "EXECUTION_FAILED")
        }
        tool.verifyTransform = { ToolExecutionResult.success("fake success") }
        val result = executor(tool).execute(call("verify.tool"))

        assertEquals(ToolExecutionStatus.FAILURE, result.status)
        assertEquals("boom", result.summary)
        assertEquals(0, tool.verifications.get())
    }

    @Test
    fun `error mapping converts security exception to permission required with declared permissions`() = runBlocking {
        val tool = ScriptedTool(
            "sec.tool",
            requiredPermissions = listOf("android.permission.SECURE")
        ) {
            throw SecurityException("denied")
        }
        // Разрешение выдано, чтобы preflight пропустил вызов и исключение
        // действительно дошло до контрактного mapError.
        val capabilities = FakeCapabilityRegistry.create().grant("android.permission.SECURE")
        val registry = ToolRegistry(setOf(tool), ToolDiscoveryEngine(SemanticTextMatcher()))
        val result = ToolExecutor(registry, ToolPermissionManager(capabilities)).execute(call("sec.tool"))

        assertEquals(ToolExecutionStatus.PERMISSION_REQUIRED, result.status)
        assertEquals(listOf("android.permission.SECURE"), result.missingPermissions)
        assertTrue(result.actionRequiresUser)
    }

    @Test
    fun `automation origin forces confirmation for messaging even when user policy allows`() = runBlocking {
        val sms = ScriptedTool("communication.sms", riskLevelForPolicy = ToolRisk.CONFIRMATION_REQUIRED) {
            ToolExecutionResult.success("отправлено")
        }
        // Политика сообщений NEVER: прямой запрос пользователя выполняется.
        val permissive = com.omnix.assistant.agent.policy.ActionPolicySettings(
            messagingPolicy = com.omnix.assistant.agent.policy.MessagingConfirmationPolicy.NEVER
        )
        val provider = object : com.omnix.assistant.agent.policy.ActionPolicySettingsProvider {
            private val state = kotlinx.coroutines.flow.MutableStateFlow(permissive)
            override val settings: kotlinx.coroutines.flow.StateFlow<com.omnix.assistant.agent.policy.ActionPolicySettings> = state
            override fun current() = state.value
            override suspend fun update(transform: (com.omnix.assistant.agent.policy.ActionPolicySettings) -> com.omnix.assistant.agent.policy.ActionPolicySettings) {
                state.value = transform(state.value)
            }
        }
        val manager = ToolPermissionManager(
            FakeCapabilityRegistry.create(),
            com.omnix.assistant.agent.policy.ActionPolicyEngine(provider)
        )
        val registry = ToolRegistry(setOf(sms), ToolDiscoveryEngine(SemanticTextMatcher()))
        val executor = ToolExecutor(registry, manager)
        val smsCall = ToolCall(
            "communication.sms",
            buildJsonObject { put("recipient", "Иван"); put("message", "привет") }
        )

        val direct = executor.execute(smsCall, com.omnix.assistant.agent.policy.ActionOrigin.USER_REQUEST)
        assertEquals(ToolExecutionStatus.SUCCESS, direct.status)

        // Автоматизация с теми же настройками — обязательное подтверждение.
        val automated = executor.execute(smsCall, com.omnix.assistant.agent.policy.ActionOrigin.AUTOMATION)
        assertEquals(ToolExecutionStatus.REQUIRES_USER_CONFIRMATION, automated.status)
    }

    @Test
    fun `error mapping never produces success from an exception`() = runBlocking {
        val tool = ScriptedTool("broken.tool") {
            throw IllegalStateException("unexpected")
        }
        val result = executor(tool).execute(call("broken.tool"))

        assertEquals(ToolExecutionStatus.FAILURE, result.status)
        assertEquals("IllegalStateException", result.error)
    }

    // --- повтор команды после выдачи разрешения ---

    private val contactsPermission = "android.permission.READ_CONTACTS"

    private fun executorWith(capabilities: FakeCapabilityRegistry, tool: OmniTool): ToolExecutor {
        val registry = ToolRegistry(setOf(tool), ToolDiscoveryEngine(SemanticTextMatcher()))
        return ToolExecutor(registry, ToolPermissionManager(capabilities))
    }

    private fun resetPrompts() {
        PermissionPrompts.cancelRetries()
        PermissionPrompts.forgetRecent()
        PermissionPrompts.clear()
    }

    @Test
    fun `automation origin does not queue a retry after permission prompt`() = runBlocking {
        resetPrompts()
        val tool = ScriptedTool("contacts.tool", requiredPermissions = listOf(contactsPermission)) {
            ToolExecutionResult.success("готово")
        }
        val executor = executorWith(FakeCapabilityRegistry.create(), tool)

        val automated = executor.execute(call("contacts.tool"), ActionOrigin.AUTOMATION)
        assertEquals(ToolExecutionStatus.PERMISSION_REQUIRED, automated.status)
        assertNull("автоматизация не ставит повтор", PermissionPrompts.takeRetry())

        executor.execute(call("contacts.tool"), ActionOrigin.USER_REQUEST)
        assertNotNull("прямой запрос пользователя ставит повтор", PermissionPrompts.takeRetry())
        resetPrompts()
    }

    @Test
    fun `retry after grant runs the command once access is granted`() = runBlocking {
        resetPrompts()
        val runs = AtomicInteger(0)
        val tool = ScriptedTool("contacts.tool", requiredPermissions = listOf(contactsPermission)) {
            runs.incrementAndGet()
            ToolExecutionResult.success("готово")
        }
        val capabilities = FakeCapabilityRegistry.create()
        val executor = executorWith(capabilities, tool)

        executor.execute(call("contacts.tool"))
        val retry = PermissionPrompts.takeRetry()
        assertNotNull(retry)
        capabilities.grant(contactsPermission)

        assertEquals("готово", retry!!.invoke())
        assertEquals(1, runs.get())
        resetPrompts()
    }

    @Test
    fun `retry after grant asks for confirmation again instead of running silently`() = runBlocking {
        resetPrompts()
        val runs = AtomicInteger(0)
        val tool = ScriptedTool(
            "communication.sms",
            requiredPermissions = listOf("android.permission.SEND_SMS"),
            riskLevelForPolicy = ToolRisk.CONFIRMATION_REQUIRED
        ) {
            runs.incrementAndGet()
            ToolExecutionResult.success("отправлено")
        }
        val capabilities = FakeCapabilityRegistry.create().grant("android.permission.SEND_SMS")
        val executor = executorWith(capabilities, tool)

        assertNull("повтор не выполняет SMS и просит повторить фразу", executor.retryAfterGrant(call("communication.sms"), ActionOrigin.USER_REQUEST))
        assertEquals(0, runs.get())
        resetPrompts()
    }

    @Test
    fun `confirmed rerun after grant does not execute a call that needs confirmation again`() = runBlocking {
        resetPrompts()
        val runs = AtomicInteger(0)
        val sms = ScriptedTool("communication.sms", riskLevelForPolicy = ToolRisk.CONFIRMATION_REQUIRED) {
            runs.incrementAndGet()
            ToolExecutionResult.success("отправлено")
        }
        val executor = executorWith(FakeCapabilityRegistry.create(), sms)

        assertNull(executor.rerunConfirmedAfterGrant(call("communication.sms")))
        assertEquals("подтверждённый давно вызов не уходит молча", 0, runs.get())

        val safe = ScriptedTool("safe.tool") {
            runs.incrementAndGet()
            ToolExecutionResult.success("сделано")
        }
        assertEquals("сделано", executorWith(FakeCapabilityRegistry.create(), safe).rerunConfirmedAfterGrant(call("safe.tool")))
        assertEquals(1, runs.get())
        resetPrompts()
    }
}
