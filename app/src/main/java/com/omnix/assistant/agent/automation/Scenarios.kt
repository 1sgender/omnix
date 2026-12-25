package com.omnix.assistant.agent.automation

import android.content.Context
import com.omnix.assistant.agent.automation.dao.AutomationDao
import com.omnix.assistant.agent.automation.engine.AutomationDeletionStore
import com.omnix.assistant.agent.automation.model.AutomationDescriptions
import com.omnix.assistant.agent.automation.model.AutomationTexts
import com.omnix.assistant.agent.automation.scheduler.AutomationScheduleManager
import com.omnix.assistant.agent.reminder.ReminderVoiceCommand
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Сценарии для человека: список, поиск по его словам, включение и удаление — с экрана, из чата и голосом. */
class Scenarios @Inject constructor(
    @ApplicationContext private val context: Context,
    private val rules: AutomationDao,
    private val schedule: AutomationScheduleManager,
    private val deletions: AutomationDeletionStore
) {
    /** [text] — «Когда подключу наушники — включить музыку»; [name] — как его назвали при создании. */
    data class Item(val ruleId: String, val name: String, val text: String, val enabled: Boolean) {

        /** Говорят ли об этом сценарии: «про музыку», «утренний». */
        fun isAbout(words: String): Boolean = ReminderVoiceCommand.isAbout(words, "$text $name")
    }

    suspend fun all(): List<Item> = rules.getAllAutomations().map { rule ->
        Item(rule.ruleId, rule.name, AutomationTexts.sentence(context.resources, AutomationDescriptions.of(rule)), rule.isEnabled)
    }

    suspend fun setEnabled(ruleId: String, enabled: Boolean) {
        rules.toggleEnabled(ruleId, enabled)
        // Сценарии по времени держатся на одном будильнике: его пора пересчитать.
        schedule.reconcile()
    }

    suspend fun delete(ruleId: String) {
        rules.deleteAutomation(ruleId)
        // Встроенный сценарий иначе вернётся при следующем запуске.
        deletions.markDeleted(ruleId)
        schedule.reconcile()
    }
}
