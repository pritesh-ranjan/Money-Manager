package com.moneymanager.app.domain

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.moneymanager.app.data.local.AppDatabase
import com.moneymanager.app.data.local.dao.AlertRuleDao
import com.moneymanager.app.data.local.dao.MoneyManagerDao
import com.moneymanager.app.data.local.entity.AccountEntity
import com.moneymanager.app.data.local.entity.AccountType
import com.moneymanager.app.data.local.entity.AccountTypeDefaults
import com.moneymanager.app.data.local.entity.AccountTypeEntity
import com.moneymanager.app.data.local.entity.AlertRuleDefaults
import com.moneymanager.app.data.local.entity.AlertRuleEntity
import com.moneymanager.app.data.local.entity.AlertRuleType
import com.moneymanager.app.data.local.entity.CardNetwork
import com.moneymanager.app.data.local.entity.CategoryEntity
import com.moneymanager.app.data.local.entity.CategoryType
import com.moneymanager.app.data.local.entity.CurrencyEntity
import com.moneymanager.app.data.local.entity.InstitutionEntity
import com.moneymanager.app.data.local.entity.InstitutionKind
import com.moneymanager.app.data.local.entity.RuleComparison
import com.moneymanager.app.data.local.entity.RulePeriod
import com.moneymanager.app.data.local.entity.TagEntity
import com.moneymanager.app.data.local.entity.TransactionEntity
import com.moneymanager.app.data.local.entity.TransactionTagCrossRef
import com.moneymanager.app.data.local.entity.TransactionType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID

data class BackupRestoreResult(
    val success: Boolean,
    val message: String,
    val accountsCount: Int = 0,
    val categoriesCount: Int = 0,
    val transactionsCount: Int = 0
)

object SqliteBackupManager {

    suspend fun exportDatabase(context: Context, destinationUri: Uri): BackupRestoreResult = withContext(Dispatchers.IO) {
        try {
            // Checkpoint WAL so all uncommitted frames are synced into the main db file
            val db = AppDatabase.getDatabase(context)
            db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").close()

            val dbFile = context.getDatabasePath("money_manager.db")
            if (!dbFile.exists()) {
                return@withContext BackupRestoreResult(
                    success = false,
                    message = "Database file not found on device."
                )
            }

            // Create a sanitized staging copy of the database to prevent sensitive credential leakage
            val stagingFile = File(context.cacheDir, "export_staging_${System.currentTimeMillis()}.sqlite")
            try {
                FileInputStream(dbFile).use { input ->
                    FileOutputStream(stagingFile).use { output ->
                        input.copyTo(output)
                    }
                }

                // Sanitize sensitive credentials from the exported backup database
                try {
                    SQLiteDatabase.openDatabase(stagingFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                        db.execSQL("UPDATE OR IGNORE gmail_sync_state SET defaultPdfPasswordEncrypted = NULL")
                    }
                } catch (_: Exception) {}

                context.contentResolver.openOutputStream(destinationUri)?.use { output ->
                    FileInputStream(stagingFile).use { input ->
                        input.copyTo(output)
                    }
                } ?: return@withContext BackupRestoreResult(
                    success = false,
                    message = "Unable to open output stream for destination."
                )
            } finally {
                if (stagingFile.exists()) {
                    stagingFile.delete()
                }
            }

            BackupRestoreResult(
                success = true,
                message = "Database successfully backed up to SQLite file."
            )
        } catch (e: Exception) {
            BackupRestoreResult(
                success = false,
                message = "Backup failed: ${e.localizedMessage ?: e.message}"
            )
        }
    }

    fun isValidSqliteFile(file: File): Boolean {
        if (!file.exists() || file.length() < 16) return false
        val header = ByteArray(16)
        return try {
            FileInputStream(file).use { input ->
                val read = input.read(header)
                if (read < 16) return false
                val expected = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
                header.contentEquals(expected)
            }
        } catch (_: Exception) {
            false
        }
    }

    suspend fun restoreFromSqliteFile(
        context: Context,
        sourceUri: Uri,
        dao: MoneyManagerDao,
        alertRuleDao: AlertRuleDao? = null
    ): BackupRestoreResult = withContext(Dispatchers.IO) {
        val tempFile = File(context.cacheDir, "restore_${System.currentTimeMillis()}.sqlite")
        try {
            val stream = try {
                context.contentResolver.openInputStream(sourceUri)
            } catch (_: Exception) {
                null
            } ?: if (sourceUri.scheme == "file" || sourceUri.scheme == null) {
                val f = File(sourceUri.path ?: "")
                if (f.exists()) {
                    val canonicalPath = f.canonicalPath
                    val internalDbDir = context.getDatabasePath("money_manager.db").parentFile?.canonicalPath
                    val internalPrefsDir = File(context.applicationInfo.dataDir, "shared_prefs").canonicalPath
                    val isProhibited = (internalDbDir != null && canonicalPath.startsWith(internalDbDir)) ||
                            (internalPrefsDir != null && canonicalPath.startsWith(internalPrefsDir))
                    if (isProhibited) null else FileInputStream(f)
                } else null
            } else null

            stream?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return@withContext BackupRestoreResult(
                success = false,
                message = "Unable to read backup file."
            )

            if (!isValidSqliteFile(tempFile)) {
                return@withContext BackupRestoreResult(
                    success = false,
                    message = "Invalid SQLite backup file: missing valid SQLite3 header."
                )
            }

            val sqlite = SQLiteDatabase.openDatabase(tempFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            val result = sqlite.use { db ->
                val tableNames = mutableSetOf<String>()
                db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        tableNames.add(cursor.getString(0))
                    }
                }

                when {
                    tableNames.contains("transactions") -> restoreNativeSchema(db, dao, alertRuleDao)
                    tableNames.contains("INOUTCOME") -> restoreLegacySchema(db, dao, alertRuleDao)
                    else -> BackupRestoreResult(
                        success = false,
                        message = "Unrecognized SQLite file format. No compatible tables found."
                    )
                }
            }
            result
        } catch (e: Exception) {
            BackupRestoreResult(
                success = false,
                message = "Restore failed: ${e.localizedMessage ?: e.message}"
            )
        } finally {
            if (tempFile.exists()) tempFile.delete()
            val wal = File("${tempFile.absolutePath}-wal")
            if (wal.exists()) wal.delete()
            val shm = File("${tempFile.absolutePath}-shm")
            if (shm.exists()) shm.delete()
        }
    }

    // Dynamic column-by-column restore of native Room tables for forward/backward compatibility
    private suspend fun restoreNativeSchema(
        db: SQLiteDatabase,
        dao: MoneyManagerDao,
        alertRuleDao: AlertRuleDao? = null
    ): BackupRestoreResult {
        // 1. Currencies
        val currencies = mutableListOf<CurrencyEntity>()
        if (hasTable(db, "currencies")) {
            db.rawQuery("SELECT * FROM currencies", null).use { c ->
                while (c.moveToNext()) {
                    val uid = c.getStringOrDefault("uid", UUID.randomUUID().toString())
                    val name = c.getStringOrDefault("name", "Currency")
                    val isoCode = c.getStringOrDefault("isoCode", "INR")
                    val symbol = c.getStringOrDefault("symbol", "₹")
                    val rawRate = c.getDoubleOrDefault("rateToBase", 1.0)
                    val rate = if (rawRate > 0.0 && rawRate.isFinite()) rawRate else 1.0
                    val isMain = c.getIntOrDefault("isMainCurrency", 0) == 1
                    val isCustom = c.getIntOrDefault("isCustom", 0) == 1
                    val dec = c.getIntOrDefault("decimalPlaces", 2).coerceIn(0, 4)
                    currencies.add(CurrencyEntity(uid, name, isoCode, symbol, rate, isMain, isCustom, dec))
                }
            }
        }

        if (currencies.isEmpty()) {
            currencies.add(
                CurrencyEntity(
                    uid = "CURRENCY_INR",
                    name = "INR - India (₹)",
                    isoCode = "INR",
                    symbol = "₹",
                    rateToBase = 1.0,
                    isMainCurrency = true
                )
            )
        } else if (currencies.none { it.isMainCurrency }) {
            val firstMain = currencies.firstOrNull { it.isoCode.equals("INR", ignoreCase = true) } ?: currencies.first()
            val idx = currencies.indexOf(firstMain)
            currencies[idx] = firstMain.copy(isMainCurrency = true, rateToBase = 1.0)
        }
        val validCurrencyUids = currencies.map { it.uid }.toSet()
        val fallbackCurrencyUid = currencies.first { it.isMainCurrency }.uid

        // 1b. Account Types
        val accountTypes = mutableListOf<AccountTypeEntity>()
        if (hasTable(db, "account_types")) {
            db.rawQuery("SELECT * FROM account_types", null).use { c ->
                while (c.moveToNext()) {
                    val uid = c.getStringOrDefault("uid", UUID.randomUUID().toString())
                    val name = c.getStringOrDefault("name", "Other")
                    val baseTypeStr = c.getStringOrDefault("baseType", AccountType.OTHER.name)
                    val baseType = try { AccountType.valueOf(baseTypeStr) } catch (_: Exception) { AccountType.OTHER }
                    val isLiability = c.getIntOrDefault("isLiability", if (baseType.isLiability) 1 else 0) == 1
                    val isSystemDefault = c.getIntOrDefault("isSystemDefault", 0) == 1
                    val sortOrder = c.getIntOrDefault("sortOrder", 0)
                    val isDeleted = c.getIntOrDefault("isDeleted", 0) == 1
                    accountTypes.add(
                        AccountTypeEntity(
                            uid = uid,
                            name = name,
                            baseType = baseType,
                            isLiability = isLiability,
                            isSystemDefault = isSystemDefault,
                            sortOrder = sortOrder,
                            isDeleted = isDeleted
                        )
                    )
                }
            }
        }
        if (accountTypes.isEmpty()) {
            accountTypes.addAll(AccountTypeDefaults.defaultEntities())
        }

        // 1c. Institutions (Banks & Platforms)
        val institutions = mutableListOf<InstitutionEntity>()
        if (hasTable(db, "institutions")) {
            db.rawQuery("SELECT * FROM institutions", null).use { c ->
                while (c.moveToNext()) {
                    val uid = c.getStringOrDefault("uid", UUID.randomUUID().toString())
                    val name = c.getStringOrDefault("name", "")
                    val kindStr = c.getStringOrDefault("kind", InstitutionKind.BANK.name)
                    val kind = try { InstitutionKind.valueOf(kindStr) } catch (_: Exception) { InstitutionKind.BANK }
                    val sortOrder = c.getIntOrDefault("sortOrder", 0)
                    val isDeleted = c.getIntOrDefault("isDeleted", 0) == 1
                    if (name.isNotBlank()) {
                        institutions.add(
                            InstitutionEntity(
                                uid = uid,
                                name = name,
                                kind = kind,
                                sortOrder = sortOrder,
                                isDeleted = isDeleted
                            )
                        )
                    }
                }
            }
        }
        val validInstitutionUids = institutions.map { it.uid }.toSet()

        // 2. Accounts
        val accounts = mutableListOf<AccountEntity>()
        if (hasTable(db, "accounts")) {
            db.rawQuery("SELECT * FROM accounts", null).use { c ->
                while (c.moveToNext()) {
                    val uid = c.getStringOrDefault("uid", UUID.randomUUID().toString())
                    val name = c.getStringOrDefault("name", "Account")
                    val typeStr = c.getStringOrDefault("accountType", AccountType.SAVINGS.name)
                    val accountType = try { AccountType.valueOf(typeStr) } catch (_: Exception) { AccountType.SAVINGS }
                    val accountTypeUid = c.getStringOrNull("accountTypeUid")?.takeIf { it.isNotBlank() } ?: accountType.name
                    val rawCurrUid = c.getStringOrDefault("currencyUid", fallbackCurrencyUid)
                    val currencyUid = if (rawCurrUid in validCurrencyUids) rawCurrUid else fallbackCurrencyUid
                    val rawOpenBal = c.getDoubleOrDefault("openingBalance", 0.0)
                    val openBal = if (rawOpenBal.isFinite()) rawOpenBal else 0.0
                    val stmtDay = c.getIntOrNull("statementDay")?.takeIf { it in 1..31 }
                    val dueDay = c.getIntOrNull("paymentDueDay")?.takeIf { it in 1..31 }
                    val limit = c.getDoubleOrNull("creditLimit")?.takeIf { it.isFinite() && it >= 0.0 }
                    val settlementUid = c.getStringOrNull("settlementAccountUid")
                    val linkedUid = c.getStringOrNull("linkedParentAccountUid")
                    val incNw = c.getIntOrDefault("includeInNetWorth", 1) == 1
                    val order = c.getIntOrDefault("sortOrder", 0)
                    val isArchived = c.getIntOrDefault("isArchived", 0) == 1
                    val accountNumber = c.getStringOrNull("accountNumber")?.takeIf { it.isNotBlank() }
                    val rawInstitutionUid = c.getStringOrNull("institutionUid")?.takeIf { it.isNotBlank() }
                    val institutionUid = rawInstitutionUid?.takeIf { it in validInstitutionUids }
                    val cardNetwork = c.getStringOrNull("cardNetwork")?.let { rawNet ->
                        try { CardNetwork.valueOf(rawNet) } catch (_: Exception) { null }
                    }

                    if (accountTypes.none { it.uid == accountTypeUid }) {
                        val fallbackDefault = AccountTypeDefaults.defaultEntities().firstOrNull { it.uid == accountTypeUid }
                        accountTypes.add(
                            fallbackDefault ?: AccountTypeEntity(
                                uid = accountTypeUid,
                                name = accountType.displayName,
                                baseType = accountType,
                                isLiability = accountType.isLiability,
                                isSystemDefault = false,
                                sortOrder = accountTypes.size + 1,
                                isDeleted = false
                            )
                        )
                    }

                    accounts.add(
                        AccountEntity(
                            uid = uid,
                            name = name,
                            accountType = accountType,
                            currencyUid = currencyUid,
                            openingBalance = openBal,
                            statementDay = stmtDay,
                            paymentDueDay = dueDay,
                            creditLimit = limit,
                            settlementAccountUid = settlementUid,
                            linkedParentAccountUid = linkedUid,
                            includeInNetWorth = incNw,
                            sortOrder = order,
                            isArchived = isArchived,
                            accountTypeUid = accountTypeUid,
                            accountNumber = accountNumber,
                            institutionUid = institutionUid,
                            cardNetwork = if (accountType == AccountType.CREDIT_CARD) cardNetwork else null
                        )
                    )
                }
            }
        }

        // 3. Categories
        val categories = mutableListOf<CategoryEntity>()
        if (hasTable(db, "categories")) {
            db.rawQuery("SELECT * FROM categories", null).use { c ->
                while (c.moveToNext()) {
                    val uid = c.getStringOrDefault("uid", UUID.randomUUID().toString())
                    val name = c.getStringOrDefault("name", "Category")
                    val typeStr = c.getStringOrDefault("type", CategoryType.EXPENSE.name)
                    val type = try { CategoryType.valueOf(typeStr) } catch (_: Exception) { CategoryType.EXPENSE }
                    val parentUid = c.getStringOrNull("parentUid")
                    val icon = c.getStringOrDefault("icon", if (parentUid == null) "📁" else "🏷️")
                    val order = c.getIntOrDefault("sortOrder", 0)
                    val isDeleted = c.getIntOrDefault("isDeleted", 0) == 1

                    categories.add(CategoryEntity(uid, name, type, parentUid, icon, order, isDeleted))
                }
            }
        }

        // 4. Tags
        val tags = mutableListOf<TagEntity>()
        if (hasTable(db, "tags")) {
            db.rawQuery("SELECT * FROM tags", null).use { c ->
                while (c.moveToNext()) {
                    val uid = c.getStringOrDefault("uid", UUID.randomUUID().toString())
                    val name = c.getStringOrDefault("name", "")
                    val order = c.getIntOrDefault("sortOrder", 0)
                    if (name.isNotEmpty()) {
                        tags.add(TagEntity(uid, name, order))
                    }
                }
            }
        }

        // 5. Transactions
        val validAccountUids = accounts.map { it.uid }.toSet()
        val transactions = mutableListOf<TransactionEntity>()
        if (hasTable(db, "transactions")) {
            db.rawQuery("SELECT * FROM transactions", null).use { c ->
                while (c.moveToNext()) {
                    val uid = c.getStringOrDefault("uid", UUID.randomUUID().toString())
                    val typeStr = c.getStringOrDefault("type", TransactionType.EXPENSE.name)
                    val type = try { TransactionType.valueOf(typeStr) } catch (_: Exception) { TransactionType.EXPENSE }
                    val rawAccAmt = c.getDoubleOrDefault("accountAmount", 0.0)
                    val accAmt = if (rawAccAmt.isFinite()) rawAccAmt else 0.0
                    val rawBaseAmt = c.getDoubleOrDefault("baseAmount", accAmt)
                    val baseAmt = if (rawBaseAmt.isFinite()) rawBaseAmt else accAmt
                    val rawRate = c.getDoubleOrDefault("exchangeRate", 1.0)
                    val rate = if (rawRate > 0.0 && rawRate.isFinite()) rawRate else 1.0
                    val rawCurrUid = c.getStringOrDefault("currencyUid", fallbackCurrencyUid)
                    val currUid = if (rawCurrUid in validCurrencyUids) rawCurrUid else fallbackCurrencyUid
                    val accUid = c.getStringOrDefault("accountUid", "")
                    val rawToAccUid = c.getStringOrNull("toAccountUid")
                    val toAccUid = if (type == TransactionType.TRANSFER) rawToAccUid?.takeIf { it in validAccountUids } else null
                    val rawToAccAmt = c.getDoubleOrNull("toAccountAmount")?.takeIf { it.isFinite() }
                    val toAccAmt = if (type == TransactionType.TRANSFER) rawToAccAmt else null
                    val rawCatUid = c.getStringOrNull("categoryUid")
                    val catUid = if (type == TransactionType.TRANSFER || type == TransactionType.ADJUSTMENT) null else rawCatUid
                    val note = c.getStringOrDefault("note", "")
                    val desc = c.getStringOrDefault("description", "")
                    val timestamp = c.getLongOrDefault("timestamp", System.currentTimeMillis())
                    val isDeleted = c.getIntOrDefault("isDeleted", 0) == 1

                    if (accUid.isNotEmpty() && accUid in validAccountUids && (type != TransactionType.TRANSFER || (toAccUid != null && toAccUid != accUid))) {
                        transactions.add(
                            TransactionEntity(
                                uid = uid,
                                type = type,
                                accountAmount = accAmt,
                                baseAmount = baseAmt,
                                exchangeRate = rate,
                                currencyUid = currUid,
                                accountUid = accUid,
                                toAccountUid = toAccUid,
                                toAccountAmount = toAccAmt,
                                categoryUid = catUid,
                                note = note,
                                description = desc,
                                timestamp = timestamp,
                                isDeleted = isDeleted
                            )
                        )
                    }
                }
            }
        }

        // 6. Transaction Tags CrossRef
        val validTxUids = transactions.map { it.uid }.toSet()
        val validTagUids = tags.map { it.uid }.toSet()
        val crossRefs = mutableListOf<TransactionTagCrossRef>()
        if (hasTable(db, "transaction_tags")) {
            db.rawQuery("SELECT * FROM transaction_tags", null).use { c ->
                while (c.moveToNext()) {
                    val txUid = c.getStringOrNull("transactionUid")
                    val tagUid = c.getStringOrNull("tagUid")
                    if (!txUid.isNullOrEmpty() && !tagUid.isNullOrEmpty() &&
                        txUid in validTxUids && tagUid in validTagUids
                    ) {
                        crossRefs.add(TransactionTagCrossRef(txUid, tagUid))
                    }
                }
            }
        }

        // Single atomic Room transaction to prevent partial restore data loss
        dao.replaceAllBackupData(
            currencies = currencies,
            categories = categories,
            accounts = accounts,
            transactions = transactions,
            tags = tags,
            tagCrossRefs = crossRefs,
            accountTypes = accountTypes,
            institutions = institutions
        )

        if (alertRuleDao != null) {
            val validCategoryUids = categories.map { it.uid }.toSet()
            val restoredRules = mutableListOf<AlertRuleEntity>()
            if (hasTable(db, "alert_rules")) {
                db.rawQuery("SELECT * FROM alert_rules", null).use { c ->
                    while (c.moveToNext()) {
                        val uid = c.getStringOrDefault("uid", UUID.randomUUID().toString())
                        val name = c.getStringOrDefault("name", "")
                        val typeStr = c.getStringOrNull("type") ?: continue
                        val type = try { AlertRuleType.valueOf(typeStr) } catch (_: Exception) { continue }
                        val isEnabled = c.getIntOrDefault("isEnabled", 1) == 1
                        val isSystemDefault = c.getIntOrDefault("isSystemDefault", 0) == 1
                        val accountUid = c.getStringOrNull("accountUid")?.takeIf { it.isNotBlank() }
                        val comparison = c.getStringOrNull("comparison")?.let { rawComp ->
                            try { RuleComparison.valueOf(rawComp) } catch (_: Exception) { null }
                        }
                        val threshold = c.getDoubleOrNull("thresholdAmount")?.takeIf { it.isFinite() }
                        val matchText = c.getStringOrNull("matchText")?.takeIf { it.isNotBlank() }
                        val categoryUid = c.getStringOrNull("categoryUid")?.takeIf { it.isNotBlank() }
                        val period = c.getStringOrNull("period")?.let { rawPeriod ->
                            try { RulePeriod.valueOf(rawPeriod) } catch (_: Exception) { null }
                        }
                        val lastTriggeredKey = c.getStringOrNull("lastTriggeredKey")
                        val lastTriggeredAtIdx = c.getColumnIndex("lastTriggeredAt")
                        val lastTriggeredAt = if (lastTriggeredAtIdx >= 0 && !c.isNull(lastTriggeredAtIdx)) c.getLong(lastTriggeredAtIdx) else null
                        val createdAt = c.getLongOrDefault("createdAt", System.currentTimeMillis())

                        if (type == AlertRuleType.ACCOUNT_BALANCE && (accountUid == null || accountUid !in validAccountUids)) continue
                        if (type == AlertRuleType.CATEGORY_SPEND && (categoryUid == null || categoryUid !in validCategoryUids)) continue

                        restoredRules.add(
                            AlertRuleEntity(
                                uid = uid,
                                name = name,
                                type = type,
                                isEnabled = isEnabled,
                                isSystemDefault = isSystemDefault,
                                accountUid = accountUid,
                                comparison = comparison,
                                thresholdAmount = threshold,
                                matchText = matchText,
                                categoryUid = categoryUid,
                                period = period,
                                lastTriggeredKey = lastTriggeredKey,
                                lastTriggeredAt = lastTriggeredAt,
                                createdAt = createdAt
                            )
                        )
                    }
                }
            }
            alertRuleDao.clearAllRules()
            if (restoredRules.isNotEmpty()) {
                alertRuleDao.insertRules(restoredRules)
            }
            alertRuleDao.insertRulesIfMissing(AlertRuleDefaults.defaultEntities())
        }

        return BackupRestoreResult(
            success = true,
            message = "Restored ${transactions.size} transactions, ${accounts.size} accounts, and ${categories.size} categories.",
            accountsCount = accounts.size,
            categoriesCount = categories.size,
            transactionsCount = transactions.size
        )
    }

    // Seamless fallback for older SQLite backups
    private suspend fun restoreLegacySchema(
        db: SQLiteDatabase,
        dao: MoneyManagerDao,
        alertRuleDao: AlertRuleDao? = null
    ): BackupRestoreResult {
        // Currencies
        val currencies = mutableListOf<CurrencyEntity>()
        if (hasTable(db, "CURRENCY")) {
            db.rawQuery("SELECT uid, NAME, ISO, RATE, SYMBOL, IS_MAIN_CURRENCY, DECIMAL_POINT FROM CURRENCY", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val uid = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: "Currency"
                    val iso = cursor.getString(2) ?: ""
                    val rate = cursor.getDouble(3).takeIf { it > 0 } ?: 1.0
                    val symbol = cursor.getString(4) ?: (if (iso.isNotEmpty()) iso else "¤")
                    val isMain = cursor.getInt(5) == 1
                    val dec = cursor.getInt(6).coerceIn(0, 4)

                    currencies.add(
                        CurrencyEntity(
                            uid = uid,
                            name = name,
                            isoCode = if (iso.isNotEmpty()) iso else name.take(6),
                            symbol = symbol,
                            rateToBase = rate,
                            isMainCurrency = isMain,
                            isCustom = iso.isEmpty(),
                            decimalPlaces = dec
                        )
                    )
                }
            }
        }

        if (currencies.isEmpty()) {
            currencies.add(
                CurrencyEntity(
                    uid = "CURRENCY_INR",
                    name = "INR - India (₹)",
                    isoCode = "INR",
                    symbol = "₹",
                    rateToBase = 1.0,
                    isMainCurrency = true
                )
            )
        } else if (currencies.none { it.isMainCurrency }) {
            val inrOrFirst = currencies.firstOrNull { it.isoCode.equals("INR", ignoreCase = true) } ?: currencies.first()
            val updated = inrOrFirst.copy(isMainCurrency = true, rateToBase = 1.0)
            currencies.remove(inrOrFirst)
            currencies.add(0, updated)
        }

        val mainCurrencyUid = currencies.firstOrNull { it.isMainCurrency }?.uid ?: currencies.firstOrNull()?.uid ?: "CURRENCY_INR"

        // Asset Groups
        val groupTypeMap = mutableMapOf<String, Int>()
        val groupNameMap = mutableMapOf<String, String>()
        if (hasTable(db, "ASSETGROUP")) {
            db.rawQuery("SELECT uid, ACC_GROUP_NAME, TYPE FROM ASSETGROUP", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val gUid = cursor.getString(0) ?: continue
                    groupNameMap[gUid] = cursor.getString(1) ?: ""
                    groupTypeMap[gUid] = cursor.getInt(2)
                }
            }
        }

        // Accounts
        val accounts = mutableListOf<AccountEntity>()
        if (hasTable(db, "ASSETS")) {
            db.rawQuery("SELECT * FROM ASSETS WHERE A_UTIME IS NOT NULL", null).use { cursor ->
                val uidIdx = cursor.getColumnIndex("uid")
                val nameIdx = cursor.getColumnIndex("NIC_NAME")
                val groupUidIdx = cursor.getColumnIndex("groupUid")
                val currUidIdx = cursor.getColumnIndex("currencyUid")
                val cardDayFinIdx = cursor.getColumnIndex("CARD_DAY_FIN")
                val cardDayPayIdx = cursor.getColumnIndex("CARD_DAY_PAY")
                val cardAssetUidIdx = cursor.getColumnIndex("cardAssetUid")
                val orderIdx = cursor.getColumnIndex("ORDERSEQ")
                val zdataIdx = cursor.getColumnIndex("ZDATA")

                while (cursor.moveToNext()) {
                    val uid = (if (uidIdx >= 0) cursor.getString(uidIdx) else null) ?: continue
                    val name = (if (nameIdx >= 0) cursor.getString(nameIdx) else null) ?: "Account"
                    val groupUid = (if (groupUidIdx >= 0) cursor.getString(groupUidIdx) else null) ?: ""
                    val currUid = (if (currUidIdx >= 0) cursor.getString(currUidIdx) else null) ?: mainCurrencyUid
                    val cardDayFin = if (cardDayFinIdx >= 0) cursor.getString(cardDayFinIdx)?.toIntOrNull() else null
                    val cardDayPay = if (cardDayPayIdx >= 0) cursor.getString(cardDayPayIdx)?.toIntOrNull() else null
                    val cardAssetUid = if (cardAssetUidIdx >= 0) cursor.getString(cardAssetUidIdx) else null
                    val order = if (orderIdx >= 0) cursor.getInt(orderIdx) else 0

                    val zdataVal = if (zdataIdx >= 0 && !cursor.isNull(zdataIdx)) cursor.getString(zdataIdx)?.trim() else null
                    val isHiddenOrClosed = zdataVal == "1"

                    val groupType = groupTypeMap[groupUid] ?: 0
                    val groupName = groupNameMap[groupUid] ?: ""

                    val accountType = when {
                        name.contains("Equity", ignoreCase = true) || name.contains("Stock", ignoreCase = true) -> AccountType.EQUITY
                        name.contains("Mutual Fund", ignoreCase = true) -> AccountType.MUTUAL_FUNDS
                        groupType == 2 || groupName.equals("Card", ignoreCase = true) -> AccountType.CREDIT_CARD
                        groupType == 3 || groupName.contains("UPI", ignoreCase = true) -> AccountType.UPI_DEBIT
                        groupType == 4 -> AccountType.SAVINGS
                        groupType == 8 -> AccountType.INVESTMENT
                        groupType == 1 -> AccountType.SAVINGS
                        groupType == 11 -> AccountType.CASH
                        groupType == 5 -> AccountType.LOAN
                        else -> AccountType.WALLET
                    }

                    accounts.add(
                        AccountEntity(
                            uid = uid,
                            name = name,
                            accountType = accountType,
                            currencyUid = if (currencies.any { it.uid == currUid }) currUid else mainCurrencyUid,
                            openingBalance = 0.0,
                            statementDay = if (accountType == AccountType.CREDIT_CARD) cardDayFin else null,
                            paymentDueDay = if (accountType == AccountType.CREDIT_CARD) cardDayPay else null,
                            settlementAccountUid = if (accountType == AccountType.CREDIT_CARD) cardAssetUid else null,
                            linkedParentAccountUid = if (accountType != AccountType.CREDIT_CARD) cardAssetUid else null,
                            includeInNetWorth = !isHiddenOrClosed,
                            isArchived = isHiddenOrClosed,
                            sortOrder = order,
                            accountTypeUid = accountType.name
                        )
                    )
                }
            }
        }

        // Categories
        val categories = mutableListOf<CategoryEntity>()
        if (hasTable(db, "ZCATEGORY")) {
            db.rawQuery("SELECT uid, NAME, TYPE, pUid, ORDERSEQ FROM ZCATEGORY WHERE C_IS_DEL IS NULL OR C_IS_DEL = 0", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val uid = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: "Category"
                    val typeInt = cursor.getInt(2)
                    val pUid = cursor.getString(3)
                    val order = cursor.getInt(4)

                    val parentUid = if (pUid == null || pUid == "0" || pUid.isEmpty()) null else pUid
                    val catType = if (typeInt == 0) CategoryType.INCOME else CategoryType.EXPENSE

                    categories.add(
                        CategoryEntity(
                            uid = uid,
                            name = name,
                            type = catType,
                            parentUid = parentUid,
                            icon = if (parentUid == null) "📁" else "🏷️",
                            sortOrder = order
                        )
                    )
                }
            }
        }

        // Tags
        val tags = mutableListOf<TagEntity>()
        if (hasTable(db, "TAG")) {
            db.rawQuery("SELECT uid, name, orderSeq FROM TAG WHERE isDel IS NULL OR isDel = 0", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val uid = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val order = cursor.getInt(2)
                    tags.add(TagEntity(uid = uid, name = name, sortOrder = order))
                }
            }
        }

        // Transactions
        val validAccountUids = accounts.map { it.uid }.toSet()
        val transactions = mutableListOf<TransactionEntity>()
        val processedTransferLinks = mutableSetOf<String>()

        if (hasTable(db, "INOUTCOME")) {
            db.rawQuery("""
                SELECT uid, DO_TYPE, assetUid, toAssetUid, txUidTrans, ZMONEY, AMOUNT_ACCOUNT, 
                       currencyUid, ctgUid, ZCONTENT, ZDATA, ZDATE 
                FROM INOUTCOME 
                WHERE IS_DEL IS NULL OR IS_DEL = 0
            """, null).use { cursor ->
                while (cursor.moveToNext()) {
                    val uid = cursor.getString(0) ?: continue
                    val doType = cursor.getString(1) ?: "1"
                    val assetUid = cursor.getString(2) ?: continue
                    val toAssetUid = cursor.getString(3)
                    val txUidTrans = cursor.getString(4)
                    val zmoney = cursor.getString(5)?.toDoubleOrNull() ?: 0.0
                    val amountAccount = cursor.getString(6)?.toDoubleOrNull() ?: zmoney
                    val currUid = cursor.getString(7) ?: mainCurrencyUid
                    val ctgUid = cursor.getString(8)
                    val note = cursor.getString(9) ?: ""
                    val description = cursor.getString(10) ?: ""
                    val zdate = cursor.getString(11)?.toLongOrNull() ?: System.currentTimeMillis()

                    val targetCurrUid = if (currencies.any { it.uid == currUid }) currUid else mainCurrencyUid

                    when (doType) {
                        "3", "4" -> {
                            val linkKey = if (!txUidTrans.isNullOrEmpty()) txUidTrans else "$assetUid-$toAssetUid-$zdate"
                            if (processedTransferLinks.contains(linkKey)) continue
                            processedTransferLinks.add(linkKey)

                            val fromUid = if (doType == "3") assetUid else (toAssetUid ?: assetUid)
                            val toUid = if (doType == "3") (toAssetUid ?: assetUid) else assetUid
                            if (fromUid !in validAccountUids || toUid !in validAccountUids || fromUid == toUid) continue

                            transactions.add(
                                TransactionEntity(
                                    uid = uid,
                                    type = TransactionType.TRANSFER,
                                    accountAmount = amountAccount,
                                    baseAmount = zmoney,
                                    exchangeRate = if (amountAccount > 0) zmoney / amountAccount else 1.0,
                                    currencyUid = targetCurrUid,
                                    accountUid = fromUid,
                                    toAccountUid = toUid,
                                    toAccountAmount = amountAccount,
                                    categoryUid = null,
                                    note = note,
                                    description = description,
                                    timestamp = zdate
                                )
                            )
                        }
                        "0" -> {
                            if (assetUid !in validAccountUids) continue
                            transactions.add(
                                TransactionEntity(
                                    uid = uid,
                                    type = TransactionType.INCOME,
                                    accountAmount = amountAccount,
                                    baseAmount = zmoney,
                                    exchangeRate = if (amountAccount > 0) zmoney / amountAccount else 1.0,
                                    currencyUid = targetCurrUid,
                                    accountUid = assetUid,
                                    categoryUid = ctgUid,
                                    note = note,
                                    description = description,
                                    timestamp = zdate
                                )
                            )
                        }
                        "7", "8" -> {
                            if (assetUid !in validAccountUids) continue
                            val diff = if (doType == "8") -amountAccount else amountAccount
                            val baseDiff = if (doType == "8") -zmoney else zmoney
                            transactions.add(
                                TransactionEntity(
                                    uid = uid,
                                    type = TransactionType.ADJUSTMENT,
                                    accountAmount = diff,
                                    baseAmount = baseDiff,
                                    exchangeRate = 1.0,
                                    currencyUid = targetCurrUid,
                                    accountUid = assetUid,
                                    categoryUid = null,
                                    note = if (note.isEmpty()) "Balance Adjustment" else note,
                                    description = description,
                                    timestamp = zdate
                                )
                            )
                        }
                        else -> {
                            if (assetUid !in validAccountUids) continue
                            transactions.add(
                                TransactionEntity(
                                    uid = uid,
                                    type = TransactionType.EXPENSE,
                                    accountAmount = amountAccount,
                                    baseAmount = zmoney,
                                    exchangeRate = if (amountAccount > 0) zmoney / amountAccount else 1.0,
                                    currencyUid = targetCurrUid,
                                    accountUid = assetUid,
                                    categoryUid = ctgUid,
                                    note = note,
                                    description = description,
                                    timestamp = zdate
                                )
                            )
                        }
                    }
                }
            }
        }

        // Tag CrossRefs
        val crossRefs = mutableListOf<TransactionTagCrossRef>()
        val existingTxUids = transactions.map { it.uid }.toSet()
        val existingTagUids = tags.map { it.uid }.toSet()

        if (hasTable(db, "TX_TAG")) {
            db.rawQuery("SELECT txUid, tagUid FROM TX_TAG WHERE isDel IS NULL OR isDel = 0", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val txUid = cursor.getString(0) ?: continue
                    val tagUid = cursor.getString(1) ?: continue
                    if (existingTxUids.contains(txUid) && existingTagUids.contains(tagUid)) {
                        crossRefs.add(TransactionTagCrossRef(txUid, tagUid))
                    }
                }
            }
        }

        // Single atomic Room transaction to prevent partial restore data loss
        dao.replaceAllBackupData(
            currencies = currencies,
            categories = categories,
            accounts = accounts,
            transactions = transactions,
            tags = tags,
            tagCrossRefs = crossRefs,
            accountTypes = AccountTypeDefaults.defaultEntities()
        )

        if (alertRuleDao != null) {
            alertRuleDao.clearAllRules()
            alertRuleDao.insertRulesIfMissing(AlertRuleDefaults.defaultEntities())
        }

        return BackupRestoreResult(
            success = true,
            message = "Restored ${transactions.size} transactions, ${accounts.size} accounts, and ${categories.size} categories.",
            accountsCount = accounts.size,
            categoriesCount = categories.size,
            transactionsCount = transactions.size
        )
    }

    private fun hasTable(db: SQLiteDatabase, tableName: String): Boolean {
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name = ?", arrayOf(tableName)).use {
            return it.moveToFirst()
        }
    }

    private fun hasColumn(db: SQLiteDatabase, tableName: String, columnName: String): Boolean {
        return try {
            db.rawQuery("SELECT * FROM `$tableName` LIMIT 0", null).use { cursor ->
                cursor.getColumnIndex(columnName) >= 0
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun Cursor.getStringOrDefault(col: String, default: String): String {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getString(idx) else default
    }

    private fun Cursor.getStringOrNull(col: String): String? {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getString(idx) else null
    }

    private fun Cursor.getIntOrDefault(col: String, default: Int): Int {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getInt(idx) else default
    }

    private fun Cursor.getIntOrNull(col: String): Int? {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getInt(idx) else null
    }

    private fun Cursor.getLongOrDefault(col: String, default: Long): Long {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getLong(idx) else default
    }

    private fun Cursor.getDoubleOrDefault(col: String, default: Double): Double {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getDouble(idx) else default
    }

    private fun Cursor.getDoubleOrNull(col: String): Double? {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getDouble(idx) else null
    }
}
