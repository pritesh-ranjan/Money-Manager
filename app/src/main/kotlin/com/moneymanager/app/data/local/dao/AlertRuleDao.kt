package com.moneymanager.app.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.moneymanager.app.data.local.entity.AlertRuleEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AlertRuleDao {

    @Query("SELECT * FROM alert_rules ORDER BY isSystemDefault DESC, createdAt ASC")
    fun getAllRules(): Flow<List<AlertRuleEntity>>

    @Query("SELECT * FROM alert_rules ORDER BY isSystemDefault DESC, createdAt ASC")
    suspend fun getAllRulesRaw(): List<AlertRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRule(rule: AlertRuleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRules(rules: List<AlertRuleEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRulesIfMissing(rules: List<AlertRuleEntity>)

    @Update
    suspend fun updateRule(rule: AlertRuleEntity)

    @Delete
    suspend fun deleteRule(rule: AlertRuleEntity)

    @Query("UPDATE alert_rules SET lastTriggeredKey = :lastTriggeredKey, lastTriggeredAt = :lastTriggeredAt WHERE uid = :uid")
    suspend fun updateTriggerState(uid: String, lastTriggeredKey: String?, lastTriggeredAt: Long?)

    @Query("DELETE FROM alert_rules")
    suspend fun clearAllRules()
}
