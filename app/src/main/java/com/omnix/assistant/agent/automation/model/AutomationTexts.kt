package com.omnix.assistant.agent.automation.model

import android.content.res.Resources
import com.omnix.assistant.R

/** Сценарий словами на языке приложения: на экране и в ответе OMNIX одно и то же. */
object AutomationTexts {

    /** «Когда подключу наушники», «Каждый день в 07:00». */
    fun whenText(res: Resources, trigger: AutomationTriggerLabel, param: String?): String = when (trigger) {
        AutomationTriggerLabel.TIME_SCHEDULE -> res.getString(R.string.omnix_automations_trigger_time, param.orEmpty())
        AutomationTriggerLabel.HEADPHONES_CONNECTED -> res.getString(R.string.omnix_automations_trigger_headphones_on)
        AutomationTriggerLabel.HEADPHONES_DISCONNECTED -> res.getString(R.string.omnix_automations_trigger_headphones_off)
        AutomationTriggerLabel.BATTERY_LOW -> res.getString(R.string.omnix_automations_trigger_battery)
        AutomationTriggerLabel.WIFI_CONNECTED -> res.getString(R.string.omnix_automations_trigger_wifi)
        AutomationTriggerLabel.VOICE_MACRO -> res.getString(R.string.omnix_automations_trigger_voice)
        AutomationTriggerLabel.UNKNOWN -> res.getString(R.string.omnix_automations_trigger_unknown)
    }

    fun whenText(res: Resources, rule: RuleLabels): String =
        listOfNotNull(whenText(res, rule.trigger, rule.triggerParam), rule.hours).joinToString(", ")

    /** «Открыть календарь, рассказать про мой день». */
    fun whatText(res: Resources, rule: RuleLabels): String {
        // Две громкости подряд (звонок и музыка) для человека — одно действие.
        val actions = rule.actions.map { actionText(res, it) }.distinct()
        if (actions.isEmpty()) return res.getString(R.string.omnix_automations_no_actions)
        return actions.first() + actions.drop(1).joinToString("") { ", " + continued(res, it) }
    }

    /** «Когда подключу наушники — включить музыку». */
    fun sentence(res: Resources, rule: RuleLabels): String = whenText(res, rule) + " — " + continued(res, whatText(res, rule))

    @Suppress("CyclomaticComplexMethod")
    fun actionText(res: Resources, action: LabeledAction): String {
        val param = action.param
        return when (action.label) {
            AutomationActionLabel.OPEN_APP -> when (param) {
                null -> res.getString(R.string.omnix_automations_new_action_app)
                // Встроенный сценарий хранит техническое имя приложения.
                "calendar" -> res.getString(R.string.omnix_automations_action_app, res.getString(R.string.omnix_automations_app_calendar))
                else -> res.getString(R.string.omnix_automations_action_app, param)
            }
            AutomationActionLabel.WEATHER -> res.getString(R.string.omnix_automations_action_weather)
            AutomationActionLabel.TIME -> res.getString(R.string.omnix_automations_action_time)
            AutomationActionLabel.MEMORY -> res.getString(R.string.omnix_automations_action_memory)
            AutomationActionLabel.VOLUME -> param?.toFloatOrNull()
                ?.let { res.getString(R.string.omnix_automations_new_volume_value, it.toInt()) }
                ?: res.getString(R.string.omnix_automations_new_action_volume)
            AutomationActionLabel.BRIGHTNESS -> res.getString(R.string.omnix_automations_action_brightness)
            AutomationActionLabel.FLASHLIGHT -> res.getString(R.string.omnix_automations_action_flashlight)
            AutomationActionLabel.DND -> res.getString(R.string.omnix_automations_action_dnd)
            AutomationActionLabel.PLAY -> res.getString(R.string.omnix_automations_action_play)
            AutomationActionLabel.PAUSE -> res.getString(R.string.omnix_automations_new_action_pause)
            AutomationActionLabel.SONG -> res.getString(R.string.omnix_automations_action_song, param.orEmpty())
            AutomationActionLabel.MEDIA -> res.getString(R.string.omnix_automations_action_media)
            AutomationActionLabel.BRIEFING -> res.getString(R.string.omnix_automations_action_briefing)
            AutomationActionLabel.SAY -> res.getString(R.string.omnix_automations_action_say, param.orEmpty())
            AutomationActionLabel.CALL -> res.getString(R.string.omnix_automations_action_call, param.orEmpty())
            AutomationActionLabel.MESSAGE -> res.getString(R.string.omnix_automations_action_message, param.orEmpty())
            AutomationActionLabel.OTHER -> res.getString(R.string.omnix_automations_action_other)
        }
    }

    /** Продолжение фразы — со строчной буквы; «SMS» и «YouTube» остаются как есть. */
    private fun continued(res: Resources, text: String): String {
        val isWord = text.length > 1 && text[1].isLowerCase()
        return if (isWord) text.replaceFirstChar { it.lowercase(res.configuration.locales[0]) } else text
    }
}
