package com.moneymanager.app.ui

import com.moneymanager.app.data.local.entity.AccountEntity
import com.moneymanager.app.data.local.entity.AccountType
import com.moneymanager.app.data.local.entity.AccountTypeDefaults
import com.moneymanager.app.data.local.entity.AccountTypeEntity
import com.moneymanager.app.data.local.entity.CurrencyEntity
import com.moneymanager.app.domain.AccountBalanceItem
import com.moneymanager.app.ui.screens.formatAccountBalanceText
import com.moneymanager.app.ui.screens.groupAccountBalancesByType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountsScreenGroupingTest {

    private val inr = CurrencyEntity(
        uid = "CURR_INR",
        name = "Indian Rupee",
        isoCode = "INR",
        symbol = "₹",
        rateToBase = 1.0,
        isMainCurrency = true
    )

    private val scapiaCoins = CurrencyEntity(
        uid = "CURR_SCAPIA",
        name = "Scapia Coins",
        isoCode = "SCP",
        symbol = "🪙",
        rateToBase = 0.25,
        isMainCurrency = false,
        isCustom = true
    )

    private fun balanceItem(
        uid: String,
        name: String,
        accountType: AccountType,
        accountTypeUid: String? = accountType.name,
        nativeBalance: Double,
        currency: CurrencyEntity = inr
    ): AccountBalanceItem {
        return AccountBalanceItem(
            account = AccountEntity(
                uid = uid,
                name = name,
                accountType = accountType,
                currencyUid = currency.uid,
                accountTypeUid = accountTypeUid
            ),
            currency = currency,
            nativeBalance = nativeBalance,
            baseBalance = nativeBalance * currency.rateToBase
        )
    }

    @Test
    fun groupsAccountsStrictlyByAccountTypeWithCumulativeBalances() {
        val accountTypes = AccountTypeDefaults.defaultEntities()
        val accountTypesMap = accountTypes.associateBy { it.uid }

        val balances = listOf(
            balanceItem("sav_1", "Salary", AccountType.SAVINGS, nativeBalance = 25490.68),
            balanceItem("sav_2", "Savings", AccountType.SAVINGS, nativeBalance = 167850.04),
            balanceItem("upi_1", "ICICI UPI", AccountType.UPI_DEBIT, nativeBalance = 4000.0),
            balanceItem("cc_1", "Airtel", AccountType.CREDIT_CARD, nativeBalance = 18675.22),
            balanceItem("cc_2", "Amazon Pay", AccountType.CREDIT_CARD, nativeBalance = 21028.00),
            balanceItem("fd_1", "FD", AccountType.INVESTMENT, nativeBalance = 61572.00),
            balanceItem("fd_2", "FD 2", AccountType.INVESTMENT, nativeBalance = 100000.00),
            balanceItem("eq_1", "Zerodha", AccountType.EQUITY, nativeBalance = 150000.00),
            balanceItem("mf_1", "Coin MF", AccountType.MUTUAL_FUNDS, nativeBalance = 85000.00)
        )

        val sections = groupAccountBalancesByType(balances, accountTypes, accountTypesMap)

        assertEquals(
            listOf(
                "Bank / Savings",
                "Credit Card",
                "Fixed Deposit / PPF / SGB",
                "Equity / Stocks",
                "Mutual Funds",
                "Linked UPI / Debit"
            ),
            sections.map { it.title }
        )

        assertFalse(sections.any { it.title == "Investments & Equity" })
        assertFalse(sections.any { it.title == "Bank & Savings" })

        val savingsSection = sections.first { it.typeUid == AccountType.SAVINGS.name }
        assertEquals(193340.72, savingsSection.cumulativeBalanceBase, 0.001)
        assertEquals("₹ 1,93,340.72", formatAccountBalanceText(savingsSection.cumulativeBalanceBase, "₹", savingsSection.isLiability))

        val ccSection = sections.first { it.typeUid == AccountType.CREDIT_CARD.name }
        assertTrue(ccSection.isLiability)
        assertEquals(39703.22, ccSection.cumulativeBalanceBase, 0.001)
        assertEquals("₹ 39,703.22", formatAccountBalanceText(ccSection.cumulativeBalanceBase, "₹", ccSection.isLiability))

        val fdSection = sections.first { it.typeUid == AccountType.INVESTMENT.name }
        assertEquals(161572.00, fdSection.cumulativeBalanceBase, 0.001)

        val eqSection = sections.first { it.typeUid == AccountType.EQUITY.name }
        assertEquals(150000.00, eqSection.cumulativeBalanceBase, 0.001)

        val mfSection = sections.first { it.typeUid == AccountType.MUTUAL_FUNDS.name }
        assertEquals(85000.00, mfSection.cumulativeBalanceBase, 0.001)

        val upiSection = sections.first { it.typeUid == AccountType.UPI_DEBIT.name }
        assertEquals(4000.00, upiSection.cumulativeBalanceBase, 0.001)
    }

    @Test
    fun supportsCustomAccountTypesAndCustomCurrenciesInCumulativeBalance() {
        val customPpf = AccountTypeEntity(
            uid = "TYPE_PPF",
            name = "PPF Account",
            baseType = AccountType.INVESTMENT,
            isLiability = false,
            sortOrder = 11
        )
        val accountTypes = AccountTypeDefaults.defaultEntities() + customPpf
        val accountTypesMap = accountTypes.associateBy { it.uid }

        val balances = listOf(
            balanceItem("fd_1", "HDFC FD", AccountType.INVESTMENT, nativeBalance = 50000.0),
            balanceItem("ppf_1", "SBI PPF", AccountType.INVESTMENT, accountTypeUid = "TYPE_PPF", nativeBalance = 120000.0),
            balanceItem("wal_1", "Paytm", AccountType.WALLET, nativeBalance = 1500.0),
            balanceItem("wal_2", "Scapia Rewards", AccountType.WALLET, nativeBalance = 4000.0, currency = scapiaCoins)
        )

        val sections = groupAccountBalancesByType(balances, accountTypes, accountTypesMap)

        assertEquals(
            listOf("Wallet / Prepaid", "Fixed Deposit / PPF / SGB", "PPF Account"),
            sections.map { it.title }
        )

        // Wallet cumulative balance combines INR 1,500 + 4,000 coins * 0.25 = 2,500
        val walletSection = sections.first { it.typeUid == AccountType.WALLET.name }
        assertEquals(2500.0, walletSection.cumulativeBalanceBase, 0.001)
        assertEquals(120000.0, sections.first { it.typeUid == "TYPE_PPF" }.cumulativeBalanceBase, 0.001)
    }

    @Test
    fun fallsBackGracefullyWhenAccountTypeNotInActiveList() {
        val balances = listOf(
            balanceItem("sav_1", "Main Bank", AccountType.SAVINGS, accountTypeUid = null, nativeBalance = 10000.0),
            balanceItem("cc_1", "Overpaid Card", AccountType.CREDIT_CARD, accountTypeUid = null, nativeBalance = -500.0)
        )

        val sections = groupAccountBalancesByType(balances, emptyList(), emptyMap())

        assertEquals(2, sections.size)
        assertEquals("Bank / Savings", sections[0].title)
        assertEquals(10000.0, sections[0].cumulativeBalanceBase, 0.001)
        assertEquals("Credit Card", sections[1].title)
        assertEquals(-500.0, sections[1].cumulativeBalanceBase, 0.001)
        assertEquals("+₹ 500.00 Cr", formatAccountBalanceText(sections[1].cumulativeBalanceBase, "₹", sections[1].isLiability))
    }
}
