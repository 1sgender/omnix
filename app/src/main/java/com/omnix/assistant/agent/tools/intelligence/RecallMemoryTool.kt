package com.omnix.assistant.agent.tools.intelligence

import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.memory.manager.OmniMemoryManager
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import kotlinx.serialization.json.*
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RecallMemoryTool @Inject constructor(
    private val memoryManager: OmniMemoryManager
) : OmniTool {

    override val toolId: String = "memory.recall"
    override val description: String = "Ищет факты о пользователе в долговременной семантической памяти OMNIX"
    override val category: ToolCategory = ToolCategory.INTELLIGENCE
    override val riskLevel: ToolRisk = ToolRisk.SAFE
    override val isOffline: Boolean = true

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("query") {
                put("type", "string")
                put("description", "Что нужно вспомнить о пользователе")
            }
        }
        put("required", buildJsonArray { add("query") })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        // ИИ иногда зовёт поиск без запроса — тогда ищем по самой фразе человека (аудит 24.12).
        val query = arguments["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifEmpty { memoryManager.workingMemory.getLastMessage().orEmpty() }
        val memories = memoryManager.recall(query, limit = 4)

        if (memories.isEmpty()) {
            return ToolExecutionResult.success("В памяти пока нет информации по запросу '$query'")
        }

        val summary = memories.joinToString("; ") { it.content }
        val dataObj = buildJsonObject {
            put("count", memories.size)
        }

        return ToolExecutionResult.success("Найдено в памяти: $summary", data = dataObj)
    }
}
