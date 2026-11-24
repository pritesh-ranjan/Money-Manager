package com.moneymanager.app.domain.rules

import com.moneymanager.app.data.local.entity.AccountEntity
import com.moneymanager.app.data.local.entity.AccountType
import com.moneymanager.app.data.local.entity.AccountTypeDefaults
import com.moneymanager.app.data.local.entity.AccountWithCurrency
import com.moneymanager.app.data.local.entity.AlertRuleDefaults
import com.moneymanager.app.data.local.entity.AlertRuleEntity
import com.moneymanager.app.data.local.entity.AlertRuleType
import com.moneymanager.app.data.local.entity.CategoryEntity
import com.moneymanager.app.data.local.entity.CategoryType
import com.moneymanager.app.data.local.entity.CurrencyEntity
import com.moneymanager.app.data.local.entity.RuleComparison
import com.moneymanager.app.data.local.entity.RulePeriod
import com.moneymanager.app.data.local.entity.TransactionEntity
import com.moneymanager.app.data.local.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class RuleEvaluationEngineTest {

    private val inr = CurrencyEntity(
        uid = "CURRENCY_INR",
        name = "INR - India (₹)",
        isoCode = "INR",
        symbol = "₹",
        rateToBase = 1.0,
        isMainCurrency = true
    )

    private val savings = AccountEntity(
        uid = "ACC_SAVINGS",
        name = "HDFC Savings",
        accountType = AccountType.SAVINGS,
        currencyUid = inr.uid,
        openingBalance = 1000.0
    )

    private val cash = AccountEntity(
        uid = "ACC_CASH",
        name = "Cash Wallet",
        accountType = AccountType.CASH,
        currencyUid = inr.uid,
        openingBalance = 0.0
    )

    private val creditCard = AccountEntity(
        uid = "ACC_CC",
        name = "Amazon Pay Card",
        accountType = AccountType.CREDIT_CARD,
        currencyUid = inr.uid,
        openingBalance = 0.0,
        statementDay = 10,
        paymentDueDay = 28,
        creditLimit = 100000.0
    )

    private val cardWithoutLimit = AccountEntity(
        uid = "ACC_CC_NOLIMIT",
        name = "Legacy Card",
        accountType = AccountType.CREDIT_CARD,
        currencyUid = inr.uid,
        openingBalance = 0.0,
        statementDay = 10,
        paymentDueDay = 28,
        creditLimit = null
    )

    private val foodParent = CategoryEntity("CAT_FOOD", "Food", CategoryType.EXPENSE, null)
    private val diningSub = CategoryEntity("CAT_DINING", "Dining Out", CategoryType.EXPENSE, "CAT_FOOD")
    private val transportParent = CategoryEntity("CAT_TRANS", "Transport", CategoryType.EXPENSE, null)

    private val accounts = listOf(
        AccountWithCurrency(savings, inr),
        AccountWithCurrency(cash, inr),
        AccountWithCurrency(creditCard, inr),
        AccountWithCurrency(cardWithoutLimit, inr)
    )
    private val accountTypes = AccountTypeDefaults.defaultEntities()
    private val categories = listOf(foodParent, diningSub, transportParent)
    private val currencies = listOf(inr)
    private val zone = ZoneId.of("Asia/Kolkata")
    private val today = LocalDate.of(2026, 11, 20)

    private fun txMillis(date: LocalDate): Long =
        date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun accountBalanceRule_belowAndRearm() {
        val rule = AlertRuleEntity(
            uid = "r1",
            type = AlertRuleType.ACCOUNT_BALANCE,
            accountUid = savings.uid,
            comparison = RuleComparison.BELOW,
            thresholdAmount = 500.0
        )

        // Spend 600 -> balance 400 (< 500) -> fires
        val spend600 = TransactionEntity(
            uid = "t1",
            type = TransactionType.EXPENSE,
            accountAmount = 600.0,
            baseAmount = 600.0,
            currencyUid = inr.uid,
            accountUid = savings.uid,
            timestamp = txMillis(today)
        )
        val res1 = RuleEvaluationEngine.evaluate(
            rules = listOf(rule),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(spend600),
            savedTransaction = spend600,
            affectedAccountUids = setOf(savings.uid),
            today = today,
            zoneId = zone,
            nowMillis = 1000L
        )
        assertEquals(1, res1.alerts.size)
        assertEquals("BREACHED", res1.stateUpdates.single().lastTriggeredKey)

        // Subsequent spend while already breached -> no duplicate alert
        val breachedRule = rule.copy(lastTriggeredKey = "BREACHED", lastTriggeredAt = 1000L)
        val spend50 = spend600.copy(uid = "t2", accountAmount = 50.0, baseAmount = 50.0)
        val res2 = RuleEvaluationEngine.evaluate(
            rules = listOf(breachedRule),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(spend600, spend50),
            savedTransaction = spend50,
            affectedAccountUids = setOf(savings.uid),
            today = today,
            zoneId = zone,
            nowMillis = 2000L
        )
        assertTrue(res2.alerts.isEmpty())
        assertTrue(res2.stateUpdates.isEmpty())

        // Deposit 500 -> balance 850 (>= 500) -> re-arms (resets lastTriggeredKey to null)
        val income500 = TransactionEntity(
            uid = "t3",
            type = TransactionType.INCOME,
            accountAmount = 500.0,
            baseAmount = 500.0,
            currencyUid = inr.uid,
            accountUid = savings.uid,
            timestamp = txMillis(today)
        )
        val res3 = RuleEvaluationEngine.evaluate(
            rules = listOf(breachedRule),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(spend600, spend50, income500),
            savedTransaction = income500,
            affectedAccountUids = setOf(savings.uid),
            today = today,
            zoneId = zone,
            nowMillis = 3000L
        )
        assertTrue(res3.alerts.isEmpty())
        assertEquals(1, res3.stateUpdates.size)
        assertNull(res3.stateUpdates.single().lastTriggeredKey)
    }

    @Test
    fun accountBalanceRule_aboveForLiabilityCard() {
        val rule = AlertRuleEntity(
            uid = "r_cc_bal",
            type = AlertRuleType.ACCOUNT_BALANCE,
            accountUid = creditCard.uid,
            comparison = RuleComparison.ABOVE,
            thresholdAmount = 5000.0
        )
        val spend = TransactionEntity(
            uid = "t1",
            type = TransactionType.EXPENSE,
            accountAmount = 6000.0,
            baseAmount = 6000.0,
            currencyUid = inr.uid,
            accountUid = creditCard.uid,
            timestamp = txMillis(today)
        )
        val res = RuleEvaluationEngine.evaluate(
            rules = listOf(rule),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(spend),
            savedTransaction = spend,
            affectedAccountUids = setOf(creditCard.uid),
            today = today,
            zoneId = zone
        )
        assertEquals(1, res.alerts.size)
    }

    @Test
    fun transactionTextRule_matchesNoteOrDescriptionCaseInsensitive() {
        val rule = AlertRuleEntity(
            uid = "r_txt",
            type = AlertRuleType.TRANSACTION_TEXT,
            matchText = "uber"
        )
        val txNote = TransactionEntity(
            uid = "t1",
            type = TransactionType.EXPENSE,
            accountAmount = 250.0,
            baseAmount = 250.0,
            currencyUid = inr.uid,
            accountUid = savings.uid,
            note = "UBER Ride",
            description = "",
            timestamp = txMillis(today)
        )
        val txMemo = txNote.copy(uid = "t2", note = "Cab", description = "Airport uber trip")
        val txNoMatch = txNote.copy(uid = "t3", note = "Lunch", description = "Dosa")

        assertEquals(
            1,
            RuleEvaluationEngine.evaluate(
                rules = listOf(rule),
                accounts = accounts,
                accountTypes = accountTypes,
                categories = categories,
                currencies = currencies,
                transactions = listOf(txNote),
                savedTransaction = txNote
            ).alerts.size
        )
        assertEquals(
            1,
            RuleEvaluationEngine.evaluate(
                rules = listOf(rule),
                accounts = accounts,
                accountTypes = accountTypes,
                categories = categories,
                currencies = currencies,
                transactions = listOf(txMemo),
                savedTransaction = txMemo
            ).alerts.size
        )
        assertTrue(
            RuleEvaluationEngine.evaluate(
                rules = listOf(rule),
                accounts = accounts,
                accountTypes = accountTypes,
                categories = categories,
                currencies = currencies,
                transactions = listOf(txNoMatch),
                savedTransaction = txNoMatch
            ).alerts.isEmpty()
        )
    }

    @Test
    fun categorySpendRule_monthlyParentIncludesSubcategoriesAndRearms() {
        val rule = AlertRuleEntity(
            uid = "r_cat_m",
            type = AlertRuleType.CATEGORY_SPEND,
            categoryUid = foodParent.uid,
            period = RulePeriod.MONTHLY,
            thresholdAmount = 1000.0
        )

        val prevMonthTx = TransactionEntity(
            uid = "t_old",
            type = TransactionType.EXPENSE,
            accountAmount = 5000.0,
            baseAmount = 5000.0,
            currencyUid = inr.uid,
            accountUid = savings.uid,
            categoryUid = diningSub.uid,
            timestamp = txMillis(today.minusMonths(1))
        )
        val thisMonthDirect = TransactionEntity(
            uid = "t_1",
            type = TransactionType.EXPENSE,
            accountAmount = 600.0,
            baseAmount = 600.0,
            currencyUid = inr.uid,
            accountUid = savings.uid,
            categoryUid = foodParent.uid,
            timestamp = txMillis(today)
        )
        val thisMonthSub = TransactionEntity(
            uid = "t_2",
            type = TransactionType.EXPENSE,
            accountAmount = 500.0,
            baseAmount = 500.0,
            currencyUid = inr.uid,
            accountUid = savings.uid,
            categoryUid = diningSub.uid,
            timestamp = txMillis(today)
        )

        // 600 + 500 = 1100 > 1000 (ignores prevMonthTx)
        val res1 = RuleEvaluationEngine.evaluate(
            rules = listOf(rule),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(prevMonthTx, thisMonthDirect, thisMonthSub),
            savedTransaction = thisMonthSub,
            today = today,
            zoneId = zone
        )
        assertEquals(1, res1.alerts.size)
        assertEquals("2026-11", res1.stateUpdates.single().lastTriggeredKey)

        // Same month already notified -> no duplicate
        val triggeredRule = rule.copy(lastTriggeredKey = "2026-11")
        val res2 = RuleEvaluationEngine.evaluate(
            rules = listOf(triggeredRule),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(prevMonthTx, thisMonthDirect, thisMonthSub),
            savedTransaction = thisMonthSub,
            today = today,
            zoneId = zone
        )
        assertTrue(res2.alerts.isEmpty())

        // Delete one tx so spend drops to 600 <= 1000 -> re-arms
        val res3 = RuleEvaluationEngine.evaluate(
            rules = listOf(triggeredRule),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(prevMonthTx, thisMonthDirect),
            savedTransaction = null,
            today = today,
            zoneId = zone
        )
        assertTrue(res3.alerts.isEmpty())
        assertNull(res3.stateUpdates.single().lastTriggeredKey)
    }

    @Test
    fun categorySpendRule_annualSubcategoryIsolation() {
        val rule = AlertRuleEntity(
            uid = "r_cat_y",
            type = AlertRuleType.CATEGORY_SPEND,
            categoryUid = diningSub.uid,
            period = RulePeriod.ANNUAL,
            thresholdAmount = 2000.0
        )

        val directFoodTx = TransactionEntity(
            uid = "t_food",
            type = TransactionType.EXPENSE,
            accountAmount = 3000.0,
            baseAmount = 3000.0,
            currencyUid = inr.uid,
            accountUid = savings.uid,
            categoryUid = foodParent.uid,
            timestamp = txMillis(LocalDate.of(2026, 2, 10))
        )
        val diningTx = TransactionEntity(
            uid = "t_dine",
            type = TransactionType.EXPENSE,
            accountAmount = 2100.0,
            baseAmount = 2100.0,
            currencyUid = inr.uid,
            accountUid = savings.uid,
            categoryUid = diningSub.uid,
            timestamp = txMillis(LocalDate.of(2026, 3, 15))
        )

        // Only parent food tx -> subcategory rule does NOT trigger
        val res1 = RuleEvaluationEngine.evaluate(
            rules = listOf(rule),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(directFoodTx),
            today = today,
            zoneId = zone
        )
        assertTrue(res1.alerts.isEmpty())

        // Dining tx in same year -> triggers with key "2026"
        val res2 = RuleEvaluationEngine.evaluate(
            rules = listOf(rule),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(directFoodTx, diningTx),
            today = today,
            zoneId = zone
        )
        assertEquals(1, res2.alerts.size)
        assertEquals("2026", res2.stateUpdates.single().lastTriggeredKey)
    }

    @Test
    fun defaultCreditCardUtilizationRules_30And100Percent() {
        val defaults = AlertRuleDefaults.defaultEntities().filter {
            it.type == AlertRuleType.CREDIT_CARD_UTILIZATION
        }
        val rule30 = defaults.first { it.uid == AlertRuleDefaults.DEFAULT_CC_UTIL_30_UID }
        val rule100 = defaults.first { it.uid == AlertRuleDefaults.DEFAULT_CC_UTIL_100_UID }

        // Exact 30% (30,000 of 100,000) -> >30% does NOT fire
        val tx30k = TransactionEntity(
            uid = "cc1",
            type = TransactionType.EXPENSE,
            accountAmount = 30000.0,
            baseAmount = 30000.0,
            currencyUid = inr.uid,
            accountUid = creditCard.uid,
            timestamp = txMillis(LocalDate.of(2026, 11, 15))
        )
        val res30 = RuleEvaluationEngine.evaluate(
            rules = listOf(rule30, rule100),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(tx30k),
            savedTransaction = tx30k,
            affectedAccountUids = setOf(creditCard.uid),
            today = today,
            zoneId = zone
        )
        assertTrue(res30.alerts.isEmpty())

        // Push to 35% (additional 5,000) -> >30% fires, 100% does not
        val tx5k = tx30k.copy(uid = "cc2", accountAmount = 5000.0, baseAmount = 5000.0)
        val res35 = RuleEvaluationEngine.evaluate(
            rules = listOf(rule30, rule100),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(tx30k, tx5k),
            savedTransaction = tx5k,
            affectedAccountUids = setOf(creditCard.uid),
            today = today,
            zoneId = zone
        )
        assertEquals(1, res35.alerts.size)
        assertEquals(rule30.uid, res35.alerts.single().ruleUid)
        val updatedRule30 = rule30.copy(lastTriggeredKey = res35.stateUpdates.single().lastTriggeredKey)

        // Push to exact 100% (additional 65,000) -> 30% stays quiet, 100% fires
        val tx65k = tx30k.copy(uid = "cc3", accountAmount = 65000.0, baseAmount = 65000.0)
        val res100 = RuleEvaluationEngine.evaluate(
            rules = listOf(updatedRule30, rule100),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(tx30k, tx5k, tx65k),
            savedTransaction = tx65k,
            affectedAccountUids = setOf(creditCard.uid),
            today = today,
            zoneId = zone
        )
        assertEquals(1, res100.alerts.size)
        assertEquals(rule100.uid, res100.alerts.single().ruleUid)

        // Card without credit limit -> ignored safely
        val noLimitTx = tx30k.copy(uid = "cc_nl", accountUid = cardWithoutLimit.uid, accountAmount = 50000.0, baseAmount = 50000.0)
        val resNoLimit = RuleEvaluationEngine.evaluate(
            rules = listOf(rule30, rule100),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(noLimitTx),
            savedTransaction = noLimitTx,
            affectedAccountUids = setOf(cardWithoutLimit.uid),
            today = today,
            zoneId = zone
        )
        assertTrue(resNoLimit.alerts.isEmpty())
    }

    @Test
    fun defaultGeneralAccountRule_zeroBalanceAndOverspend() {
        val rule = AlertRuleDefaults.defaultEntities().first {
            it.uid == AlertRuleDefaults.DEFAULT_GENERAL_ZERO_OR_OVERDRAFT_UID
        }

        // Untouched 0-balance cash account is NOT alerted when savings is modified
        val smallSavingsSpend = TransactionEntity(
            uid = "s1",
            type = TransactionType.EXPENSE,
            accountAmount = 200.0,
            baseAmount = 200.0,
            currencyUid = inr.uid,
            accountUid = savings.uid,
            timestamp = txMillis(today)
        )
        val resSmall = RuleEvaluationEngine.evaluate(
            rules = listOf(rule),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(smallSavingsSpend),
            savedTransaction = smallSavingsSpend,
            affectedAccountUids = setOf(savings.uid),
            today = today,
            zoneId = zone
        )
        assertTrue(resSmall.alerts.isEmpty())

        // Spend remaining 800 -> exact 0 balance -> fires zero alert
        val zeroingSpend = smallSavingsSpend.copy(uid = "s2", accountAmount = 800.0, baseAmount = 800.0)
        val resZero = RuleEvaluationEngine.evaluate(
            rules = listOf(rule),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(smallSavingsSpend, zeroingSpend),
            savedTransaction = zeroingSpend,
            affectedAccountUids = setOf(savings.uid),
            today = today,
            zoneId = zone
        )
        assertEquals(1, resZero.alerts.size)
        assertTrue(resZero.alerts.single().title.contains("Balance is"))
        val ruleAfterZero = rule.copy(lastTriggeredKey = resZero.stateUpdates.single().lastTriggeredKey)

        // Spend 150 more from 0 balance -> overspend alert
        val overSpend = smallSavingsSpend.copy(uid = "s3", accountAmount = 150.0, baseAmount = 150.0)
        val resOver = RuleEvaluationEngine.evaluate(
            rules = listOf(ruleAfterZero),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(smallSavingsSpend, zeroingSpend, overSpend),
            savedTransaction = overSpend,
            affectedAccountUids = setOf(savings.uid),
            today = today,
            zoneId = zone
        )
        assertEquals(1, resOver.alerts.size)
        assertTrue(resOver.alerts.single().title.contains("Exceeded available balance"))

        // Credit card overspend/zero is NOT triggered by general account rule
        val ccSpend = smallSavingsSpend.copy(uid = "cc_gen", accountUid = creditCard.uid, accountAmount = 500.0, baseAmount = 500.0)
        val resCc = RuleEvaluationEngine.evaluate(
            rules = listOf(rule),
            accounts = accounts,
            accountTypes = accountTypes,
            categories = categories,
            currencies = currencies,
            transactions = listOf(ccSpend),
            savedTransaction = ccSpend,
            affectedAccountUids = setOf(creditCard.uid),
            today = today,
            zoneId = zone
        )
        assertTrue(resCc.alerts.isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun validateRule_rejectsBlankTextRule() {
        RuleEvaluationEngine.validateRule(
            AlertRuleEntity(
                uid = "bad_txt",
                type = AlertRuleType.TRANSACTION_TEXT,
                matchText = "   "
            )
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun validateRule_rejectsNonPositiveCategoryThreshold() {
        RuleEvaluationEngine.validateRule(
            AlertRuleEntity(
                uid = "bad_cat",
                type = AlertRuleType.CATEGORY_SPEND,
                categoryUid = foodParent.uid,
                period = RulePeriod.MONTHLY,
                thresholdAmount = 0.0
            )
        )
    }
}
