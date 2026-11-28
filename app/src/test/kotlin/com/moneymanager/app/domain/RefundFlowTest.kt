package com.moneymanager.app.domain

import com.moneymanager.app.data.FakeMoneyManagerDao
import com.moneymanager.app.data.MoneyManagerRepository
import com.moneymanager.app.data.local.entity.AccountEntity
import com.moneymanager.app.data.local.entity.AccountType
import com.moneymanager.app.data.local.entity.CategoryEntity
import com.moneymanager.app.data.local.entity.CategoryType
import com.moneymanager.app.data.local.entity.CategoryWithSubcategories
import com.moneymanager.app.data.local.entity.CurrencyEntity
import com.moneymanager.app.data.local.entity.TagEntity
import com.moneymanager.app.data.local.entity.TransactionEntity
import com.moneymanager.app.data.local.entity.TransactionType
import com.moneymanager.app.data.local.entity.TransactionWithDetails
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RefundFlowTest {

    private lateinit var dao: FakeMoneyManagerDao
    private lateinit var repository: MoneyManagerRepository

    private val inr = CurrencyEntity(
        uid = "CURR_INR",
        name = "Indian Rupee",
        isoCode = "INR",
        symbol = "₹",
        rateToBase = 1.0,
        isMainCurrency = true
    )

    private val usd = CurrencyEntity(
        uid = "CURR_USD",
        name = "US Dollar",
        isoCode = "USD",
        symbol = "$",
        rateToBase = 84.0,
        isMainCurrency = false
    )

    private val activeSavings = AccountEntity(
        uid = "acc_savings",
        name = "HDFC Savings",
        accountType = AccountType.SAVINGS,
        currencyUid = inr.uid,
        openingBalance = 20000.0
    )

    private val archivedAccount = AccountEntity(
        uid = "acc_archived",
        name = "Old Wallet",
        accountType = AccountType.WALLET,
        currencyUid = inr.uid,
        openingBalance = 0.0,
        isArchived = true
    )

    private val usdCard = AccountEntity(
        uid = "acc_usd",
        name = "USD Card",
        accountType = AccountType.CREDIT_CARD,
        currencyUid = usd.uid,
        openingBalance = 0.0
    )

    private val foodParent = CategoryEntity(
        uid = "cat_food",
        name = "Food & Dining",
        type = CategoryType.EXPENSE,
        parentUid = null,
        icon = "🍜"
    )

    private val foodDeliverySub = CategoryEntity(
        uid = "cat_food_delivery",
        name = "Food Delivery",
        type = CategoryType.EXPENSE,
        parentUid = foodParent.uid,
        icon = "🛵"
    )

    @Before
    fun setup() = runTest {
        dao = FakeMoneyManagerDao()
        repository = MoneyManagerRepository(dao)
        dao.insertCurrencies(listOf(inr, usd))
        dao.insertAccounts(listOf(activeSavings, archivedAccount, usdCard))
        dao.insertCategories(listOf(foodParent, foodDeliverySub))
    }

    @Test
    fun testFormatEditableAmount_formatsWholeAndFractionalValues() {
        assertEquals("1450", RefundDraftBuilder.formatEditableAmount(1450.0))
        assertEquals("435.53", RefundDraftBuilder.formatEditableAmount(-435.53))
        assertEquals("99.50", RefundDraftBuilder.formatEditableAmount(99.5))
    }

    @Test
    fun testBuildRefundDraft_existingRefundsParentWithoutMatchingSubcategory_createsPendingSpec() {
        val refundsRoot = CategoryEntity(
            uid = "cat_refunds",
            name = "Refunds",
            type = CategoryType.INCOME,
            parentUid = null,
            icon = "📁"
        )
        val existingOtherSub = CategoryEntity(
            uid = "cat_refund_ecom",
            name = "e-commerce",
            type = CategoryType.INCOME,
            parentUid = refundsRoot.uid,
            icon = "🏷️"
        )
        val original = makeExpenseWithDetails(
            uid = "exp_1",
            amount = 650.0,
            account = activeSavings,
            currency = inr,
            category = foodDeliverySub,
            note = "Swiggy Order",
            description = "Spicy biryani",
            timestamp = 1_700_000_000_000L,
            tags = listOf(TagEntity("tag_1", "Lunch"))
        )

        val now = 1_800_000_000_000L
        val draft = RefundDraftBuilder.build(
            originalTx = original,
            incomeCategories = listOf(
                CategoryWithSubcategories(refundsRoot, listOf(existingOtherSub))
            ),
            nowMillis = now
        )

        assertEquals("Refund", draft.title)
        assertEquals(TransactionType.INCOME, draft.type)
        assertEquals(650.0, draft.amount!!, 0.001)
        assertEquals(activeSavings.uid, draft.accountUid)
        assertNull(draft.categoryUid)
        assertEquals("Refunds / Food Delivery", draft.categoryDisplayName)
        assertEquals("🛵", draft.categoryIcon)
        val pendingSpec = requireNotNull(draft.pendingRefundCategory)
        assertEquals(refundsRoot.uid, pendingSpec.existingParentUid)
        assertEquals("Refunds", pendingSpec.parentName)
        assertEquals("Food Delivery", pendingSpec.subcategoryName)
        assertEquals("Swiggy Order", draft.note)
        assertEquals("", draft.description)
        assertTrue(draft.tagUids.isEmpty())
        assertEquals(now, draft.timestamp)
        assertTrue(draft.lockType)
        assertFalse(draft.showContinueButton)
        assertTrue(draft.selectAmountOnOpen)
    }

    @Test
    fun testBuildRefundDraft_reusesExistingMatchingIncomeSubcategoryCaseInsensitive() {
        val refundRoot = CategoryEntity(
            uid = "cat_refund",
            name = "Refund",
            type = CategoryType.INCOME,
            parentUid = null,
            icon = "↩️"
        )
        val deletedMatchingSub = CategoryEntity(
            uid = "cat_refund_food_deleted",
            name = "food delivery",
            type = CategoryType.INCOME,
            parentUid = refundRoot.uid,
            icon = "🛵",
            isDeleted = true
        )
        val activeMatchingSub = CategoryEntity(
            uid = "cat_refund_food_active",
            name = "food delivery",
            type = CategoryType.INCOME,
            parentUid = refundRoot.uid,
            icon = "🍔",
            isDeleted = false
        )
        val original = makeExpenseWithDetails(
            uid = "exp_2",
            amount = 435.53,
            account = activeSavings,
            currency = inr,
            category = foodDeliverySub
        )

        val draft = RefundDraftBuilder.build(
            originalTx = original,
            incomeCategories = listOf(
                CategoryWithSubcategories(refundRoot, listOf(deletedMatchingSub, activeMatchingSub))
            )
        )

        assertEquals(activeMatchingSub.uid, draft.categoryUid)
        assertEquals("Refund / food delivery", draft.categoryDisplayName)
        assertEquals("🍔", draft.categoryIcon)
        assertNull(draft.pendingRefundCategory)
    }

    @Test
    fun testBuildRefundDraft_deletedMatchingSubcategoryOnly_fallsBackToPendingCreation() {
        val refundRoot = CategoryEntity(
            uid = "cat_refund",
            name = "Refund",
            type = CategoryType.INCOME,
            parentUid = null,
            icon = "↩️"
        )
        val deletedSub = CategoryEntity(
            uid = "cat_refund_food_deleted",
            name = "Food Delivery",
            type = CategoryType.INCOME,
            parentUid = refundRoot.uid,
            icon = "🛵",
            isDeleted = true
        )
        val original = makeExpenseWithDetails(
            uid = "exp_del",
            amount = 200.0,
            account = activeSavings,
            currency = inr,
            category = foodDeliverySub
        )

        val draft = RefundDraftBuilder.build(
            originalTx = original,
            incomeCategories = listOf(CategoryWithSubcategories(refundRoot, listOf(deletedSub)))
        )

        assertNull(draft.categoryUid)
        assertNotNull(draft.pendingRefundCategory)
        assertEquals("Food Delivery", draft.pendingRefundCategory!!.subcategoryName)
    }

    @Test
    fun testBuildRefundDraft_rootOnlyExpense_defaultsToRefundGeneral() {
        val original = makeExpenseWithDetails(
            uid = "exp_root_only",
            amount = 900.0,
            account = activeSavings,
            currency = inr,
            category = foodParent
        )

        val draft = RefundDraftBuilder.build(
            originalTx = original,
            incomeCategories = emptyList()
        )

        assertNull(draft.categoryUid)
        assertEquals("Refund", draft.categoryDisplayName)
        assertNotNull(draft.pendingRefundCategory)
        assertNull(draft.pendingRefundCategory!!.subcategoryName)
    }

    @Test
    fun testBuildRefundDraft_archivedAccountClearsAccountAndUsesBaseAmount_foreignCurrencyKeepsNative() {
        val archivedOriginal = makeExpenseWithDetails(
            uid = "exp_arch",
            amount = 250.0,
            baseAmount = 250.0,
            account = archivedAccount,
            currency = inr,
            category = foodDeliverySub
        )
        val archivedDraft = RefundDraftBuilder.build(archivedOriginal, emptyList())
        assertEquals("", archivedDraft.accountUid)
        assertEquals(250.0, archivedDraft.amount!!, 0.001)

        val foreignOriginal = makeExpenseWithDetails(
            uid = "exp_usd",
            amount = 12.50,
            baseAmount = 1050.0,
            account = usdCard,
            currency = usd,
            category = foodDeliverySub
        )
        val foreignDraft = RefundDraftBuilder.build(foreignOriginal, emptyList())
        assertEquals(usdCard.uid, foreignDraft.accountUid)
        assertEquals(12.50, foreignDraft.amount!!, 0.001)
    }

    @Test
    fun testResolveOrCreateRefundCategory_createsMissingAndReusesOnRepeatWithoutTouchingOriginal() = runTest {
        val originalExpense = TransactionEntity(
            uid = "exp_original_1",
            type = TransactionType.EXPENSE,
            accountAmount = 1200.0,
            baseAmount = 1200.0,
            exchangeRate = 1.0,
            currencyUid = inr.uid,
            accountUid = activeSavings.uid,
            categoryUid = foodDeliverySub.uid,
            note = "Amazon Order",
            description = "Headphones",
            timestamp = 1_700_000_000_000L
        )
        val originalTag = TagEntity("tag_orig", "Electronics")
        repository.saveTransaction(originalExpense, listOf(originalTag))

        val originalWithDetails = dao.getTransactionById("exp_original_1")!!
        val draft = RefundDraftBuilder.build(
            originalTx = originalWithDetails,
            incomeCategories = repository.getCategoriesWithSubcategories(CategoryType.INCOME).first(),
            nowMillis = 1_800_000_000_000L
        )

        val firstResolvedCatUid = repository.resolveOrCreateRefundCategory(draft.pendingRefundCategory!!)
        val refundTx = TransactionEntity(
            uid = "inc_refund_1",
            type = draft.type,
            accountAmount = 800.0,
            baseAmount = 800.0,
            exchangeRate = 1.0,
            currencyUid = inr.uid,
            accountUid = draft.accountUid,
            categoryUid = firstResolvedCatUid,
            note = draft.note,
            description = draft.description,
            timestamp = draft.timestamp
        )
        repository.saveTransaction(refundTx, emptyList())

        // Original expense must remain completely untouched
        val reloadedOriginal = dao.getTransactionById("exp_original_1")!!
        assertEquals(TransactionType.EXPENSE, reloadedOriginal.transaction.type)
        assertEquals(1200.0, reloadedOriginal.transaction.accountAmount, 0.001)
        assertEquals(foodDeliverySub.uid, reloadedOriginal.transaction.categoryUid)
        assertEquals("Amazon Order", reloadedOriginal.transaction.note)
        assertEquals("Headphones", reloadedOriginal.transaction.description)
        assertEquals(1, reloadedOriginal.tags.size)
        assertEquals("Electronics", reloadedOriginal.tags.first().name)

        // New refund must exist with newly created Income Refund -> Food Delivery category
        val reloadedRefund = dao.getTransactionById("inc_refund_1")!!
        assertNotEquals(reloadedOriginal.transaction.uid, reloadedRefund.transaction.uid)
        assertEquals(TransactionType.INCOME, reloadedRefund.transaction.type)
        assertEquals(800.0, reloadedRefund.transaction.accountAmount, 0.001)
        val reloadedCategory = requireNotNull(reloadedRefund.category)
        assertEquals(CategoryType.INCOME, reloadedCategory.type)
        assertEquals("Food Delivery", reloadedCategory.name)
        assertEquals("", reloadedRefund.transaction.description)
        assertTrue(reloadedRefund.tags.isEmpty())

        // Repeating resolution with a pending spec must reuse the exact same subcategory without duplicates
        val secondResolvedCatUid = repository.resolveOrCreateRefundCategory(requireNotNull(draft.pendingRefundCategory))
        assertEquals(firstResolvedCatUid, secondResolvedCatUid)

        val incomeRefundRoots = dao.getAllCategoriesRaw().filter {
            !it.isDeleted && it.type == CategoryType.INCOME && it.parentUid == null &&
                RefundDraftBuilder.isRefundCategoryName(it.name)
        }
        assertEquals(1, incomeRefundRoots.size)
        assertEquals("Refund", incomeRefundRoots.first().name)

        val incomeRefundSubs = dao.getAllCategoriesRaw().filter {
            !it.isDeleted && it.type == CategoryType.INCOME && it.parentUid == incomeRefundRoots.first().uid
        }
        assertEquals(1, incomeRefundSubs.size)
    }

    private fun makeExpenseWithDetails(
        uid: String,
        amount: Double,
        baseAmount: Double = amount,
        account: AccountEntity,
        currency: CurrencyEntity,
        category: CategoryEntity?,
        note: String = "Merchant",
        description: String = "Details",
        timestamp: Long = 1_700_000_000_000L,
        tags: List<TagEntity> = emptyList()
    ): TransactionWithDetails {
        return TransactionWithDetails(
            transaction = TransactionEntity(
                uid = uid,
                type = TransactionType.EXPENSE,
                accountAmount = amount,
                baseAmount = baseAmount,
                exchangeRate = currency.rateToBase,
                currencyUid = currency.uid,
                accountUid = account.uid,
                categoryUid = category?.uid,
                note = note,
                description = description,
                timestamp = timestamp
            ),
            account = account,
            toAccount = null,
            category = category,
            currency = currency,
            tags = tags
        )
    }
}
