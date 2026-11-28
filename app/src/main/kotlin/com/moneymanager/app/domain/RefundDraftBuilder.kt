package com.moneymanager.app.domain

import com.moneymanager.app.data.local.entity.CategoryWithSubcategories
import com.moneymanager.app.data.local.entity.TransactionType
import com.moneymanager.app.data.local.entity.TransactionWithDetails
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

/**
 * Describes an Income "Refund" root category and optional subcategory to resolve or create
 * on save when they do not yet exist in the database.
 */
data class PendingRefundCategorySpec(
    val existingParentUid: String?,
    val parentName: String,
    val subcategoryName: String?,
    val subcategoryIcon: String
)

/**
 * Immutable prefill configuration passed to [com.moneymanager.app.ui.screens.AddEditTransactionSheet]
 * for creating a new transaction from an existing context (e.g. Refund from an Expense row).
 */
data class TransactionPrefill(
    val key: String,
    val title: String,
    val type: TransactionType,
    val amount: Double? = null,
    val accountUid: String = "",
    val categoryUid: String? = null,
    val categoryDisplayName: String = "",
    val categoryIcon: String = "",
    val pendingRefundCategory: PendingRefundCategorySpec? = null,
    val note: String = "",
    val description: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    val tagUids: Set<String> = emptySet(),
    val lockType: Boolean = false,
    val showContinueButton: Boolean = true,
    val selectAmountOnOpen: Boolean = false
)

/**
 * Builds [TransactionPrefill] drafts for marking an expense transaction as a refund.
 */
object RefundDraftBuilder {

    fun isRefundCategoryName(name: String): Boolean {
        val normalized = name.trim().lowercase(Locale.ROOT)
        return normalized == "refund" || normalized == "refunds"
    }

    fun formatEditableAmount(amount: Double): String {
        val rounded = round(abs(amount) * 100.0) / 100.0
        return if (abs(rounded - rounded.toLong().toDouble()) < 0.0001) {
            String.format(Locale.US, "%d", rounded.toLong())
        } else {
            String.format(Locale.US, "%.2f", rounded)
        }
    }

    fun build(
        originalTx: TransactionWithDetails,
        incomeCategories: List<CategoryWithSubcategories>,
        nowMillis: Long = System.currentTimeMillis()
    ): TransactionPrefill {
        val existingParent = incomeCategories.firstOrNull {
            !it.category.isDeleted && isRefundCategoryName(it.category.name)
        }
        val parentName = existingParent?.category?.name ?: "Refund"
        val parentIcon = existingParent?.category?.icon?.ifBlank { "↩️" } ?: "↩️"

        val origSubcategory = originalTx.category?.takeIf {
            it.parentUid != null && it.name.isNotBlank()
        }

        val resolvedCategoryUid: String?
        val categoryDisplayName: String
        val categoryIcon: String
        val pendingRefundCategory: PendingRefundCategorySpec?

        if (origSubcategory != null) {
            val subName = origSubcategory.name.trim()
            val matchedSub = existingParent?.subcategories?.firstOrNull {
                !it.isDeleted && it.name.trim().equals(subName, ignoreCase = true)
            }
            if (matchedSub != null) {
                resolvedCategoryUid = matchedSub.uid
                categoryDisplayName = "$parentName / ${matchedSub.name}"
                categoryIcon = matchedSub.icon
                pendingRefundCategory = null
            } else {
                val subIcon = origSubcategory.icon.ifBlank { "🏷️" }
                resolvedCategoryUid = null
                categoryDisplayName = "$parentName / $subName"
                categoryIcon = subIcon
                pendingRefundCategory = PendingRefundCategorySpec(
                    existingParentUid = existingParent?.category?.uid,
                    parentName = parentName,
                    subcategoryName = subName,
                    subcategoryIcon = subIcon
                )
            }
        } else {
            if (existingParent != null) {
                resolvedCategoryUid = existingParent.category.uid
                categoryDisplayName = parentName
                categoryIcon = parentIcon
                pendingRefundCategory = null
            } else {
                resolvedCategoryUid = null
                categoryDisplayName = "Refund"
                categoryIcon = "↩️"
                pendingRefundCategory = PendingRefundCategorySpec(
                    existingParentUid = null,
                    parentName = "Refund",
                    subcategoryName = null,
                    subcategoryIcon = ""
                )
            }
        }

        val isOriginalAccountActive = !originalTx.account.isArchived
        val accountUid = if (isOriginalAccountActive) originalTx.account.uid else ""
        val amount = abs(
            if (isOriginalAccountActive) {
                originalTx.transaction.accountAmount
            } else {
                originalTx.transaction.baseAmount
            }
        )

        return TransactionPrefill(
            key = "refund_${originalTx.transaction.uid}_$nowMillis",
            title = "Refund",
            type = TransactionType.INCOME,
            amount = amount,
            accountUid = accountUid,
            categoryUid = resolvedCategoryUid,
            categoryDisplayName = categoryDisplayName,
            categoryIcon = categoryIcon,
            pendingRefundCategory = pendingRefundCategory,
            note = originalTx.transaction.note,
            description = "",
            timestamp = nowMillis,
            tagUids = emptySet(),
            lockType = true,
            showContinueButton = false,
            selectAmountOnOpen = true
        )
    }
}
