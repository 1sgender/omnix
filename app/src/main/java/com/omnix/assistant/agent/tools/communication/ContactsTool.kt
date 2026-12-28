package com.omnix.assistant.agent.tools.communication

import android.Manifest
import com.omnix.assistant.agent.calls.PhoneReference
import com.omnix.assistant.agent.calls.SpokenPeople
import com.omnix.assistant.agent.capability.CapabilityStatus
import com.omnix.assistant.agent.capability.DangerLevel
import com.omnix.assistant.agent.capability.DeviceCapability
import com.omnix.assistant.agent.capability.DeviceCapabilityRegistry
import com.omnix.assistant.agent.capability.ToolCapabilityContract
import com.omnix.assistant.agent.contacts.ContactBook
import com.omnix.assistant.agent.contacts.NewContactDialog
import com.omnix.assistant.agent.core.CapabilityAwareTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import kotlinx.serialization.json.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Телефонная книга: найти номер или записать новый. Номер можно назвать словами («последний
 * звонивший»): телефон берёт его из журнала звонков, а спрашивает только имя, которого там нет.
 */
@Singleton
class ContactsTool @Inject constructor(
    private val capabilities: DeviceCapabilityRegistry,
    private val contactResolver: ContactResolver,
    private val people: SpokenPeople,
    private val book: ContactBook,
    private val dialog: NewContactDialog
) : CapabilityAwareTool {

    override val toolId: String = TOOL_ID
    override val description: String =
        "Телефонная книга: находит номер (action=find, name) и записывает новый контакт (action=add, number, name). " +
            "number — цифры или «последний звонивший», «последний пропущенный», «автор последней смс»: номер телефон найдёт сам"
    override val category: ToolCategory = ToolCategory.COMMUNICATION
    override val riskLevel: ToolRisk = ToolRisk.LOW
    override val isOffline: Boolean = true

    override val capabilityContract = ToolCapabilityContract(
        capabilities = setOf(DeviceCapability.READ_CONTACTS),
        requiredPermissions = listOf(Manifest.permission.READ_CONTACTS),
        dangerLevel = DangerLevel.LOW
    )

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(ARG_ACTION) {
                put("type", "string")
                put("description", "find — найти (по умолчанию), add — записать новый контакт")
            }
            putJsonObject(ARG_NAME) {
                put("type", "string")
                put("description", "Имя. Для add, если пользователь имени не назвал, не указывай: спросит телефон")
            }
            putJsonObject(ARG_NUMBER) {
                put("type", "string")
                put("description", "Для add: номер или слова «последний звонивший»")
            }
        }
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val name = text(arguments, ARG_NAME) ?: text(arguments, "query") ?: ""
        val number = text(arguments, ARG_NUMBER) ?: text(arguments, "phone") ?: text(arguments, "recipient") ?: ""
        val action = text(arguments, ARG_ACTION)?.lowercase() ?: if (number.isEmpty()) ACTION_FIND else ACTION_ADD
        return if (action == ACTION_ADD) add(name, number) else find(name)
    }

    private fun add(givenName: String, givenNumber: String): ToolExecutionResult {
        val reference = PhoneReference.parse(givenNumber) ?: PhoneReference.parse(givenName).takeIf { givenNumber.isEmpty() }
        val name = givenName.takeIf { PhoneReference.parse(it) == null }.orEmpty()
        val found = reference?.let(people::find)
        val missing = ((found as? SpokenPeople.Found.NeedsAccess)?.permissions.orEmpty() +
            listOf(Manifest.permission.WRITE_CONTACTS).filterNot { book.canWrite() })
        if (missing.isNotEmpty()) return ToolExecutionResult.permissionRequired(ADD_ACCESS, missing)

        val event: String
        val number: String
        when (found) {
            is SpokenPeople.Found.Nobody -> return ToolExecutionResult.failure(found.why, SpokenPeople.NOBODY).copy(staysOnPhone = true)
            is SpokenPeople.Found.Person -> {
                number = found.number
                event = "$number, ${found.event}."
            }
            else -> {
                number = ContactResolver.normalizeNumber(givenNumber)
                if (!ContactResolver.isValidNormalizedNumber(number)) {
                    return ToolExecutionResult.failure("Не понял, какой номер записать. Продиктуйте его.", "MISSING_PARAM")
                }
                event = "$number."
            }
        }
        book.nameOf(number)?.let { known ->
            return ToolExecutionResult.success("Этот номер уже есть в контактах: $known, $event").copy(staysOnPhone = true)
        }
        if (name.isEmpty()) {
            dialog.ask(number)
            return ToolExecutionResult.failure("$event Как записать этот номер?".replaceFirstChar(Char::uppercase), NEED_NAME)
                .copy(staysOnPhone = true)
        }
        if (!book.add(name, number)) {
            return ToolExecutionResult.failure("Телефон не принял новый контакт. Запишите его вручную: $number.", "CONTACT_NOT_SAVED")
                .copy(staysOnPhone = true)
        }
        return ToolExecutionResult.success(
            summary = "Записал в контакты: $name, $number.",
            data = buildJsonObject {
                put(ARG_NAME, name)
                put(ARG_NUMBER, number)
            }
        ).copy(staysOnPhone = true)
    }

    private fun find(searchName: String): ToolExecutionResult {
        if (searchName.isEmpty()) {
            return ToolExecutionResult.failure("Укажите имя для поиска", "MISSING_NAME")
        }

        val status = capabilities.statusOf(DeviceCapability.READ_CONTACTS)
        if (status is CapabilityStatus.PermissionRequired) {
            return ToolExecutionResult.permissionRequired(
                summary = "Чтобы искать контакты, нужен доступ к телефонной книге",
                permissions = status.permissions
            )
        }

        val matches = contactResolver.search(searchName)
        val result = if (matches.isNotEmpty()) {
            ToolExecutionResult.success(
                summary = "Найдено: " + matches.joinToString("; ") { "${it.first}: ${it.second}" },
                data = buildJsonObject {
                    put("query", searchName)
                    put("count", matches.size)
                    // Для следующего шага просьбы («…и отправь его номер маме»); из нескольких не выбираем.
                    matches.singleOrNull()?.let { (name, number) ->
                        put(ARG_NAME, name)
                        put(ARG_NUMBER, number)
                    }
                    put("contacts", buildJsonArray {
                        matches.forEach { (name, number) ->
                            add(buildJsonObject {
                                put("name", name)
                                put("number", number)
                            })
                        }
                    })
                }
            )
        } else {
            // Пустой результат — это корректно выполненный поиск без совпадений.
            ToolExecutionResult.success(
                summary = "Контакт «$searchName» не найден в телефонной книге",
                data = buildJsonObject {
                    put("query", searchName)
                    put("count", 0)
                }
            )
        }
        return result.copy(staysOnPhone = true)
    }

    private fun text(arguments: JsonObject, key: String): String? =
        (arguments[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    companion object {
        const val TOOL_ID = "communication.contacts"
        const val ARG_ACTION = "action"
        const val ARG_NAME = "name"
        const val ARG_NUMBER = "number"
        const val ACTION_FIND = "find"
        const val ACTION_ADD = "add"

        /** Номер найден, ждём имя: вопрос человеку, а не ошибка. */
        const val NEED_NAME = "NEED_CONTACT_NAME"
        const val ADD_ACCESS = "Чтобы записать номер самому, мне нужен доступ к контактам и журналу звонков. Разрешите в окне на экране: всё остаётся на телефоне."
    }
}
