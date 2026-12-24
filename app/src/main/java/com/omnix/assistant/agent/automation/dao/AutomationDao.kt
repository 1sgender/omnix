package com.omnix.assistant.agent.automation.dao

import androidx.room.*
import com.omnix.assistant.agent.automation.entity.AutomationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AutomationDao {
    
    @Query("SELECT * FROM automations ORDER BY updated_at DESC")
    fun getAllAutomationsStream(): Flow<List<AutomationEntity>>

    @Query("SELECT * FROM automations WHERE is_enabled = 1 ORDER BY updated_at DESC")
    suspend fun getActiveAutomations(): List<AutomationEntity>
    
    @Query("SELECT * FROM automations ORDER BY updated_at DESC")
    suspend fun getAllAutomations(): List<AutomationEntity>
    
    @Query("SELECT * FROM automations WHERE trigger_type = :triggerType AND is_enabled = 1")
    suspend fun getAutomationsByTrigger(triggerType: String): List<AutomationEntity>
    
    @Query("SELECT * FROM automations WHERE rule_id = :ruleId LIMIT 1")
    suspend fun getAutomationByRuleId(ruleId: String): AutomationEntity?
    
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAutomation(automation: AutomationEntity): Long
    
    @Delete
    suspend fun deleteAutomation(automation: AutomationEntity)
    
    @Query("DELETE FROM automations WHERE rule_id = :ruleId")
    suspend fun deleteAutomation(ruleId: String)

    @Query("DELETE FROM automations WHERE rule_id = :ruleId")
    suspend fun deleteAutomationByRuleId(ruleId: String)
    
    @Query("UPDATE automations SET is_enabled = :enabled WHERE rule_id = :ruleId")
    suspend fun toggleEnabled(ruleId: String, enabled: Boolean)

    /** Новые шаги встроенного правила — только если человек его не менял. */
    @Query(
        "UPDATE automations SET actions_json = :newActions, voice_announcement = :newAnnouncement " +
            "WHERE rule_id = :ruleId AND actions_json = :oldActions"
    )
    suspend fun replaceActions(ruleId: String, oldActions: String, newActions: String, newAnnouncement: String)

    @Query("UPDATE automations SET is_enabled = :enabled WHERE rule_id = :ruleId")
    suspend fun setAutomationEnabled(ruleId: String, enabled: Boolean)
    
    @Query("UPDATE automations SET last_triggered_at = :timestamp, trigger_count = trigger_count + 1 WHERE id = :id")
    suspend fun recordTrigger(id: Long, timestamp: Long = System.currentTimeMillis())
    
}
