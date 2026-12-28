package com.omnix.assistant.agent.tools.communication

import android.content.Context
import android.net.Uri
import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.messages.IncomingMessageStore
import com.omnix.assistant.agent.messages.MessengerApp
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.tools.device.BackgroundLaunchPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/** Пишет человеку в WhatsApp, даже если он сам ещё не писал: чат открывается по номеру из контактов. */
@Singleton
class WhatsAppTool @Inject constructor(
    @ApplicationContext context: Context,
    private val contacts: ContactResolver,
    private val incoming: IncomingMessageStore
) : OmniTool {

    private val chat = ChatOpener(context, MessengerApp.WHATSAPP)

    override val toolId: String = TOOL_ID
    override val description: String =
        "Отправляет сообщение человеку в WhatsApp (recipient — имя контакта, номер или «последний звонивший», text)"
    override val category: ToolCategory = ToolCategory.COMMUNICATION
    override val riskLevel: ToolRisk = ToolRisk.CONFIRMATION_REQUIRED
    override val isOffline: Boolean = true
    override val mayDiscloseUserContentExternally: Boolean = true
    override val requiresForeground: Boolean = true
    override val executionTimeoutMs: Long = BackgroundLaunchPolicy.BUDGET_MS + ChatOpener.SEND_WAIT_MS

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("recipient") {
                put("type", "string")
                put("description", "Кому: имя контакта или номер телефона")
            }
            putJsonObject("text") {
                put("type", "string")
                put("description", "Готовый текст сообщения, без заглушек")
            }
        }
        put("required", buildJsonArray {
            add(JsonPrimitive("recipient"))
            add(JsonPrimitive("text"))
        })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val text = MessageArgs.message(arguments)
        val recipient = MessageArgs.recipient(arguments)
        if (text.isEmpty()) return ToolExecutionResult.failure("Не понял, что написать в WhatsApp", "MISSING_TEXT")
        if (recipient.isEmpty()) return ToolExecutionResult.failure("Не понял, кому написать в WhatsApp", "MISSING_RECIPIENT")
        return send(recipient, text.take(MAX_TEXT_CHARS), MessageArgs.label(arguments))
    }

    suspend fun send(recipient: String, text: String, label: String = recipient): ToolExecutionResult {
        chat.installedPackage() ?: return ToolExecutionResult.failure(NOT_INSTALLED, "APP_NOT_INSTALLED")
        incoming.findTarget(recipient, MessengerApp.WHATSAPP)?.let { target ->
            if (incoming.channelFor(target)?.send(text) == true) {
                incoming.markChatHeard(target.notificationKey)
                return ToolExecutionResult.success("Отправил в WhatsApp: ${target.label}.")
            }
        }
        return when (val contact = contacts.resolve(recipient)) {
            is ContactResolution.Resolved -> {
                val link = Uri.parse("whatsapp://send?phone=${chat.internationalDigits(contact.phoneNumber)}&text=${Uri.encode(text)}")
                chat.send(link, contact.displayName ?: label, text) {
                    ToolExecutionResult.failure("WhatsApp не открыл этот чат.", "WHATSAPP_OPEN_ERROR")
                }
            }
            is ContactResolution.Ambiguous ->
                ToolExecutionResult.failure(ambiguityMessage(contact.candidates), "AMBIGUOUS_RECIPIENT")
            is ContactResolution.PermissionRequired -> ToolExecutionResult.permissionRequired(
                "Чтобы найти номер контакта «$recipient», нужен доступ к контактам", contact.permissions
            )
            is ContactResolution.NotFound ->
                ToolExecutionResult.failure("Контакт «$recipient» не найден в телефонной книге, сообщение не отправлено", "CONTACT_NOT_FOUND")
        }
    }

    companion object {
        const val TOOL_ID = "communication.whatsapp"
        private const val NOT_INSTALLED = "WhatsApp не установлен на этом телефоне"
        private const val MAX_TEXT_CHARS = 4_000
    }
}
