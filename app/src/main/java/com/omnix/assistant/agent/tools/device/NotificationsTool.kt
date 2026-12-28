package com.omnix.assistant.agent.tools.device

import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.messages.NotificationShade
import com.omnix.assistant.agent.messages.ShadeNotification
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.tools.communication.MessengerToolText
import com.omnix.assistant.agent.tools.communication.NotificationAccess
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/** «Какие уведомления?», «убери уведомления»: шторка телефона целиком, а не только мессенджеры. */
@Singleton
class NotificationsTool @Inject constructor(
    private val shade: NotificationShade,
    private val access: NotificationAccess
) : OmniTool {

    override val toolId: String = TOOL_ID
    override val description: String = "Уведомления телефона от всех приложений: рассказать (action=list) или убрать из шторки (action=dismiss)"
    override val category: ToolCategory = ToolCategory.DEVICE
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = true

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(ARG_ACTION) {
                put("type", "string")
                put("description", "list — что пришло, dismiss — убрать все")
            }
        }
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        if (!access.isGranted()) return MessengerToolText.accessNeeded(access)
        if ((arguments[ARG_ACTION] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() == DISMISS) {
            return if (shade.clear()) ToolExecutionResult.success("Убрал уведомления.") else notReady()
        }
        val now = shade.current() ?: return notReady()
        return ToolExecutionResult.success(describe(now)).copy(staysOnPhone = true)
    }

    private fun notReady() =
        ToolExecutionResult.failure("Телефон ещё не показал мне уведомления. Попробуйте через минуту.", "NOTIFICATIONS_NOT_READY")

    private fun describe(all: List<ShadeNotification>): String {
        if (all.isEmpty()) return "Новых уведомлений нет."
        val lines = all.take(SHOWN).joinToString("; ") { one ->
            val words = listOf(one.title, one.text).filter { it.isNotEmpty() }.joinToString(": ").replace('\n', ' ')
            "${one.app} — ${words.take(TEXT_CHARS)}${if (words.length > TEXT_CHARS) "…" else ""}"
        }
        return if (all.size > SHOWN) "$lines. И ещё ${all.size - SHOWN}." else "$lines."
    }

    companion object {
        const val TOOL_ID = "device.notifications"
        const val ARG_ACTION = "action"
        const val LIST = "list"
        const val DISMISS = "dismiss"
        private const val SHOWN = 6
        private const val TEXT_CHARS = 120
    }
}
