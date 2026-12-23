package com.omnix.assistant.agent.automation.model

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Протокол человеческими словами: «когда подключатся наушники → скажу «Сэр, салам»».
 * OMNIX читает это вслух сразу после создания (владелец 13.12: «помогать составлять
 * правильные протоколы, чтобы OMNIX всё правильно понял») — ошибку видно сразу,
 * а не когда протокол молча не сработает.
 */
object AutomationReadback {

    /** Действия, которые протокол выполняет только после подтверждения уведомлением. */
    val CONFIRMED_ACTIONS = setOf("communication.call", "communication.sms", "communication.telegram")

    fun sentence(trigger: AutomationTriggerType, triggerParam: String, toolId: String, args: JsonObject): String =
        "${whenText(trigger, triggerParam)} — ${actionText(toolId, args)}"

    fun whenText(trigger: AutomationTriggerType, triggerParam: String): String = when (trigger) {
        AutomationTriggerType.HEADPHONES_CONNECTED -> "когда подключатся наушники"
        AutomationTriggerType.HEADPHONES_DISCONNECTED -> "когда отключатся наушники"
        AutomationTriggerType.BATTERY_LOW -> "когда заряд станет низким"
        AutomationTriggerType.WIFI_CONNECTED -> "когда телефон подключится к Wi‑Fi"
        AutomationTriggerType.TIME_SCHEDULE -> "каждый день в ${triggerParam.ifBlank { "заданное время" }}"
        AutomationTriggerType.VOICE_MACRO -> "по голосовой команде"
    }

    @Suppress("CyclomaticComplexMethod")
    fun actionText(toolId: String, args: JsonObject): String {
        fun arg(name: String): String = args[name]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
            ?.trim().orEmpty()
        return when (toolId) {
            "voice.say" -> "скажу «${arg("text")}»"
            "media.control" -> when (arg("action")) {
                "pause", "stop" -> "поставлю музыку на паузу"
                "next" -> "включу следующий трек"
                "previous" -> "включу предыдущий трек"
                else -> "включу музыку"
            }
            "media.play_search" -> "включу «${arg("query")}»"
            "device.volume" -> arg("percent").takeIf { it.isNotEmpty() }?.let { "поставлю громкость $it%" }
                ?: if (arg("action") == "down") "сделаю тише" else "сделаю громче"
            "device.brightness" -> "изменю яркость"
            "device.flashlight" -> if (arg("enabled") == "false") "выключу фонарик" else "включу фонарик"
            "device.dnd" -> if (arg("enabled") == "false") "выключу «Не беспокоить»" else "включу «Не беспокоить»"
            "device.open_app" -> "открою ${arg("app_name")}"
            "device.screenshot" -> "сделаю скриншот"
            "location.navigation" -> "проложу маршрут: ${arg("destination")}"
            "productivity.ear_briefing" -> "расскажу брифинг"
            "productivity.alarm_timer" -> if (arg("action") == "cancel") "выключу будильник" else "поставлю ${arg("type").ifEmpty { "будильник" }} ${arg("value")}".trim()
            "productivity.calendar" -> "добавлю в календарь «${arg("title")}»"
            "intelligence.weather" -> "расскажу погоду"
            "system.time" -> "скажу время"
            "system.battery" -> "скажу заряд батареи"
            "system.network_status" -> "скажу, какая сеть"
            "memory.remember" -> "запомню «${arg("fact").ifEmpty { arg("value") }}»"
            "memory.recall" -> "напомню, что знаю про «${arg("query")}»"
            "intelligence.web_search" -> "найду в интернете «${arg("query")}»"
            "communication.call" -> "позвоню: ${arg("recipient")} (сначала спрошу уведомлением)"
            "communication.sms" -> "отправлю SMS: ${arg("recipient")} (сначала спрошу уведомлением)"
            "communication.telegram" -> "напишу в Telegram (сначала спрошу уведомлением)"
            else -> "выполню действие $toolId"
        }
    }

    /**
     * Фраза по умолчанию, которую раньше подставлял ИИ («Автоматизация '…' выполнена.»):
     * она заглушала ответ действия — вместо погоды звучало «автоматизация выполнена».
     */
    fun isGenericAnnouncement(text: String): Boolean = GENERIC.matches(text.trim())

    private val GENERIC = Regex("^Автоматизация\\s+['«\"].*['»\"]\\s+(?:успешно\\s+сработала|выполнена)\\.?$")
}
