package com.omnix.assistant.agent.tools.communication

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Чтение получателя и текста из аргументов вызова. Облачная модель не всегда называет поля
 * так, как в схеме (`recipient`/`message`): без запасных имён подтверждение говорило
 * «Отправить контакту…», а инструмент отвечал MISSING_RECIPIENT, хотя пользователь назвал имя.
 */
object MessageArgs {

    const val RECIPIENT = "recipient"

    /** Имя к номеру, который телефон нашёл сам ([com.omnix.assistant.agent.calls.SpokenPeople]); пустое — имени в контактах нет. */
    const val PHONE_NAME = "phone_name"

    private val RECIPIENT_KEYS = listOf(
        "recipient", "contact", "contact_name", "contactName", "name", "to", "receiver",
        "phone", "phone_number", "phoneNumber", "number", "who"
    )
    private val MESSAGE_KEYS = listOf("message", "text", "body", "content", "sms", "message_text")

    fun recipient(arguments: JsonObject): String = firstNonBlank(arguments, RECIPIENT_KEYS)

    fun message(arguments: JsonObject): String = firstNonBlank(arguments, MESSAGE_KEYS)

    fun withoutRecipient(arguments: JsonObject): Map<String, JsonElement> = arguments - RECIPIENT_KEYS.toSet()

    /** Кого назвать человеку: «Давут (+99365…)», если номер нашёл телефон, иначе — как сказал сам человек. */
    fun label(arguments: JsonObject): String {
        val recipient = recipient(arguments)
        val name = (arguments[PHONE_NAME] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return if (name.isEmpty()) recipient else "$name ($recipient)"
    }

    private fun firstNonBlank(arguments: JsonObject, keys: List<String>): String {
        for (key in keys) {
            val value = (arguments[key] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!value.isNullOrEmpty()) return value
        }
        return ""
    }
}
