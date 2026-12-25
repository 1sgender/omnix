package com.omnix.assistant.agent.tools.accessibility.screen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Один шаг в чужом приложении. ИИ отдаёт все шаги сразу, а находит кнопки и нажимает их сам телефон:
 * содержимое экрана никуда не уходит, и на каждый шаг не нужен ответ сервера.
 */
sealed interface ScreenStep {
    /** [search] — что сразу найти внутри: по ссылке, если приложение её понимает, иначе через его строку поиска. */
    data class Open(val app: String, val search: String? = null) : ScreenStep

    /** Надписи на одну и ту же кнопку: язык приложения заранее неизвестен. */
    data class Tap(val labels: List<String>) : ScreenStep

    /** Какой по счёту пункт списка открыть, с единицы. */
    data class Pick(val number: Int) : ScreenStep
    data class Type(val text: String, val into: List<String> = emptyList()) : ScreenStep

    /** Клавиша «Найти» / «Готово» на клавиатуре. */
    data object Submit : ScreenStep
    data class Scroll(val down: Boolean, val times: Int = 1) : ScreenStep
    data object Back : ScreenStep
    data object Home : ScreenStep
    data object Recents : ScreenStep

    companion object {
        const val MAX_STEPS = 12
        const val MAX_SCROLLS = 10

        /** Как строка поиска подписана в приложениях на языках OMNIX. */
        val SEARCH_LABELS = listOf("Поиск", "Search", "Найти", "Gözleg", "Ara", "Qidirish", "Іздеу")

        /** Все шаги или null, если хоть один непонятен: выполнять половину просьбы нельзя. */
        fun parse(raw: JsonElement?): List<ScreenStep>? {
            val list = raw as? JsonArray ?: fromText(raw) ?: return null
            if (list.isEmpty() || list.size > MAX_STEPS) return null
            return list.map { (it as? JsonObject)?.let(::parseOne) ?: return null }
        }

        /** Некоторые модели отдают список строкой: "[{\"tap\":\"Поиск\"}]". */
        private fun fromText(raw: JsonElement?): JsonArray? {
            val text = (raw as? JsonPrimitive)?.contentOrNull ?: return null
            return runCatching { Json.parseToJsonElement(text) as? JsonArray }.getOrNull()
        }

        private fun parseOne(step: JsonObject): ScreenStep? {
            fun flag(name: String): Boolean = step[name]?.let { (it as? JsonPrimitive)?.booleanOrNull } == true
            return when {
                "open" in step -> texts(step["open"]).firstOrNull()?.let { Open(it, texts(step["search"]).firstOrNull()) }
                "tap" in step -> texts(step["tap"]).takeIf { it.isNotEmpty() }?.let(::Tap)
                "type" in step -> texts(step["type"]).firstOrNull()?.let { Type(it, texts(step["into"])) }
                "pick" in step -> (step["pick"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }?.let(::Pick)
                "scroll" in step -> when (texts(step["scroll"]).firstOrNull()?.lowercase()) {
                    "down" -> Scroll(true, times(step))
                    "up" -> Scroll(false, times(step))
                    else -> null
                }
                flag("enter") -> Submit
                flag("back") -> Back
                flag("home") -> Home
                flag("recents") -> Recents
                else -> null
            }
        }

        private fun times(step: JsonObject): Int =
            ((step["times"] as? JsonPrimitive)?.intOrNull ?: 1).coerceIn(1, MAX_SCROLLS)

        private fun texts(value: JsonElement?): List<String> = when (value) {
            is JsonPrimitive -> listOfNotNull(value.contentOrNull)
            is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            else -> emptyList()
        }.map { it.trim() }.filter { it.isNotEmpty() }
    }
}
