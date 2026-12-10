package com.omnix.assistant.agent.tools.productivity

import com.omnix.assistant.agent.core.OmniTool
import com.omnix.assistant.agent.core.ToolCategory
import com.omnix.assistant.agent.journal.JournalPromises
import com.omnix.assistant.agent.journal.JournalSpeech
import com.omnix.assistant.agent.journal.JournalStore
import com.omnix.assistant.agent.journal.JournalVoiceCommand
import com.omnix.assistant.agent.model.ToolExecutionResult
import com.omnix.assistant.agent.model.ToolRisk
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Дневник дня: запись голосом и итог за день. Хранится только на телефоне.
 * Запись с обещанием и временем («обещал позвонить Ахмеду завтра в 10») —
 * OMNIX предлагает поставить напоминание.
 */
@Singleton
class JournalTool @Inject constructor(private val store: JournalStore) : OmniTool {

    override val toolId: String = JournalVoiceCommand.TOOL_ID
    override val description: String = "Дневник дня: записывает событие или читает записи за сегодня или вчера"
    override val category: ToolCategory = ToolCategory.PRODUCTIVITY
    override val riskLevel: ToolRisk = ToolRisk.SAFE
    override val isOffline: Boolean = true

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject(JournalVoiceCommand.ARG_ACTION) {
                put("type", "string")
                put("description", "add — записать, read — прочитать записи")
            }
            putJsonObject(JournalVoiceCommand.ARG_TEXT) {
                put("type", "string")
                put("description", "Текст записи (для add)")
            }
            putJsonObject(JournalVoiceCommand.ARG_DAY) {
                put("type", "string")
                put("description", "today, yesterday или дата ГГГГ-ММ-ДД (для read)")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive(JournalVoiceCommand.ARG_ACTION)) })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val action = string(arguments, JournalVoiceCommand.ARG_ACTION)?.lowercase() ?: JournalVoiceCommand.ACTION_READ
        val now = System.currentTimeMillis()
        return when (action) {
            JournalVoiceCommand.ACTION_ADD -> add(string(arguments, JournalVoiceCommand.ARG_TEXT), now)
            JournalVoiceCommand.ACTION_READ -> read(string(arguments, JournalVoiceCommand.ARG_DAY), now)
            else -> ToolExecutionResult.failure("Не понял, что сделать с дневником", "MISSING_PARAM")
        }
    }

    private fun add(text: String?, now: Long): ToolExecutionResult {
        if (text.isNullOrBlank()) return ToolExecutionResult.failure("Что записать в дневник?", "MISSING_PARAM")
        if (text.length > MAX_CHARS) return ToolExecutionResult.failure("Запись слишком длинная", "TEXT_TOO_LONG")
        val entry = store.add(text, now)
        val promise = JournalPromises.reminderFor(entry.text, now)
        if (promise != null) store.offerPromise(promise, now) else store.clearPromise()
        return ToolExecutionResult.success(
            summary = JournalSpeech.added(promise, now),
            data = buildJsonObject {
                put("entry_id", entry.id)
                put("promise", promise != null)
            }
        )
    }

    private fun read(day: String?, now: Long): ToolExecutionResult {
        val yesterday = day.equals(JournalVoiceCommand.DAY_YESTERDAY, ignoreCase = true) || day == "вчера"
        val date = day?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: JournalSpeech.dayOf(yesterday, now)
        val entries = store.forDay(date)
        return ToolExecutionResult.success(
            summary = JournalSpeech.day(entries, yesterday = date != JournalSpeech.dayOf(false, now)),
            data = buildJsonObject { put("count", entries.size) }
        )
    }

    private fun string(arguments: JsonObject, key: String): String? =
        (arguments[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private companion object {
        const val MAX_CHARS = 1_000
    }
}

/** Удаляет последнюю запись дневника (с подтверждением: категория DELETE). */
@Singleton
class JournalDeleteLastTool @Inject constructor(private val store: JournalStore) : OmniTool {

    override val toolId: String = JournalVoiceCommand.DELETE_TOOL_ID
    override val description: String = "Удаляет последнюю запись дневника"
    override val category: ToolCategory = ToolCategory.PRODUCTIVITY
    override val riskLevel: ToolRisk = ToolRisk.CONFIRMATION_REQUIRED
    override val isOffline: Boolean = true

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { }
        put("required", buildJsonArray { })
    }

    override suspend fun execute(arguments: JsonObject): ToolExecutionResult {
        val removed = store.removeLast()
            ?: return ToolExecutionResult.success("В дневнике нет записей.")
        return ToolExecutionResult.success("Удалил запись: «${removed.text.take(PREVIEW_CHARS)}».")
    }

    private companion object {
        const val PREVIEW_CHARS = 80
    }
}
