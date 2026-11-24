package com.moneymanager.app.domain.rules

import com.moneymanager.app.data.local.entity.AccountEntity
import com.moneymanager.app.data.local.entity.AccountType
import com.moneymanager.app.data.local.entity.AccountTypeEntity
import com.moneymanager.app.data.local.entity.AccountWithCurrency
import com.moneymanager.app.data.local.entity.AlertRuleEntity
import com.moneymanager.app.data.local.entity.AlertRuleType
import com.moneymanager.app.data.local.entity.CategoryEntity
import com.moneymanager.app.data.local.entity.CurrencyEntity
import com.moneymanager.app.data.local.entity.RuleComparison
import com.moneymanager.app.data.local.entity.RulePeriod
import com.moneymanager.app.data.local.entity.TransactionEntity
import com.moneymanager.app.data.local.entity.TransactionType
import com.moneymanager.app.data.local.entity.resolvedBaseType
import com.moneymanager.app.data.local.entity.resolvedIsLiability
import com.moneymanager.app.domain.AccountBalanceItem
import com.moneymanager.app.domain.CreditCardStatementEngine
import com.moneymanager.app.domain.CurrencyFormatter
import com.moneymanager.app.domain.NetWorthCalculator
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

data class TriggeredRuleAlert(
    val ruleUid: String,
    val ruleType: AlertRuleType,
    val title: String,
    val message: String
)

data class RuleStateUpdate(
    val ruleUid: String,
    val lastTriggeredKey: String?,
    val lastTriggeredAt: Long?
)

data class RuleEvaluationResult(
    val alerts: List<TriggeredRuleAlert>,
    val stateUpdates: List<RuleStateUpdate>
)

object RuleEvaluationEngine {

    private const val BALANCE_EPSILON = 0.005

    fun validateRule(rule: AlertRuleEntity) {
        when (rule.type) {
            AlertRuleType.ACCOUNT_BALANCE -> {
                require(!rule.accountUid.isNullOrBlank()) { "Please select an account" }
                require(rule.comparison == RuleComparison.BELOW || rule.comparison == RuleComparison.ABOVE) {
                    "Please choose Below or Above"
                }
                val threshold = rule.thresholdAmount
                require(threshold != null && threshold.isFinite()) {
                    "Please enter a valid threshold amount"
                }
            }
            AlertRuleType.TRANSACTION_TEXT -> {
                require(!rule.matchText.isNullOrBlank()) { "Please enter text to match" }
            }
            AlertRuleType.CATEGORY_SPEND -> {
                require(!rule.categoryUid.isNullOrBlank()) { "Please select a category or subcategory" }
                require(rule.period != null) { "Please select Monthly or Annual" }
                val threshold = rule.thresholdAmount
                require(threshold != null && threshold.isFinite() && threshold > 0.0) {
                    "Threshold amount must be greater than 0"
                }
            }
            AlertRuleType.CREDIT_CARD_UTILIZATION -> {
                require(rule.comparison == RuleComparison.ABOVE || rule.comparison == RuleComparison.AT_OR_ABOVE) {
                    "Invalid credit card utilization comparison"
                }
                val threshold = rule.thresholdAmount
                require(threshold != null && threshold.isFinite() && threshold > 0.0) {
                    "Utilization percentage must be greater than 0"
                }
            }
            AlertRuleType.ACCOUNT_LOW_OR_OVERDRAFT -> Unit
        }
    }

    fun describeRule(
        rule: AlertRuleEntity,
        accountsMap: Map<String, AccountWithCurrency>,
        categoriesMap: Map<String, CategoryEntity>,
        mainCurrencySymbol: String = "₹"
    ): String {
        return when (rule.type) {
            AlertRuleType.ACCOUNT_BALANCE -> {
                val accWithCurr = rule.accountUid?.let { accountsMap[it] }
                val accName = accWithCurr?.account?.name ?: "Selected account"
                val symbol = accWithCurr?.currency?.symbol ?: mainCurrencySymbol
                val dir = if (rule.comparison == RuleComparison.ABOVE) "above" else "below"
                val amt = CurrencyFormatter.formatAmountWithSymbol(
                    amount = rule.thresholdAmount ?: 0.0,
                    symbol = symbol
                )
                "$accName balance goes $dir $amt"
            }
            AlertRuleType.TRANSACTION_TEXT -> {
                val query = rule.matchText?.trim().orEmpty()
                "Note or memo contains \"$query\""
            }
            AlertRuleType.CATEGORY_SPEND -> {
                val cat = rule.categoryUid?.let { categoriesMap[it] }
                val parent = cat?.parentUid?.let { categoriesMap[it] }
                val catLabel = when {
                    parent != null -> "${parent.name} / ${cat.name}"
                    cat != null -> cat.name
                    else -> "Selected category"
                }
                val periodLabel = (rule.period ?: RulePeriod.MONTHLY).label
                val amt = CurrencyFormatter.formatAmountWithSymbol(
                    amount = rule.thresholdAmount ?: 0.0,
                    symbol = mainCurrencySymbol
                )
                "$periodLabel $catLabel spend goes above $amt"
            }
            AlertRuleType.CREDIT_CARD_UTILIZATION -> {
                val pct = (rule.thresholdAmount ?: 30.0).roundToInt()
                val op = if (rule.comparison == RuleComparison.AT_OR_ABOVE) "$pct% or more" else "more than $pct%"
                "Any credit card cycle spend reaches $op of credit limit"
            }
            AlertRuleType.ACCOUNT_LOW_OR_OVERDRAFT -> {
                "Any general account hits 0 balance or a spend exceeds available balance"
            }
        }
    }

    fun evaluate(
        rules: List<AlertRuleEntity>,
        accounts: List<AccountWithCurrency>,
        accountTypes: List<AccountTypeEntity>,
        categories: List<CategoryEntity>,
        currencies: List<CurrencyEntity>,
        transactions: List<TransactionEntity>,
        savedTransaction: TransactionEntity? = null,
        affectedAccountUids: Set<String> = emptySet(),
        today: LocalDate = LocalDate.now(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        nowMillis: Long = System.currentTimeMillis()
    ): RuleEvaluationResult {
        val enabledRules = rules.filter { it.isEnabled }
        if (enabledRules.isEmpty()) {
            return RuleEvaluationResult(emptyList(), emptyList())
        }

        val mainCurrency = currencies.firstOrNull { it.isMainCurrency }
            ?: currencies.firstOrNull()
            ?: CurrencyEntity(
                uid = "CURRENCY_INR",
                name = "INR - India (₹)",
                isoCode = "INR",
                symbol = "₹",
                rateToBase = 1.0,
                isMainCurrency = true
            )
        val accountTypesMap = accountTypes.associateBy { it.uid }
        val accountsMap = accounts.associateBy { it.account.uid }
        val categoriesMap = categories.associateBy { it.uid }
        val activeTransactions = transactions.filter { !it.isDeleted }

        val needsBalances = enabledRules.any {
            it.type == AlertRuleType.ACCOUNT_BALANCE || it.type == AlertRuleType.ACCOUNT_LOW_OR_OVERDRAFT
        }
        val balanceByAccountUid: Map<String, AccountBalanceItem> = if (needsBalances) {
            NetWorthCalculator.calculate(accounts, activeTransactions, mainCurrency, accountTypesMap)
                .accountBalances
                .associateBy { it.account.uid }
        } else {
            emptyMap()
        }

        val alerts = mutableListOf<TriggeredRuleAlert>()
        val stateUpdates = mutableListOf<RuleStateUpdate>()

        for (rule in enabledRules) {
            when (rule.type) {
                AlertRuleType.ACCOUNT_BALANCE -> {
                    evaluateAccountBalanceRule(
                        rule = rule,
                        balanceByAccountUid = balanceByAccountUid,
                        affectedAccountUids = affectedAccountUids,
                        nowMillis = nowMillis,
                        alerts = alerts,
                        stateUpdates = stateUpdates
                    )
                }
                AlertRuleType.TRANSACTION_TEXT -> {
                    evaluateTransactionTextRule(
                        rule = rule,
                        savedTransaction = savedTransaction,
                        accountsMap = accountsMap,
                        mainCurrency = mainCurrency,
                        nowMillis = nowMillis,
                        alerts = alerts,
                        stateUpdates = stateUpdates
                    )
                }
                AlertRuleType.CATEGORY_SPEND -> {
                    evaluateCategorySpendRule(
                        rule = rule,
                        categoriesMap = categoriesMap,
                        transactions = activeTransactions,
                        mainCurrency = mainCurrency,
                        today = today,
                        zoneId = zoneId,
                        nowMillis = nowMillis,
                        alerts = alerts,
                        stateUpdates = stateUpdates
                    )
                }
                AlertRuleType.CREDIT_CARD_UTILIZATION -> {
                    evaluateCreditCardUtilizationRule(
                        rule = rule,
                        accounts = accounts,
                        accountTypesMap = accountTypesMap,
                        transactions = activeTransactions,
                        affectedAccountUids = affectedAccountUids,
                        today = today,
                        zoneId = zoneId,
                        nowMillis = nowMillis,
                        alerts = alerts,
                        stateUpdates = stateUpdates
                    )
                }
                AlertRuleType.ACCOUNT_LOW_OR_OVERDRAFT -> {
                    evaluateGeneralAccountLowOrOverdraftRule(
                        rule = rule,
                        accounts = accounts,
                        accountTypesMap = accountTypesMap,
                        balanceByAccountUid = balanceByAccountUid,
                        savedTransaction = savedTransaction,
                        affectedAccountUids = affectedAccountUids,
                        nowMillis = nowMillis,
                        alerts = alerts,
                        stateUpdates = stateUpdates
                    )
                }
            }
        }

        return RuleEvaluationResult(alerts = alerts, stateUpdates = stateUpdates)
    }

    private fun evaluateAccountBalanceRule(
        rule: AlertRuleEntity,
        balanceByAccountUid: Map<String, AccountBalanceItem>,
        affectedAccountUids: Set<String>,
        nowMillis: Long,
        alerts: MutableList<TriggeredRuleAlert>,
        stateUpdates: MutableList<RuleStateUpdate>
    ) {
        val targetAccUid = rule.accountUid ?: return
        if (affectedAccountUids.isNotEmpty() && targetAccUid !in affectedAccountUids) return
        val item = balanceByAccountUid[targetAccUid] ?: return
        if (item.account.isArchived) return

        val threshold = rule.thresholdAmount ?: return
        val comparison = rule.comparison ?: return
        val balance = item.nativeBalance
        val isBreached = when (comparison) {
            RuleComparison.BELOW -> balance < threshold
            RuleComparison.ABOVE -> balance > threshold
            RuleComparison.AT_OR_ABOVE -> balance >= threshold
        }

        val triggeredKey = "BREACHED"
        if (isBreached && rule.lastTriggeredKey != triggeredKey) {
            val balFormatted = CurrencyFormatter.formatAmountWithSymbol(balance, item.currency.symbol)
            val threshFormatted = CurrencyFormatter.formatAmountWithSymbol(threshold, item.currency.symbol)
            val dirWord = when (comparison) {
                RuleComparison.BELOW -> "below"
                RuleComparison.ABOVE -> "above"
                RuleComparison.AT_OR_ABOVE -> "at or above"
            }
            val title = rule.name.ifBlank { "${item.account.name} balance alert" }
            val message = "${item.account.name} balance is $balFormatted ($dirWord $threshFormatted)."
            alerts.add(TriggeredRuleAlert(rule.uid, rule.type, title, message))
            stateUpdates.add(RuleStateUpdate(rule.uid, triggeredKey, nowMillis))
        } else if (!isBreached && rule.lastTriggeredKey != null) {
            stateUpdates.add(RuleStateUpdate(rule.uid, null, null))
        }
    }

    private fun evaluateTransactionTextRule(
        rule: AlertRuleEntity,
        savedTransaction: TransactionEntity?,
        accountsMap: Map<String, AccountWithCurrency>,
        mainCurrency: CurrencyEntity,
        nowMillis: Long,
        alerts: MutableList<TriggeredRuleAlert>,
        stateUpdates: MutableList<RuleStateUpdate>
    ) {
        if (savedTransaction == null || savedTransaction.isDeleted) return
        val keyword = rule.matchText?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val matchesNote = savedTransaction.note.contains(keyword, ignoreCase = true)
        val matchesDesc = savedTransaction.description.contains(keyword, ignoreCase = true)
        if (!matchesNote && !matchesDesc) return

        val accWithCurr = accountsMap[savedTransaction.accountUid]
        val accName = accWithCurr?.account?.name ?: "Account"
        val symbol = accWithCurr?.currency?.symbol ?: mainCurrency.symbol
        val amtFormatted = CurrencyFormatter.formatAmountWithSymbol(abs(savedTransaction.accountAmount), symbol)
        val snippet = listOf(savedTransaction.note.trim(), savedTransaction.description.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" • ")

        val title = rule.name.ifBlank { "Transaction matched \"$keyword\"" }
        val message = "$amtFormatted on $accName matched \"$keyword\" ($snippet)."
        alerts.add(TriggeredRuleAlert(rule.uid, rule.type, title, message))
        stateUpdates.add(RuleStateUpdate(rule.uid, rule.lastTriggeredKey, nowMillis))
    }

    private fun evaluateCategorySpendRule(
        rule: AlertRuleEntity,
        categoriesMap: Map<String, CategoryEntity>,
        transactions: List<TransactionEntity>,
        mainCurrency: CurrencyEntity,
        today: LocalDate,
        zoneId: ZoneId,
        nowMillis: Long,
        alerts: MutableList<TriggeredRuleAlert>,
        stateUpdates: MutableList<RuleStateUpdate>
    ) {
        val targetCatUid = rule.categoryUid ?: return
        val category = categoriesMap[targetCatUid] ?: return
        val threshold = rule.thresholdAmount ?: return
        val period = rule.period ?: RulePeriod.MONTHLY

        val (periodKey, startDate, endDate) = when (period) {
            RulePeriod.MONTHLY -> {
                val ym = YearMonth.from(today)
                Triple(ym.toString(), ym.atDay(1), ym.atEndOfMonth())
            }
            RulePeriod.ANNUAL -> {
                val year = today.year
                Triple(year.toString(), LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))
            }
        }

        val startMillis = startDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val endMillis = endDate.atTime(LocalTime.MAX).atZone(zoneId).toInstant().toEpochMilli()

        val totalSpend = transactions.asSequence()
            .filter { tx ->
                !tx.isDeleted &&
                    tx.type == TransactionType.EXPENSE &&
                    tx.timestamp in startMillis..endMillis &&
                    tx.categoryUid != null &&
                    (tx.categoryUid == targetCatUid || categoriesMap[tx.categoryUid]?.parentUid == targetCatUid)
            }
            .sumOf { it.baseAmount }

        if (totalSpend > threshold && rule.lastTriggeredKey != periodKey) {
            val parent = category.parentUid?.let { categoriesMap[it] }
            val catLabel = if (parent != null) "${parent.name} / ${category.name}" else category.name
            val spentFormatted = CurrencyFormatter.formatAmountWithSymbol(totalSpend, mainCurrency.symbol)
            val limitFormatted = CurrencyFormatter.formatAmountWithSymbol(threshold, mainCurrency.symbol)
            val title = rule.name.ifBlank { "${period.label} $catLabel limit exceeded" }
            val message = "${period.label} spending for $catLabel reached $spentFormatted (limit: $limitFormatted)."
            alerts.add(TriggeredRuleAlert(rule.uid, rule.type, title, message))
            stateUpdates.add(RuleStateUpdate(rule.uid, periodKey, nowMillis))
        } else if (totalSpend <= threshold && rule.lastTriggeredKey == periodKey) {
            stateUpdates.add(RuleStateUpdate(rule.uid, null, null))
        }
    }

    private fun evaluateCreditCardUtilizationRule(
        rule: AlertRuleEntity,
        accounts: List<AccountWithCurrency>,
        accountTypesMap: Map<String, AccountTypeEntity>,
        transactions: List<TransactionEntity>,
        affectedAccountUids: Set<String>,
        today: LocalDate,
        zoneId: ZoneId,
        nowMillis: Long,
        alerts: MutableList<TriggeredRuleAlert>,
        stateUpdates: MutableList<RuleStateUpdate>
    ) {
        val thresholdPct = rule.thresholdAmount ?: return
        val comparison = rule.comparison ?: RuleComparison.ABOVE

        val candidateCards = accounts.filter { accWithCurr ->
            val acc = accWithCurr.account
            !acc.isArchived &&
                acc.resolvedBaseType(accountTypesMap) == AccountType.CREDIT_CARD &&
                (acc.creditLimit != null && acc.creditLimit > 0.0) &&
                (rule.accountUid == null || acc.uid == rule.accountUid) &&
                (affectedAccountUids.isEmpty() || acc.uid in affectedAccountUids)
        }
        if (candidateCards.isEmpty()) return

        val originalTokens = parseTokens(rule.lastTriggeredKey)
        val updatedTokens = originalTokens.toMutableSet()
        var alertEmitted = false

        for (cardWithCurr in candidateCards) {
            val card = cardWithCurr.account
            val limit = card.creditLimit ?: continue
            val cardTxs = transactions.filter { it.accountUid == card.uid || it.toAccountUid == card.uid }
            val summary = CreditCardStatementEngine.calculateStatement(card, cardTxs, today, zoneId)
            val cycleToken = "${card.uid}:${summary.nextStatementDate}"

            // Prune stale tokens from earlier cycles of this card
            updatedTokens.removeAll { it.startsWith("${card.uid}:") && it != cycleToken }

            val utilizationPct = (summary.unbilledAmount / limit) * 100.0
            val isBreached = when (comparison) {
                RuleComparison.ABOVE -> utilizationPct > thresholdPct
                RuleComparison.AT_OR_ABOVE -> utilizationPct >= thresholdPct
                RuleComparison.BELOW -> utilizationPct < thresholdPct
            }

            if (isBreached) {
                if (cycleToken !in updatedTokens) {
                    val pctRounded = utilizationPct.roundToInt()
                    val spentFormatted = CurrencyFormatter.formatAmountWithSymbol(
                        summary.unbilledAmount,
                        cardWithCurr.currency.symbol
                    )
                    val limitFormatted = CurrencyFormatter.formatAmountWithSymbol(
                        limit,
                        cardWithCurr.currency.symbol
                    )
                    val title = "${card.name}: $pctRounded% of credit limit used"
                    val message = "Current cycle spend is $spentFormatted of $limitFormatted limit ($pctRounded%)."
                    alerts.add(TriggeredRuleAlert(rule.uid, rule.type, title, message))
                    updatedTokens.add(cycleToken)
                    alertEmitted = true
                }
            } else {
                updatedTokens.remove(cycleToken)
            }
        }

        if (updatedTokens != originalTokens) {
            val serialized = updatedTokens.sorted().joinToString(",").ifBlank { null }
            val triggeredAt = if (alertEmitted) nowMillis else rule.lastTriggeredAt
            stateUpdates.add(RuleStateUpdate(rule.uid, serialized, triggeredAt))
        }
    }

    private fun evaluateGeneralAccountLowOrOverdraftRule(
        rule: AlertRuleEntity,
        accounts: List<AccountWithCurrency>,
        accountTypesMap: Map<String, AccountTypeEntity>,
        balanceByAccountUid: Map<String, AccountBalanceItem>,
        savedTransaction: TransactionEntity?,
        affectedAccountUids: Set<String>,
        nowMillis: Long,
        alerts: MutableList<TriggeredRuleAlert>,
        stateUpdates: MutableList<RuleStateUpdate>
    ) {
        if (affectedAccountUids.isEmpty()) return

        val candidateAccounts = accounts.filter { accWithCurr ->
            val acc = accWithCurr.account
            !acc.isArchived &&
                !acc.resolvedIsLiability(accountTypesMap) &&
                (rule.accountUid == null || acc.uid == rule.accountUid) &&
                acc.uid in affectedAccountUids
        }
        if (candidateAccounts.isEmpty()) return

        val originalTokens = parseTokens(rule.lastTriggeredKey)
        val updatedTokens = originalTokens.toMutableSet()
        var alertEmitted = false

        for (accWithCurr in candidateAccounts) {
            val acc = accWithCurr.account
            val balanceItem = balanceByAccountUid[acc.uid] ?: continue
            val balance = balanceItem.nativeBalance
            val symbol = balanceItem.currency.symbol
            val zeroToken = "${acc.uid}:ZERO"

            val spentOutOfAccount = savedTransaction != null &&
                !savedTransaction.isDeleted &&
                savedTransaction.accountUid == acc.uid &&
                (savedTransaction.type == TransactionType.EXPENSE || savedTransaction.type == TransactionType.TRANSFER)

            if (spentOutOfAccount && balance < -BALANCE_EPSILON && savedTransaction != null) {
                val spendAmt = savedTransaction.accountAmount
                val availableBefore = balance + spendAmt
                val spendFormatted = CurrencyFormatter.formatAmountWithSymbol(spendAmt, symbol)
                val availFormatted = CurrencyFormatter.formatAmountWithSymbol(availableBefore, symbol)
                val newBalFormatted = CurrencyFormatter.formatAmountWithSymbol(balance, symbol)
                alerts.add(
                    TriggeredRuleAlert(
                        ruleUid = rule.uid,
                        ruleType = rule.type,
                        title = "${acc.name}: Exceeded available balance",
                        message = "Spent $spendFormatted when available balance was $availFormatted. Balance is now $newBalFormatted."
                    )
                )
                updatedTokens.remove(zeroToken)
                alertEmitted = true
            } else if (abs(balance) <= BALANCE_EPSILON) {
                if (zeroToken !in updatedTokens) {
                    val zeroFormatted = CurrencyFormatter.formatAmountWithSymbol(0.0, symbol)
                    alerts.add(
                        TriggeredRuleAlert(
                            ruleUid = rule.uid,
                            ruleType = rule.type,
                            title = "${acc.name}: Balance is $zeroFormatted",
                            message = "${acc.name} balance has reached $zeroFormatted."
                        )
                    )
                    updatedTokens.add(zeroToken)
                    alertEmitted = true
                }
            } else if (balance > BALANCE_EPSILON) {
                updatedTokens.remove(zeroToken)
            }
        }

        if (updatedTokens != originalTokens) {
            val serialized = updatedTokens.sorted().joinToString(",").ifBlank { null }
            val triggeredAt = if (alertEmitted) nowMillis else rule.lastTriggeredAt
            stateUpdates.add(RuleStateUpdate(rule.uid, serialized, triggeredAt))
        }
    }

    private fun parseTokens(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }
}
