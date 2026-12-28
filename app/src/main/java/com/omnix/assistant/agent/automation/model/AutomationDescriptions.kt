package com.omnix.assistant.agent.automation.model

import com.omnix.assistant.agent.automation.entity.AutomationEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/**
 * Человекочитаемые подписи сценариев.
 *
 * Слой намеренно возвращает ТОКЕНЫ, а не готовые строки: слова на языке приложения подбирает
 * [AutomationTexts]. Чистый Kotlin, без Android — покрыт JVM-тестами.
 */
enum class AutomationTriggerLabel {
    /** «Каждый день в 07:00» — параметр = triggerParam ("HH:MM"). */
    TIME_SCHEDULE,
    HEADPHONES_CONNECTED,
    HEADPHONES_DISCONNECTED,
    BATTERY_LOW,
    WIFI_CONNECTED,
    VOICE_MACRO,
    /** Неизвестный тип (правило из будущего релиза) — честная нейтральная подпись. */
    UNKNOWN
}

/** Метка одного действия правила; что именно — в [LabeledAction.param]. */
enum class AutomationActionLabel {
    OPEN_APP, WEATHER, TIME, MEMORY, VOLUME, BRIGHTNESS, FLASHLIGHT, DND, PLAY, PAUSE, SONG, MEDIA, BRIEFING, SAY, CALL, MESSAGE, OTHER
}

data class LabeledAction(
    val label: AutomationActionLabel,
    /** Например, "calendar" для device.open_app(app_name="calendar"). */
    val param: String? = null
)

/** Сценарий метками: когда, в какие часы и что сделает. */
data class RuleLabels(
    val trigger: AutomationTriggerLabel,
    val triggerParam: String?,
    /** «06:00–12:00», если сценарий работает не весь день. */
    val hours: String?,
    val actions: List<LabeledAction>
)

object AutomationDescriptions {

    fun of(rule: AutomationEntity): RuleLabels {
        val (trigger, param) = triggerLabel(rule.triggerType, rule.triggerParam)
        return RuleLabels(trigger, param, hours(rule.conditionsJson), actionLabels(rule.actionsJson))
    }

    /**
     * Триггер правила → (метка для ресурса, параметр если есть).
     * Неизвестный тип не валится: UNKNOWN показывает нейтральный текст.
     */
    fun triggerLabel(triggerType: String, triggerParam: String): Pair<AutomationTriggerLabel, String?> {
        val type = runCatching { AutomationTriggerType.valueOf(triggerType) }
            .getOrNull() ?: return AutomationTriggerLabel.UNKNOWN to null
        return when (type) {
            AutomationTriggerType.TIME_SCHEDULE ->
                AutomationTriggerLabel.TIME_SCHEDULE to triggerParam.ifBlank { null }
            AutomationTriggerType.HEADPHONES_CONNECTED -> AutomationTriggerLabel.HEADPHONES_CONNECTED to null
            AutomationTriggerType.HEADPHONES_DISCONNECTED -> AutomationTriggerLabel.HEADPHONES_DISCONNECTED to null
            AutomationTriggerType.BATTERY_LOW -> AutomationTriggerLabel.BATTERY_LOW to null
            AutomationTriggerType.WIFI_CONNECTED -> AutomationTriggerLabel.WIFI_CONNECTED to null
            AutomationTriggerType.VOICE_MACRO -> AutomationTriggerLabel.VOICE_MACRO to null
        }
    }

    private fun hours(conditionsJson: String): String? {
        if (conditionsJson.isBlank()) return null
        val range = runCatching { Json.decodeFromString(TimeRangeCondition.serializer(), conditionsJson) }.getOrNull() ?: return null
        return if (range == TimeRangeCondition()) {
            null
        } else {
            String.format(Locale.ROOT, "%02d:%02d–%02d:%02d", range.startHour, range.startMinute, range.endHour, range.endMinute)
        }
    }

    /**
     * actionsJson → список меток действий. Формат — тот же, что пишет
     * PersonalAutomationEngine / productivity.create_automation:
     * `[{"tool":"device.open_app","arguments":{"app_name":"calendar"}}, ...]`.
     * Битый JSON → пустой список: карточка покажет «нет действий» вместо краша.
     */
    fun actionLabels(actionsJson: String, json: Json = Json): List<LabeledAction> {
        if (actionsJson.isBlank()) return emptyList()
        val element = runCatching { json.parseToJsonElement(actionsJson).jsonArray }
            .getOrNull() ?: return emptyList()
        return element.mapNotNull { item ->
            val obj = runCatching { item.jsonObject }.getOrNull() ?: return@mapNotNull null
            val toolId = runCatching {
                obj["tool"]?.jsonPrimitive?.content
            }.getOrNull() ?: return@mapNotNull null
            actionLabel(toolId, obj["arguments"] as? JsonObject ?: JsonObject(emptyMap()))
        }
    }

    @Suppress("CyclomaticComplexMethod")
    fun actionLabel(toolId: String, arguments: JsonObject): LabeledAction {
        fun arg(name: String): String? =
            runCatching { arguments[name]?.jsonPrimitive?.contentOrNull }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        return when (toolId) {
            "device.open_app" -> LabeledAction(AutomationActionLabel.OPEN_APP, arg("app_name"))
            "intelligence.weather" -> LabeledAction(AutomationActionLabel.WEATHER)
            "system.time" -> LabeledAction(AutomationActionLabel.TIME)
            "device.volume" -> LabeledAction(AutomationActionLabel.VOLUME, arg("percent"))
            "device.brightness" -> LabeledAction(AutomationActionLabel.BRIGHTNESS)
            "device.flashlight" -> LabeledAction(AutomationActionLabel.FLASHLIGHT)
            "device.dnd" -> LabeledAction(AutomationActionLabel.DND)
            "media.play_search" -> LabeledAction(AutomationActionLabel.SONG, arg("query"))
            "media.control" -> LabeledAction(
                when (arg("action")) {
                    "pause", "stop" -> AutomationActionLabel.PAUSE
                    "next", "previous" -> AutomationActionLabel.MEDIA
                    else -> AutomationActionLabel.PLAY
                }
            )
            "productivity.ear_briefing" -> LabeledAction(AutomationActionLabel.BRIEFING)
            "voice.say" -> LabeledAction(AutomationActionLabel.SAY, arg("text"))
            "communication.call" -> LabeledAction(AutomationActionLabel.CALL, arg("recipient"))
            "communication.sms", "communication.telegram", "communication.whatsapp" -> LabeledAction(AutomationActionLabel.MESSAGE, arg("recipient"))
            else -> LabeledAction(if (toolId.startsWith("memory.")) AutomationActionLabel.MEMORY else AutomationActionLabel.OTHER)
        }
    }
}
