package com.omnix.assistant.agent.tools.intelligence

import android.content.Context
import com.omnix.assistant.R
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.memory.manager.OmniMemoryManager
import com.omnix.assistant.agent.memory.model.MemoryType
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.*
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RememberFactTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val memoryManager: OmniMemoryManager
) : OmniTool {

    override val toolId: String = "memory.remember"
    override val description: String = "Сохраняет постоянный факт о пользователе в долговременную память (имя, машина, город, предпочтения, проекты)"
    override val category: ToolCategory = ToolCategory.INTELLIGENCE
    override val riskLevel: ToolRisk = ToolRisk.SAFE
    override val isOffline: Boolean = true

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("key") {
                put("type", "string")
                put("description", "Ключ факта (например: user.name, user.car, user.city)")
            }
            putJsonObject("value") {
                put("type", "string")
                put("description", "Значение факта (например: Александр, BMW M5, Москва)")
            }
            putJsonObject("fact") {
                put("type", "string")
                put(
                    "description",
                    "Указывай всегда: тот же факт одной фразой, словами и на языке пользователя " +
                        "(например: мой любимый цвет — зелёный). Её увидит человек"
                )
            }
        }
        put("required", buildJsonArray { add("fact") })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val key = arguments["key"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val value = arguments["value"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val fact = arguments["fact"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        // Модель часто присылает одну фразу без служебного ключа — её и достаточно (Alcatel, 23.12).
        if (fact.isEmpty() && value.isEmpty()) {
            return ToolExecutionResult.failure("Не понял, что запомнить. Скажите это одной фразой.", "MISSING_PARAMS")
        }
        val keyed = key.isNotEmpty() && value.isNotEmpty()

        memoryManager.remember(
            type = MemoryType.FACT,
            content = fact.ifEmpty { if (keyed) "$key: $value" else value },
            key = key.takeIf { keyed },
            value = value.takeIf { keyed },
            importance = 0.9f
        )

        // Отката нет намеренно: сбой следующего шага плана не повод стирать то, что просили запомнить.
        // Ключ («user.favorite_color») — служебный, человеку его не показываем.
        return ToolExecutionResult.success(
            context.getString(R.string.omnix_memory_remembered, fact.ifEmpty { value }.trimEnd('.'))
        )
    }
}
