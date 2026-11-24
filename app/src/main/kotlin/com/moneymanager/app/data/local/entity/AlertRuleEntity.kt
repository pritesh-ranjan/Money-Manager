package com.moneymanager.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class AlertRuleType {
    ACCOUNT_BALANCE,
    TRANSACTION_TEXT,
    CATEGORY_SPEND,
    CREDIT_CARD_UTILIZATION,
    ACCOUNT_LOW_OR_OVERDRAFT
}

enum class RuleComparison {
    BELOW,
    ABOVE,
    AT_OR_ABOVE
}

enum class RulePeriod(val label: String) {
    MONTHLY("Monthly"),
    ANNUAL("Annual")
}

@Entity(
    tableName = "alert_rules",
    indices = [Index(value = ["type"])]
)
data class AlertRuleEntity(
    @PrimaryKey
    val uid: String,
    val name: String = "",
    val type: AlertRuleType,
    val isEnabled: Boolean = true,
    val isSystemDefault: Boolean = false,
    val accountUid: String? = null,
    val comparison: RuleComparison? = null,
    val thresholdAmount: Double? = null,
    val matchText: String? = null,
    val categoryUid: String? = null,
    val period: RulePeriod? = null,
    val lastTriggeredKey: String? = null,
    val lastTriggeredAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)

object AlertRuleDefaults {
    const val DEFAULT_CC_UTIL_30_UID = "RULE_DEFAULT_CC_UTIL_30"
    const val DEFAULT_CC_UTIL_100_UID = "RULE_DEFAULT_CC_UTIL_100"
    const val DEFAULT_GENERAL_ZERO_OR_OVERDRAFT_UID = "RULE_DEFAULT_GENERAL_ZERO_OVERDRAFT"

    fun defaultEntities(createdAt: Long = 0L): List<AlertRuleEntity> = listOf(
        AlertRuleEntity(
            uid = DEFAULT_CC_UTIL_30_UID,
            name = "Credit card 30% cycle limit",
            type = AlertRuleType.CREDIT_CARD_UTILIZATION,
            isEnabled = true,
            isSystemDefault = true,
            comparison = RuleComparison.ABOVE,
            thresholdAmount = 30.0,
            createdAt = createdAt
        ),
        AlertRuleEntity(
            uid = DEFAULT_CC_UTIL_100_UID,
            name = "Credit card 100% cycle limit",
            type = AlertRuleType.CREDIT_CARD_UTILIZATION,
            isEnabled = true,
            isSystemDefault = true,
            comparison = RuleComparison.AT_OR_ABOVE,
            thresholdAmount = 100.0,
            createdAt = createdAt + 1L
        ),
        AlertRuleEntity(
            uid = DEFAULT_GENERAL_ZERO_OR_OVERDRAFT_UID,
            name = "Zero balance or overspend",
            type = AlertRuleType.ACCOUNT_LOW_OR_OVERDRAFT,
            isEnabled = true,
            isSystemDefault = true,
            createdAt = createdAt + 2L
        )
    )
}
