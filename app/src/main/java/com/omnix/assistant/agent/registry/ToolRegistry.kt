package com.omnix.assistant.agent.registry

import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.discovery.ToolDiscoveryEngine
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ToolRegistry @Inject constructor(
    tools: Set<@JvmSuppressWildcards OmniTool>,
    private val discoveryEngine: ToolDiscoveryEngine
) {
    private val toolsById: Map<String, OmniTool>
    private val toolsByName: Map<String, OmniTool>

    init {
        require(tools.none { it.toolId.isBlank() }) { "Tool id must not be blank" }
        val duplicateIds = tools.groupBy { it.toolId }.filterValues { it.size > 1 }.keys
        require(duplicateIds.isEmpty()) { "Duplicate tool ids: ${duplicateIds.joinToString()}" }

        val aliases = tools.groupBy { it.name.substringAfterLast(".") }
        val duplicateAliases = aliases.filterValues { it.size > 1 }.keys
        require(duplicateAliases.isEmpty()) { "Duplicate tool aliases: ${duplicateAliases.joinToString()}" }

        toolsById = tools.associateBy { it.toolId }
        toolsByName = tools.associateBy { it.name.substringAfterLast(".") }
    }

    fun getTool(identifier: String): OmniTool? {
        return toolsById[identifier] ?: toolsByName[identifier]
    }

    fun getAllTools(): List<OmniTool> = toolsById.values.toList()

    /**
     * Tool Discovery 2.0: Динамически отбирает 3-4 инструмента под конкретный запрос
     */
    fun discoverRelevantTools(userQuery: String, maxTools: Int = 4): List<OmniTool> {
        return discoveryEngine.discoverTools(userQuery, getAllTools(), maxTools)
    }

    /**
     * Формирует сжатый системный промпт ТОЛЬКО для найденных через Discovery инструментов
     */
    /**
     * [maxChars] — сколько символов можно занять: сервер отклоняет systemContext длиннее 8000
     * (INVALID_REQUEST, «Некорректный запрос» владельцу 13.12). Отобранные инструменты важнее
     * каталога остальных: каталог укорачивается первым.
     */
    fun buildTargetedSystemPrompt(userQuery: String, maxChars: Int = Int.MAX_VALUE): String {
        val discovered = discoverRelevantTools(userQuery)
        val detailed = discoveryEngine.buildTargetedToolsPrompt(discovered)
        val catalog = discoveryEngine.buildToolCatalogPrompt(getAllTools(), discovered, maxChars - detailed.length - 1)
        return listOf(detailed, catalog).filter { it.isNotBlank() }.joinToString("\n")
    }

}
