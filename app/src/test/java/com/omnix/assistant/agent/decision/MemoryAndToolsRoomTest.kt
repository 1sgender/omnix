package com.omnix.assistant.agent.decision

import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.discovery.ToolDiscoveryEngine
import com.omnix.assistant.agent.memory.semantic.SemanticTextMatcher
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.registry.ToolRegistry
import com.omnix.assistant.core.constants.AppConstants
import com.omnix.assistant.core.result.Resource
import com.omnix.assistant.domain.repository.AIRepository
import com.omnix.assistant.domain.repository.SettingsRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Память и список команд делят один запрос: большая память не должна отнимать у модели команды. */
class MemoryAndToolsRoomTest {

    private class Tool(override val toolId: String, override val description: String) : OmniTool {
        override val category = ToolCategory.DEVICE
        override val riskLevel = ToolRisk.LOW
        override val parametersSchema: JsonObject = buildJsonObject { put("schema", "x".repeat(650)) }
        override suspend fun execute(arguments: JsonObject): ToolExecutionResult = ToolExecutionResult.success("ok")
    }

    // Как в приложении: около пятидесяти инструментов, четыре подходящих описаны подробно.
    private val tools = listOf("будильник", "музыка", "громкость", "фонарик").mapIndexed { i, word ->
        Tool("device.fitting_$i", "$word: " + "подробности ".repeat(12))
    } + (1..46).map { Tool("category.other_tool_$it", "описание ".repeat(15)) }

    private val memory = (1..27).joinToString("\n") { "• 12.12.2026: сказанное человеком номер $it про свою жизнь" }.take(1_600)

    private fun promptFor(memory: String): String {
        val prompt = slot<String>()
        val repository = mockk<AIRepository>()
        coEvery {
            repository.generateResponse(any(), capture(prompt), any(), any(), any(),
                cloudExplicitlyAllowed = any(), history = any(), requestId = any())
        } returns Resource.Success("ok")
        val settings = mockk<SettingsRepository>()
        every { settings.systemPromptFlow } returns flowOf(AppConstants.DEFAULT_SYSTEM_PROMPT)
        val registry = ToolRegistry(tools.toSet(), ToolDiscoveryEngine(SemanticTextMatcher()))
        val request = ExecutionRequest(text = "поставь будильник, включи музыку, громкость и фонарик", source = RequestSource.CHAT, memoryContext = memory)
        runBlocking { RepositoryCloudAiExecutor(repository, settings, registry, mockk()).complete(request) }
        return prompt.captured
    }

    @Test
    fun `a full memory never pushes out the list of tools`() {
        val prompt = promptFor(memory)
        assertEquals(emptyList<String>(), tools.map { it.toolId }.filter { "\"$it\"" !in prompt })
        assertTrue("сервер принимает до 9000", prompt.length <= 8_600)
    }

    @Test
    fun `memory gives way by whole lines`() {
        val kept = promptFor(memory).lines().filter { it.startsWith("• 12.12") }
        assertTrue(kept.isNotEmpty())
        assertTrue(kept.all { it in memory.lines() })
    }

    @Test
    fun `a usual request does not grow`() {
        assertTrue(promptFor("").length <= 7_800)
        assertTrue(promptFor(memory.take(800)).length <= 7_800)
    }
}
