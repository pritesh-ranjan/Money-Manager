package com.moneymanager.app.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moneymanager.app.data.local.entity.AccountWithCurrency
import com.moneymanager.app.data.local.entity.AlertRuleEntity
import com.moneymanager.app.data.local.entity.AlertRuleType
import com.moneymanager.app.data.local.entity.CategoryEntity
import com.moneymanager.app.data.local.entity.CategoryWithSubcategories
import com.moneymanager.app.data.local.entity.RuleComparison
import com.moneymanager.app.data.local.entity.RulePeriod
import com.moneymanager.app.domain.rules.RuleEvaluationEngine
import com.moneymanager.app.notifications.QuickAddNotificationManager
import com.moneymanager.app.ui.components.*
import com.moneymanager.app.ui.main.MainViewModel
import com.moneymanager.app.ui.theme.OneUiTheme
import java.util.Locale
import java.util.UUID

@Composable
fun RulesScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val alertRules by viewModel.alertRules.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val expenseCategories by viewModel.expenseCategories.collectAsState()
    val categoriesMap by viewModel.categoriesMap.collectAsState()
    val allCurrencies by viewModel.allCurrencies.collectAsState()

    val mainCurrencySymbol = remember(allCurrencies) {
        allCurrencies.firstOrNull { it.isMainCurrency }?.symbol ?: "₹"
    }
    val accountsMap = remember(accounts) {
        accounts.associateBy { it.account.uid }
    }

    val defaultRules = remember(alertRules) { alertRules.filter { it.isSystemDefault } }
    val customRules = remember(alertRules) { alertRules.filter { !it.isSystemDefault } }

    var hasNotificationPermission by remember {
        mutableStateOf(QuickAddNotificationManager.hasNotificationPermission(context))
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPermission = granted || QuickAddNotificationManager.hasNotificationPermission(context)
    }

    var showRuleDialog by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<AlertRuleEntity?>(null) }
    var ruleToDelete by remember { mutableStateOf<AlertRuleEntity?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OneUiTheme.colors.background)
            .statusBarsPadding()
    ) {
        OneUiSubScreenTopBar(
            title = "Rules",
            onBack = onBack,
            actions = {
                IconButton(
                    onClick = {
                        editingRule = null
                        showRuleDialog = true
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Add Rule",
                        tint = OneUiTheme.colors.textPrimary
                    )
                }
            }
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!hasNotificationPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                item(key = "notif_permission_banner") {
                    OneUiCard(
                        containerColor = OneUiTheme.colors.bannerSurface,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OneUiIconBadge(
                                icon = Icons.Default.NotificationsActive,
                                backgroundColor = OneUiTheme.colors.badgeOrange
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Enable notifications",
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        color = OneUiTheme.colors.textPrimary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                )
                                Text(
                                    text = "Allow notifications so triggered rules can alert you.",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = OneUiTheme.colors.textSecondary
                                    )
                                )
                            }
                            OneUiPillButton(
                                text = "Allow",
                                onClick = {
                                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                },
                                containerColor = OneUiTheme.colors.primaryAccent,
                                contentColor = Color.White
                            )
                        }
                    }
                }
            }

            if (defaultRules.isNotEmpty()) {
                item(key = "header_default_rules") {
                    OneUiSectionHeader(text = "Default global rules")
                }

                item(key = "card_default_rules") {
                    OneUiCard(
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 4.dp)
                    ) {
                        defaultRules.forEachIndexed { index, rule ->
                            val description = RuleEvaluationEngine.describeRule(
                                rule = rule,
                                accountsMap = accountsMap,
                                categoriesMap = categoriesMap,
                                mainCurrencySymbol = mainCurrencySymbol
                            )
                            OneUiListRow(
                                title = rule.name.ifBlank { defaultRuleTitle(rule, accountsMap, categoriesMap) },
                                subtitle = description,
                                subtitleColor = OneUiTheme.colors.textSecondary,
                                trailingContent = {
                                    OneUiSwitch(
                                        checked = rule.isEnabled,
                                        onCheckedChange = { enabled ->
                                            viewModel.toggleAlertRule(rule, enabled)
                                        },
                                        showVerticalDivider = true
                                    )
                                }
                            )
                            if (index < defaultRules.lastIndex) {
                                OneUiInsetDivider()
                            }
                        }
                    }
                }
            }

            item(key = "header_custom_rules") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OneUiSectionHeader(text = "Custom rules")
                    OneUiTextActionLink(
                        text = "+ Add rule",
                        onClick = {
                            editingRule = null
                            showRuleDialog = true
                        }
                    )
                }
            }

            if (customRules.isEmpty()) {
                item(key = "empty_custom_rules") {
                    OneUiCard(
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "No custom rules yet",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    color = OneUiTheme.colors.textPrimary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Get notified when an account balance crosses a threshold, a transaction matches text, or category spending exceeds a limit.",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = OneUiTheme.colors.textSecondary
                                )
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            OneUiPillButton(
                                text = "Create rule",
                                onClick = {
                                    editingRule = null
                                    showRuleDialog = true
                                },
                                leadingIcon = Icons.Default.Add,
                                containerColor = OneUiTheme.colors.primaryAccent,
                                contentColor = Color.White
                            )
                        }
                    }
                }
            } else {
                item(key = "card_custom_rules") {
                    OneUiCard(
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 4.dp)
                    ) {
                        customRules.forEachIndexed { index, rule ->
                            val title = rule.name.ifBlank {
                                defaultRuleTitle(rule, accountsMap, categoriesMap)
                            }
                            val subtitle = RuleEvaluationEngine.describeRule(
                                rule = rule,
                                accountsMap = accountsMap,
                                categoriesMap = categoriesMap,
                                mainCurrencySymbol = mainCurrencySymbol
                            )
                            OneUiListRow(
                                title = title,
                                subtitle = subtitle,
                                subtitleColor = if (rule.isEnabled) OneUiTheme.colors.primaryAccent else OneUiTheme.colors.textMuted,
                                onClick = {
                                    editingRule = rule
                                    showRuleDialog = true
                                },
                                trailingContent = {
                                    OneUiSwitch(
                                        checked = rule.isEnabled,
                                        onCheckedChange = { enabled ->
                                            viewModel.toggleAlertRule(rule, enabled)
                                        },
                                        showVerticalDivider = true
                                    )
                                }
                            )
                            if (index < customRules.lastIndex) {
                                OneUiInsetDivider()
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRuleDialog) {
        AddEditRuleDialog(
            existingRule = editingRule,
            accounts = accounts,
            expenseCategories = expenseCategories,
            categoriesMap = categoriesMap,
            mainCurrencySymbol = mainCurrencySymbol,
            onDismiss = {
                showRuleDialog = false
                editingRule = null
            },
            onSave = { savedRule ->
                viewModel.saveAlertRule(savedRule)
                showRuleDialog = false
                editingRule = null
            },
            onRequestDelete = editingRule?.let { target ->
                {
                    showRuleDialog = false
                    editingRule = null
                    ruleToDelete = target
                }
            }
        )
    }

    if (ruleToDelete != null) {
        val target = ruleToDelete!!
        OneUiBottomDialog(
            onDismissRequest = { ruleToDelete = null },
            title = "Delete rule",
            confirmButtonText = "Delete",
            confirmButtonColor = OneUiTheme.colors.expense,
            onConfirm = {
                viewModel.deleteAlertRule(target)
                ruleToDelete = null
            }
        ) {
            Text(
                text = "Delete \"${target.name.ifBlank { defaultRuleTitle(target, accountsMap, categoriesMap) }}\"? You will no longer receive notifications for this rule.",
                color = OneUiTheme.colors.textSecondary
            )
        }
    }
}

private fun defaultRuleTitle(
    rule: AlertRuleEntity,
    accountsMap: Map<String, AccountWithCurrency>,
    categoriesMap: Map<String, CategoryEntity>
): String {
    return when (rule.type) {
        AlertRuleType.ACCOUNT_BALANCE -> {
            val accName = rule.accountUid?.let { accountsMap[it]?.account?.name } ?: "Account"
            "$accName balance"
        }
        AlertRuleType.TRANSACTION_TEXT -> {
            val txt = rule.matchText?.trim().orEmpty()
            "Text: \"$txt\""
        }
        AlertRuleType.CATEGORY_SPEND -> {
            val catName = rule.categoryUid?.let { categoriesMap[it]?.name } ?: "Category"
            "${(rule.period ?: RulePeriod.MONTHLY).label} $catName limit"
        }
        AlertRuleType.CREDIT_CARD_UTILIZATION -> "Credit card limit"
        AlertRuleType.ACCOUNT_LOW_OR_OVERDRAFT -> "Zero balance or overspend"
    }
}

private enum class CustomRuleTab(val type: AlertRuleType, val label: String) {
    BALANCE(AlertRuleType.ACCOUNT_BALANCE, "Balance"),
    TEXT(AlertRuleType.TRANSACTION_TEXT, "Text"),
    SPEND(AlertRuleType.CATEGORY_SPEND, "Spend")
}

@Composable
private fun AddEditRuleDialog(
    existingRule: AlertRuleEntity?,
    accounts: List<AccountWithCurrency>,
    expenseCategories: List<CategoryWithSubcategories>,
    categoriesMap: Map<String, CategoryEntity>,
    mainCurrencySymbol: String,
    onDismiss: () -> Unit,
    onSave: (AlertRuleEntity) -> Unit,
    onRequestDelete: (() -> Unit)?
) {
    val initialTab = when (existingRule?.type) {
        AlertRuleType.TRANSACTION_TEXT -> CustomRuleTab.TEXT
        AlertRuleType.CATEGORY_SPEND -> CustomRuleTab.SPEND
        else -> CustomRuleTab.BALANCE
    }

    var selectedTab by remember(existingRule?.uid) { mutableStateOf(initialTab) }
    var ruleName by remember(existingRule?.uid) { mutableStateOf(existingRule?.name ?: "") }

    // Balance fields
    var selectedAccountUid by remember(existingRule?.uid) {
        mutableStateOf(existingRule?.accountUid ?: accounts.firstOrNull()?.account?.uid.orEmpty())
    }
    var balanceComparison by remember(existingRule?.uid) {
        mutableStateOf(
            if (existingRule?.comparison == RuleComparison.ABOVE) RuleComparison.ABOVE else RuleComparison.BELOW
        )
    }

    // Text fields
    var matchText by remember(existingRule?.uid) {
        mutableStateOf(existingRule?.matchText ?: "")
    }

    // Category spend fields
    var selectedCategoryUid by remember(existingRule?.uid) {
        mutableStateOf(
            existingRule?.categoryUid ?: expenseCategories.firstOrNull()?.category?.uid.orEmpty()
        )
    }
    var spendPeriod by remember(existingRule?.uid) {
        mutableStateOf(existingRule?.period ?: RulePeriod.MONTHLY)
    }

    var thresholdStr by remember(existingRule?.uid) {
        mutableStateOf(
            existingRule?.thresholdAmount?.let { amt ->
                if (amt % 1.0 == 0.0) amt.toLong().toString() else String.format(Locale.US, "%.2f", amt)
            } ?: ""
        )
    }

    var validationError by remember { mutableStateOf<String?>(null) }
    var showAccountPicker by remember { mutableStateOf(false) }
    var showCategoryPicker by remember { mutableStateOf(false) }

    val selectedAccount = accounts.firstOrNull { it.account.uid == selectedAccountUid }
    val selectedCategory = categoriesMap[selectedCategoryUid]
    val selectedCategoryParent = selectedCategory?.parentUid?.let { categoriesMap[it] }
    val selectedCategoryLabel = when {
        selectedCategoryParent != null -> "${selectedCategoryParent.name} / ${selectedCategory.name}"
        selectedCategory != null -> selectedCategory.name
        else -> "Select category"
    }

    val tfColors = TextFieldDefaults.colors(
        focusedTextColor = OneUiTheme.colors.textPrimary,
        unfocusedTextColor = OneUiTheme.colors.textPrimary,
        focusedContainerColor = OneUiTheme.colors.surfaceElevated,
        unfocusedContainerColor = OneUiTheme.colors.surfaceElevated,
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent
    )

    OneUiBottomDialog(
        onDismissRequest = onDismiss,
        title = if (existingRule == null) "New rule" else "Edit rule",
        confirmButtonText = "Save",
        onConfirm = {
            val threshold = thresholdStr.trim().toDoubleOrNull()
            val candidate = when (selectedTab) {
                CustomRuleTab.BALANCE -> AlertRuleEntity(
                    uid = existingRule?.uid ?: UUID.randomUUID().toString(),
                    name = ruleName.trim(),
                    type = AlertRuleType.ACCOUNT_BALANCE,
                    isEnabled = existingRule?.isEnabled ?: true,
                    accountUid = selectedAccountUid.takeIf { it.isNotBlank() },
                    comparison = balanceComparison,
                    thresholdAmount = threshold,
                    createdAt = existingRule?.createdAt ?: System.currentTimeMillis()
                )
                CustomRuleTab.TEXT -> AlertRuleEntity(
                    uid = existingRule?.uid ?: UUID.randomUUID().toString(),
                    name = ruleName.trim(),
                    type = AlertRuleType.TRANSACTION_TEXT,
                    isEnabled = existingRule?.isEnabled ?: true,
                    matchText = matchText.trim(),
                    createdAt = existingRule?.createdAt ?: System.currentTimeMillis()
                )
                CustomRuleTab.SPEND -> AlertRuleEntity(
                    uid = existingRule?.uid ?: UUID.randomUUID().toString(),
                    name = ruleName.trim(),
                    type = AlertRuleType.CATEGORY_SPEND,
                    isEnabled = existingRule?.isEnabled ?: true,
                    categoryUid = selectedCategoryUid.takeIf { it.isNotBlank() },
                    period = spendPeriod,
                    thresholdAmount = threshold,
                    createdAt = existingRule?.createdAt ?: System.currentTimeMillis()
                )
            }

            try {
                RuleEvaluationEngine.validateRule(candidate)
                onSave(candidate)
            } catch (e: IllegalArgumentException) {
                validationError = e.message ?: "Please complete all required fields"
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (validationError != null) {
                Text(
                    text = validationError!!,
                    color = OneUiTheme.colors.expense,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                )
            }

            OneUiPillSegmentedControl(
                items = CustomRuleTab.entries,
                selectedItem = selectedTab,
                onItemSelected = {
                    selectedTab = it
                    validationError = null
                },
                labelProvider = { it.label }
            )

            when (selectedTab) {
                CustomRuleTab.BALANCE -> {
                    PickerSelectorRow(
                        label = "Account",
                        value = selectedAccount?.account?.name ?: "Select account",
                        isPlaceholder = selectedAccount == null,
                        onClick = { showAccountPicker = true }
                    )

                    OneUiPillSegmentedControl(
                        items = listOf(RuleComparison.BELOW, RuleComparison.ABOVE),
                        selectedItem = balanceComparison,
                        onItemSelected = {
                            balanceComparison = it
                            validationError = null
                        },
                        labelProvider = { if (it == RuleComparison.BELOW) "Goes below" else "Goes above" }
                    )

                    val accSymbol = selectedAccount?.currency?.symbol ?: mainCurrencySymbol
                    TextField(
                        value = thresholdStr,
                        onValueChange = {
                            thresholdStr = it
                            validationError = null
                        },
                        label = { Text("Threshold amount ($accSymbol)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                        colors = tfColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                CustomRuleTab.TEXT -> {
                    TextField(
                        value = matchText,
                        onValueChange = {
                            matchText = it
                            validationError = null
                        },
                        label = { Text("Text in note or memo") },
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                        colors = tfColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "Notifies whenever a saved transaction's Note or Memo contains this text (case-insensitive).",
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = OneUiTheme.colors.textSecondary,
                            fontSize = 12.sp
                        ),
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }

                CustomRuleTab.SPEND -> {
                    PickerSelectorRow(
                        label = "Category",
                        value = selectedCategoryLabel,
                        isPlaceholder = selectedCategory == null,
                        onClick = { showCategoryPicker = true }
                    )

                    OneUiPillSegmentedControl(
                        items = listOf(RulePeriod.MONTHLY, RulePeriod.ANNUAL),
                        selectedItem = spendPeriod,
                        onItemSelected = {
                            spendPeriod = it
                            validationError = null
                        },
                        labelProvider = { it.label }
                    )

                    TextField(
                        value = thresholdStr,
                        onValueChange = {
                            thresholdStr = it
                            validationError = null
                        },
                        label = { Text("Spend limit ($mainCurrencySymbol)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                        colors = tfColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Text(
                        text = "Selecting a parent category includes all of its subcategories.",
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = OneUiTheme.colors.textSecondary,
                            fontSize = 12.sp
                        ),
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }

            TextField(
                value = ruleName,
                onValueChange = { ruleName = it },
                label = { Text("Rule name (optional)") },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                colors = tfColors,
                modifier = Modifier.fillMaxWidth()
            )

            if (onRequestDelete != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    OneUiPillButton(
                        text = "Delete rule",
                        onClick = onRequestDelete,
                        leadingIcon = Icons.Default.Delete,
                        containerColor = OneUiTheme.colors.expenseContainer,
                        contentColor = OneUiTheme.colors.expense
                    )
                }
            }
        }
    }

    if (showAccountPicker) {
        OneUiBottomDialog(
            onDismissRequest = { showAccountPicker = false },
            title = "Select account",
            showConfirmButton = false,
            onConfirm = {},
            dismissButtonText = "Close"
        ) {
            if (accounts.isEmpty()) {
                Text(
                    text = "No active accounts found.",
                    color = OneUiTheme.colors.textSecondary
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                ) {
                    itemsIndexed(accounts, key = { _, item -> item.account.uid }) { index, accWithCurr ->
                        val isSelected = accWithCurr.account.uid == selectedAccountUid
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    selectedAccountUid = accWithCurr.account.uid
                                    validationError = null
                                    showAccountPicker = false
                                }
                                .padding(horizontal = 8.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = accWithCurr.account.name,
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        color = if (isSelected) OneUiTheme.colors.primaryAccent else OneUiTheme.colors.textPrimary,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                )
                                Text(
                                    text = "${accWithCurr.account.accountType.displayName} • ${accWithCurr.currency.isoCode}",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = OneUiTheme.colors.textSecondary
                                    )
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = OneUiTheme.colors.primaryAccent
                                )
                            }
                        }
                        if (index < accounts.lastIndex) {
                            OneUiInsetDivider(startIndent = 8.dp)
                        }
                    }
                }
            }
        }
    }

    if (showCategoryPicker) {
        OneUiBottomDialog(
            onDismissRequest = { showCategoryPicker = false },
            title = "Select category",
            showConfirmButton = false,
            onConfirm = {},
            dismissButtonText = "Close"
        ) {
            if (expenseCategories.isEmpty()) {
                Text(
                    text = "No expense categories found.",
                    color = OneUiTheme.colors.textSecondary
                )
            } else {
                val flatRows = remember(expenseCategories) {
                    buildList<Pair<CategoryEntity, Boolean>> {
                        expenseCategories.forEach { group ->
                            add(group.category to false)
                            group.subcategories
                                .filter { !it.isDeleted }
                                .sortedBy { it.sortOrder }
                                .forEach { sub -> add(sub to true) }
                        }
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp)
                ) {
                    itemsIndexed(flatRows, key = { _, pair -> pair.first.uid }) { index, (cat, isSub) ->
                        val isSelected = cat.uid == selectedCategoryUid
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    selectedCategoryUid = cat.uid
                                    validationError = null
                                    showCategoryPicker = false
                                }
                                .padding(
                                    start = if (isSub) 28.dp else 8.dp,
                                    end = 8.dp,
                                    top = 11.dp,
                                    bottom = 11.dp
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = cat.icon,
                                fontSize = 16.sp,
                                modifier = Modifier.padding(end = 10.dp)
                            )
                            Text(
                                text = cat.name,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    color = if (isSelected) OneUiTheme.colors.primaryAccent else OneUiTheme.colors.textPrimary,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    fontSize = if (isSub) 14.5.sp else 15.5.sp
                                ),
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = OneUiTheme.colors.primaryAccent
                                )
                            }
                        }
                        if (index < flatRows.lastIndex) {
                            OneUiInsetDivider(startIndent = if (isSub) 28.dp else 8.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerSelectorRow(
    label: String,
    value: String,
    isPlaceholder: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = OneUiTheme.colors.surfaceElevated
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = OneUiTheme.colors.textSecondary
                )
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyLarge.copy(
                    color = if (isPlaceholder) OneUiTheme.colors.textMuted else OneUiTheme.colors.primaryAccent,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
