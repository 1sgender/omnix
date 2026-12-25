package com.omnix.assistant.agent.reminder

import com.omnix.assistant.agent.automation.engine.PersonalAutomationEngine
import com.omnix.assistant.agent.automation.model.AutomationTriggerType
import javax.inject.Inject
import javax.inject.Provider

/**
 * «Каждый день в 9 …» хранится протоколом, но для человека это такое же напоминание: оно должно
 * быть в списке и сниматься той же просьбой.
 */
class DailyReminders @Inject constructor(private val protocols: Provider<PersonalAutomationEngine>) {

    /** [clock] — «09:00». */
    data class Daily(val ruleId: String, val text: String, val clock: String)

    suspend fun active(): List<Daily> = protocols.get().getActiveRules()
        .filter { it.triggerType == AutomationTriggerType.TIME_SCHEDULE.name && SAYS in it.actionsJson }
        .map { Daily(it.ruleId, it.name, it.triggerParam) }
        .sortedBy { it.clock }

    /** Выключается, а не удаляется: вернуть можно в «Протоколах». */
    suspend fun cancel(ruleId: String) = protocols.get().setRuleEnabled(ruleId, false)

    private companion object {
        const val SAYS = "\"${PersonalAutomationEngine.SAY_ACTION}\""
    }
}
