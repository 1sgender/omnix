package com.omnix.assistant.agent.tools.communication

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import com.omnix.assistant.agent.capability.CapabilityStatus
import com.omnix.assistant.agent.capability.DangerLevel
import com.omnix.assistant.agent.capability.DeviceCapability
import com.omnix.assistant.agent.capability.DeviceCapabilityRegistry
import com.omnix.assistant.agent.capability.OmniCapability
import com.omnix.assistant.agent.capability.ToolCapabilityContract
import com.omnix.assistant.agent.core.CapabilityAwareTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import com.omnix.assistant.agent.tools.device.BackgroundLaunchPolicy
import com.omnix.assistant.agent.tools.device.ScreenLauncher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Call Tool v0.2.
 *
 * Разница между двумя путями теперь отражена честно:
 *  - CALL_PHONE выдано → ACTION_CALL, вызов действительно начинается (SUCCESS);
 *  - разрешения нет    → ACTION_DIAL открывает номеронабиратель с введённым
 *                        номером, но звонок НЕ совершён. Это USER_ACTION_REQUIRED,
 *                        а не SUCCESS: пользователь должен нажать кнопку вызова.
 */
@Singleton
class CallTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val capabilities: DeviceCapabilityRegistry,
    private val contactResolver: ContactResolver
) : CapabilityAwareTool {

    override val toolId: String = "communication.call"
    override val description: String =
        "Звонит человеку: по имени из контактов, по номеру или словами «последний звонивший», «последний пропущенный», " +
            "«последний набранный» — номер телефон найдёт сам"
    override val category: ToolCategory = ToolCategory.COMMUNICATION
    override val riskLevel: ToolRisk = ToolRisk.CONFIRMATION_REQUIRED
    override val isOffline: Boolean = true
    override val mayDiscloseUserContentExternally: Boolean = true
    override val requiresForeground: Boolean = true
    override val executionTimeoutMs: Long = BackgroundLaunchPolicy.BUDGET_MS

    override val capabilityContract = ToolCapabilityContract(
        capabilities = setOf(
            DeviceCapability.PLACE_CALL_DIRECTLY,
            DeviceCapability.OPEN_DIALER,
            DeviceCapability.READ_CONTACTS
        ),
        requiredPermissions = listOf(Manifest.permission.CALL_PHONE),
        dangerLevel = DangerLevel.MEDIUM,
        confirmationRequired = true
    )
    override val capability: OmniCapability = OmniCapability.Call

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("recipient") {
                put("type", "string")
                put("description", "Имя контакта, номер или «последний звонивший» / «последний пропущенный» / «последний набранный»")
            }
        }
        put("required", buildJsonArray { add("recipient") })
    }

    private val launcher = ScreenLauncher(context)

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val recipient = MessageArgs.recipient(arguments)
        if (recipient.isEmpty()) {
            return ToolExecutionResult.failure("Не указан номер или имя контакта", "MISSING_RECIPIENT")
        }

        if (capabilities.statusOf(DeviceCapability.OPEN_DIALER) is CapabilityStatus.Unsupported) {
            return ToolExecutionResult.unsupported(
                summary = "Это устройство не поддерживает телефонные вызовы",
                reason = "TELEPHONY_UNSUPPORTED"
            )
        }

        // 1. Определяем реальный номер.
        val phoneNumber = when (val resolution = contactResolver.resolve(recipient)) {
            is ContactResolution.Resolved -> resolution.phoneNumber
            is ContactResolution.Ambiguous -> return ToolExecutionResult.failure(
                summary = ambiguityMessage(resolution.candidates),
                error = "AMBIGUOUS_CONTACT"
            )
            is ContactResolution.PermissionRequired -> return ToolExecutionResult.permissionRequired(
                summary = "Чтобы найти номер контакта «$recipient», нужен доступ к контактам",
                permissions = resolution.permissions
            )
            is ContactResolution.NotFound -> return ToolExecutionResult.failure(
                summary = "Контакт «$recipient» не найден в телефонной книге, звонок не выполнен",
                error = "CONTACT_NOT_FOUND"
            )
        }

        val who = if (MessageArgs.PHONE_NAME in arguments) MessageArgs.label(arguments) else "$recipient ($phoneNumber)"
        val canCallDirectly = capabilities.statusOf(DeviceCapability.PLACE_CALL_DIRECTLY).isAvailable

        // 2. Прямой вызов при наличии разрешения. Через TelecomManager, а не startActivity(ACTION_CALL):
        // звонок из протокола, из уведомления «Подтвердить» или с погашенным экраном Android
        // молча отбрасывал как фоновый запуск, а OMNIX говорил «Звоню» (аудит 13.12).
        if (canCallDirectly) {
            return try {
                placeCall(phoneNumber)
                ToolExecutionResult.success(
                    summary = "Звоню $who",
                    data = buildJsonObject {
                        put("recipient", recipient)
                        put("phone_number", phoneNumber)
                        put("direct_call", true)
                    }
                )
            } catch (e: SecurityException) {
                ToolExecutionResult.permissionRequired(
                    summary = "Система отклонила вызов: нет разрешения CALL_PHONE",
                    permissions = listOf(Manifest.permission.CALL_PHONE)
                )
            } catch (e: android.content.ActivityNotFoundException) {
                ToolExecutionResult.failure(
                    summary = "На устройстве нет приложения для звонков",
                    error = "NO_DIALER_APP"
                )
            }
        }

        // 3. Без разрешения открываем номеронабиратель — но это НЕ состоявшийся звонок.
        val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phoneNumber")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        // Номеронабиратель — экран: из фона открываем законным путём или уведомлением.
        return launcher.open(dialIntent, "звонилку") {
            ToolExecutionResult.userActionRequired(
                summary = "Открыл номеронабиратель: $who. Нажмите кнопку вызова — " +
                    "для автоматических звонков нужно разрешение на телефон.",
                reason = "CALL_PHONE_PERMISSION_REQUIRED",
                data = buildJsonObject {
                    put("recipient", recipient)
                    put("phone_number", phoneNumber)
                    put("direct_call", false)
                    put("required_permission", Manifest.permission.CALL_PHONE)
                }
            )
        }
    }

    /**
     * Звонок без запуска активности. CALL_PHONE проверяется прямо здесь, а не только реестром
     * возможностей: его могли отозвать между проверкой и звонком — тогда SecurityException выше.
     */
    @SuppressLint("MissingPermission")
    private fun placeCall(phoneNumber: String) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("CALL_PHONE revoked")
        }
        val telecom = context.getSystemService(TelecomManager::class.java)
            ?: throw android.content.ActivityNotFoundException("no telecom service")
        telecom.placeCall(Uri.parse("tel:$phoneNumber"), Bundle())
    }
}
