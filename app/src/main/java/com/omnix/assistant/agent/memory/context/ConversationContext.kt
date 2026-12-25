package com.omnix.assistant.agent.memory.context

/** Вид того, с чем OMNIX только что работал: «напиши ему» и «какая там погода» — про разное. */
enum class ContextSlot {
    APP,
    CONTACT,
    FILE,
    LOCATION,
    CONVERSATION
}

/**
 * Структурированный контекст диалога.
 *
 * В слоты попадает только сделанное: кому звонили, что открывали, про какое место смотрели погоду.
 * [lastMessage] — последняя реплика пользователя.
 */
data class ConversationContext(
    val lastApp: String? = null,
    val lastContact: String? = null,
    val lastFile: String? = null,
    val lastLocation: String? = null,
    val lastAction: String? = null,
    val activeTask: String? = null,
    val lastConversation: String? = null,
    val lastMessage: String? = null
) {
    fun with(slot: ContextSlot, value: String): ConversationContext {
        val clean = value.trim()
        if (clean.isEmpty()) return this
        return when (slot) {
            ContextSlot.APP -> copy(lastApp = clean)
            ContextSlot.CONTACT -> copy(lastContact = clean)
            ContextSlot.FILE -> copy(lastFile = clean)
            ContextSlot.LOCATION -> copy(lastLocation = clean)
            ContextSlot.CONVERSATION -> copy(lastConversation = clean)
        }
    }

    fun isEmpty(): Boolean = listOfNotNull(
        lastApp, lastContact, lastFile, lastLocation, lastConversation
    ).isEmpty()

    fun summary(): String {
        val parts = buildList {
            lastApp?.let { add("недавно открывали приложение: $it") }
            lastContact?.let { add("кому звонили или писали: $it") }
            lastLocation?.let { add("про какое место смотрели погоду: $it") }
            lastFile?.let { add("файл: $it") }
            lastConversation?.let { add("диалог: $it") }
            activeTask?.let { add("текущая задача: $it") }
            lastAction?.let { add("последнее действие: $it") }
        }
        return if (parts.isEmpty()) "" else "Текущий контекст: ${parts.joinToString(", ")}"
    }
}
