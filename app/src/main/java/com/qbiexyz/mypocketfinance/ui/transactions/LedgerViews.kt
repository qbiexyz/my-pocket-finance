@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.time.YearMonth
import com.qbiexyz.mypocketfinance.ai.AiQuery



private data class SearchWindow(
    val all: Boolean, val start: String?, val end: String?, val exact: Boolean, val day: String?, val posted: Boolean
) : java.io.Serializable

@Composable
internal fun TransactionsScreen(snapshot: LedgerSnapshot, month: YearMonth, onMonth: (YearMonth) -> Unit, initialMajor: String?, initialAccount: String? = null, onBack: (() -> Unit)? = null, initialCategory: String? = null, initialPeriod: MonthRange? = null, onDuplicate: ((Transaction) -> Unit)? = null, onDelete: ((Transaction) -> Unit)? = null, actionsEnabled: Boolean = true, initialType: TransactionType? = null, backLabel: String = if (initialAccount != null) "返回帳戶" else "返回總覽", onEntryExpanded: (Boolean) -> Unit = {}, onRefunds: ((Transaction) -> Unit)? = null, initialQuery: AiQuery? = null, onInvestment: ((String) -> Unit)? = null, onNewRefund: ((Transaction) -> Unit)? = null,
    onTemplate: ((Transaction) -> Unit)? = null,
    highlightId: String? = null, recordedOnly: Boolean = false,
    onTransaction: (Transaction) -> Unit) {
    val format = moneyFormatter()
    val currentDate = rememberLedgerToday()
    var amountFilter by rememberSaveable { mutableStateOf(initialQuery?.amountFilter()) }
    var exactDates by rememberSaveable { mutableStateOf(initialQuery != null) }
    var onlyPosted by rememberSaveable { mutableStateOf(recordedOnly) }
    var searching by remember { mutableStateOf(false) }
    val aiCategories = snapshot.categories.filter { it.id in initialQuery?.categoryIds.orEmpty() }
    var query by rememberSaveable(initialMajor, initialAccount, initialCategory, initialPeriod?.start?.toString(), initialPeriod?.end?.toString()) { mutableStateOf("") }
    var allMonths by rememberSaveable(initialMajor, initialAccount, initialCategory, initialPeriod?.start?.toString(), initialPeriod?.end?.toString()) { mutableStateOf(initialAccount != null) }
    var typeName by rememberSaveable(initialMajor, initialAccount, initialCategory, initialType, initialPeriod?.start?.toString(), initialPeriod?.end?.toString()) { mutableStateOf(initialQuery?.type?.takeUnless { it == "ALL" } ?: initialType?.name ?: if (initialMajor == null) null else TransactionType.EXPENSE.name) }
    var majors by rememberSaveable(initialMajor, initialAccount, initialCategory, initialPeriod?.start?.toString(), initialPeriod?.end?.toString()) { mutableStateOf(initialMajor?.let { listOf(it) } ?: aiCategories.map { it.major }.distinct()) }
    var excludedCategories by rememberSaveable(initialMajor, initialAccount, initialCategory, initialPeriod?.start?.toString(), initialPeriod?.end?.toString()) { mutableStateOf(if (initialQuery != null) snapshot.categories.filter { it.major in majors && it.id !in initialQuery.categoryIds }.map { it.id } else if (initialCategory == null) emptyList<String>() else snapshot.categories.filter { it.major == initialMajor && it.id != initialCategory }.map { it.id }) }
    var accounts by rememberSaveable(initialMajor, initialAccount, initialCategory, initialPeriod?.start?.toString(), initialPeriod?.end?.toString()) { mutableStateOf(initialAccount?.let { listOf(it) } ?: initialQuery?.accountIds.orEmpty()) }
    var rangeStart by rememberSaveable(initialPeriod?.start?.toString()) { mutableStateOf(initialPeriod?.start?.toString()) }
    var rangeEnd by rememberSaveable(initialPeriod?.end?.toString()) { mutableStateOf(initialPeriod?.end?.toString()) }
    val selectedPeriod = rangeStart?.let { MonthRange(YearMonth.parse(it), YearMonth.parse(requireNotNull(rangeEnd))) }
    val selectedType = typeName?.let { TransactionType.valueOf(it) }
    // Refine each selected major independently; other selected groups still include all their minors.
    val categories = if (excludedCategories.isEmpty()) emptyList() else snapshot.categories.filter {
        it.major in majors && it.id !in excludedCategories
    }.map { it.id }
    val filter = TransactionFilter(if (allMonths || selectedPeriod != null) null else month.toString(), selectedType, majors.toSet(), categories.toSet(), accounts.toSet(), query, if (allMonths) null else selectedPeriod, amountFilter)
    var calendarOpen by rememberSaveable { mutableStateOf(false) }
    var calendarDay by rememberSaveable(month.toString()) { mutableStateOf<String?>(null) }
    var previousWindow by rememberSaveable(month.toString()) { mutableStateOf<SearchWindow?>(null) }
    fun broaden(wholeMonth: String? = null) {
        if (previousWindow == null) previousWindow = SearchWindow(allMonths, rangeStart, rangeEnd, exactDates, calendarDay, onlyPosted)
        calendarDay = null
        exactDates = false
        allMonths = wholeMonth == null
        rangeStart = wholeMonth
        rangeEnd = wholeMonth
    }
    fun changePeriod() {
        calendarDay = null
        previousWindow = null
        exactDates = false
        onlyPosted = false
    }
    val periodRows = remember(snapshot, filter, initialQuery, exactDates, onlyPosted, currentDate) {
        val rows = LedgerInsights.filter(snapshot, filter)
        when {
            exactDates && initialQuery != null -> rows.filter { it.date in initialQuery.startDate..initialQuery.endDate }
            onlyPosted -> rows.filter { it.date <= currentDate.toString() }
            else -> rows
        }
    }
    val filtered = remember(periodRows, calendarDay) { calendarDay?.let { day -> periodRows.filter { it.date == day } } ?: periodRows }
    val totals = remember(snapshot, filtered, filter) { runCatching { LedgerInsights.totals(snapshot, filtered, filter) } }
    val categoryFiltered = filter.majorCategories.isNotEmpty() || filter.categoryIds.isNotEmpty()
    val clearFilters = { amountFilter = null; majors = emptyList(); excludedCategories = emptyList(); accounts = emptyList(); typeName = null }
    fun applyShortcut(shortcut: TransactionFilter) {
        typeName = shortcut.type?.name
        query = shortcut.query
        accounts = shortcut.accountIds.toList()
        majors = shortcut.majorCategories.toList()
        excludedCategories = if (shortcut.categoryIds.isEmpty()) emptyList() else snapshot.categories
            .filter { it.major in shortcut.majorCategories && it.id !in shortcut.categoryIds }.map { it.id }
        amountFilter = shortcut.amount
    }
    val listState = rememberLazyListState()
    // A single filter has an unambiguous ledger, including when selected by hand.
    val balanceAccount = accounts.singleOrNull()?.let { id -> snapshot.accounts.find { it.id == id } }
    var showBalances by rememberSaveable(balanceAccount?.id) { mutableStateOf(false) }
    val balancesAfter = remember(snapshot, balanceAccount?.id, showBalances) {
        if (balanceAccount != null && showBalances) runCatching { AccountLedger.movementBalances(snapshot, balanceAccount.id) } else null
    }
    val todayBalance = remember(snapshot, balanceAccount, currentDate) {
        balanceAccount?.let { runCatching { Ledger.balancesAsOf(snapshot, currentDate).getValue(it.id) }.getOrNull() }
    }
    // Include the same dated investment cash movements as AccountLedger.movementBalances,
    // with unresolved USD settlements shown separately and excluded from balances.
    val investmentPeriod = remember(snapshot, balanceAccount, filter, currentDate, exactDates, onlyPosted) {
        if (balanceAccount == null || selectedType != null || categoryFiltered || amountFilter != null || exactDates) emptyMap()
        else snapshot.investments.asReversed().filter { event ->
            val day = event.cashDate
            event.bankAccountId == balanceAccount.id && (!onlyPosted || day <= currentDate.toString()) &&
                (allMonths || (selectedPeriod?.contains(day) ?: day.startsWith(month.toString()))) &&
                (query.isBlank() || "${event.symbol} ${event.name} ${cashLabel(event)} $day".contains(query.trim(), ignoreCase = true))
        }.groupBy { it.cashDate }
    }
    val investmentDays = remember(investmentPeriod, calendarDay) {
        if (calendarDay == null) investmentPeriod else investmentPeriod.filterKeys { it == calendarDay }
    }
    val transactionDays = remember(filtered) { filtered.groupBy { it.date } }
    val shownDays = remember(transactionDays, investmentDays) { (transactionDays.keys + investmentDays.keys).sortedDescending() }
    LazyColumn(Modifier.testTag("transactions-list").transactionScroll(listState, onEntryExpanded), state = listState, contentPadding = PaddingValues(20.dp, 20.dp, 20.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "heading") {
            if (onBack == null) PageHeading("交易紀錄") { MoneyVisibilityButton("transactions-privacy") }
            else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("transactions-back")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, backLabel)
                }
                val context = snapshot.accounts.find { it.id == initialAccount && it.id in accounts }?.name ?: initialMajor?.takeIf { it in majors }.orEmpty()
                Column(Modifier.weight(1f)) {
                    Text("交易紀錄", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (context.isNotEmpty()) Text(context, color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                MoneyVisibilityButton("transactions-privacy")
            }
        }
        item(key = "search") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(query, { query = it }, Modifier.weight(1f).onFocusChanged { searching = it.isFocused }.testTag("transaction-search"), singleLine = true, placeholder = { Text("搜尋交易") }, leadingIcon = { Icon(Icons.Default.Search, null) }, trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "清除搜尋") } }, shape = RoundedCornerShape(18.dp))
                TransactionFilterMenu(snapshot, selectedType, majors, excludedCategories, accounts,
                    onType = { option ->
                        typeName = option?.name
                        if (option !in listOf(TransactionType.EXPENSE, TransactionType.REFUND)) { majors = emptyList(); excludedCategories = emptyList() }
                    },
                    onMajor = { major ->
                        majors = majors.toggle(major)
                        excludedCategories = excludedCategories.filter { id -> snapshot.categories.any { it.id == id && it.major in majors && it.major != major } }
                        if (selectedType != TransactionType.REFUND) typeName = TransactionType.EXPENSE.name
                    },
                    onMinor = { category ->
                        val updated = excludedCategories.toggle(category.id)
                        val group = snapshot.categories.filter { it.major == category.major }
                        if (group.all { it.id in updated }) {
                            majors = majors - category.major
                            excludedCategories = updated - group.map { it.id }.toSet()
                        } else excludedCategories = updated
                        if (selectedType != TransactionType.REFUND) typeName = TransactionType.EXPENSE.name
                    },
                    onAccount = { accounts = accounts.toggle(it) },
                    amount = amountFilter, onAmount = { amountFilter = it }, onClear = clearFilters, query = query,
                    onShortcut = ::applyShortcut
                )
            }
        }
        if (searching) item(key = "recent") { RecentShortcuts(snapshot, ::applyShortcut) }
        if (selectedType != null || majors.isNotEmpty() || accounts.isNotEmpty() || amountFilter != null) item(key = "filter-summary") {
            Row(Modifier.fillMaxWidth().testTag("active-filter-summary"), verticalAlignment = Alignment.CenterVertically) {
                LazyRow(Modifier.weight(1f).testTag("active-filter-chips"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    amountFilter?.let { amount -> item(key = "amount") {
                        RemovableFilterChip(amount.label(exactMoneyFormatter()), "remove-filter-amount") { amountFilter = null }
                    } }
                    selectedType?.let { type -> item(key = "type") {
                        RemovableFilterChip(typeLabel(type), "remove-filter-type") { typeName = null }
                    } }
                    snapshot.categories.groupBy { it.major }.filterKeys { it in majors }.forEach { (major, children) ->
                        val chosen = children.filterNot { it.id in excludedCategories }
                        if (chosen.size in 2 until children.size) items(chosen, key = { "minor-${it.id}" }) { child ->
                            RemovableFilterChip("$major／${child.minor}", "remove-filter-minor-${child.id}") {
                                excludedCategories = excludedCategories + child.id
                            }
                        } else item(key = "major-$major") {
                            val label = if (chosen.size == children.size) major else "$major／${chosen.singleOrNull()?.minor.orEmpty()}"
                            RemovableFilterChip(label, "remove-filter-major-$major") {
                                majors = majors - major
                                excludedCategories = excludedCategories - children.map { it.id }.toSet()
                            }
                        }
                    }
                    LedgerInsights.preferredAccounts(snapshot.accounts).filter { it.id in accounts }.forEach { account -> item(key = "account-${account.id}") {
                        RemovableFilterChip(account.name, "remove-filter-account-${account.id}") { accounts = accounts - account.id }
                    } }
                }
                IconButton(onClick = clearFilters, modifier = Modifier.size(48.dp).testTag("clear-active-filters")) {
                    Icon(Icons.Default.Close, "清除篩選條件", Modifier.size(18.dp), tint = Muted)
                }
            }
        }
        item(key = "month") {
            if (onlyPosted && snapshot.transactions.any { it.date > currentDate.toString() && (allMonths || (selectedPeriod?.contains(it.date) ?: it.date.startsWith(month.toString()))) }) {
                RemovableFilterChip("截至今日", "remove-cutoff") { onlyPosted = false }
            }
            if (exactDates && initialQuery != null) Text("${initialQuery.startDate}～${initialQuery.endDate}", color = Muted)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { TransactionPeriodSelector(month, allMonths, selectedPeriod,
                onMonth = { changePeriod(); allMonths = false; rangeStart = null; rangeEnd = null; onMonth(it) },
                onAll = { changePeriod(); allMonths = true },
                onRange = { changePeriod(); rangeStart = it.start.toString(); rangeEnd = it.end.toString(); allMonths = false }) }
                IconButton(onClick = { calendarOpen = true }, modifier = Modifier.testTag("transaction-calendar")) {
                    Icon(Icons.Default.CalendarMonth, "交易日曆")
                }
            }
            calendarDay?.let { day -> RemovableFilterChip(day, "remove-calendar-day") { calendarDay = null } }
            previousWindow?.let { old ->
                TextButton(onClick = {
                    allMonths = old.all; rangeStart = old.start; rangeEnd = old.end
                    exactDates = old.exact; calendarDay = old.day; onlyPosted = old.posted; previousWindow = null
                }, modifier = Modifier.testTag("restore-search-window")) { Text("返回原日期範圍") }
            }
        }
        if (balanceAccount != null) item(key = "running-balance-toggle") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val credit = balanceAccount.kind == AccountKind.CREDIT
                Column(Modifier.weight(1f)) {
                    if (todayBalance != null) Text("今日${if (credit) "未繳" else "餘額"} ${format(todayBalance)}", fontWeight = FontWeight.SemiBold)
                    Text("顯示逐筆${if (credit) "未繳額" else "餘額"}", style = MaterialTheme.typography.bodyMedium)
                }
                Switch(showBalances, { showBalances = it }, modifier = Modifier.testTag("running-balance-toggle").semantics { contentDescription = "顯示逐筆帳本金額" })
            }
            balancesAfter?.exceptionOrNull()?.let { Text(it.message ?: "無法計算逐筆餘額", color = Coral) }
            if (showBalances) Text("逐筆餘額包含被篩掉的交易。預估只計已知收付，未確認交割不計入。", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        item(key = "totals") {
            Card(Modifier.fillMaxWidth().testTag("filtered-totals"), colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("篩選結果 · ${filtered.size} 筆", fontWeight = FontWeight.SemiBold)
                    if (investmentDays.isNotEmpty()) Text("另有 ${investmentDays.values.sumOf { it.size }} 筆投資收付，不列入生活收支", color = Muted, style = MaterialTheme.typography.bodySmall)
                    val upcoming = remember(filtered, currentDate) { filtered.count { it.date > currentDate.toString() } }
                    if (upcoming > 0) Text("含 $upcoming 筆預登，尚未計入今日餘額", color = Caution, style = MaterialTheme.typography.bodySmall)
                    totals.fold(onSuccess = { total ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CompactStat("收入", total.incomeMinor, Mint, Modifier.weight(1f))
                            CompactStat(if (total.refundMinor > 0) "淨支出" else "支出", total.expenseMinor, Coral, Modifier.weight(1f))
                            CompactStat("收支差額", total.netMinor, balanceColor(total.netMinor), Modifier.weight(1f))
                        }
                        ExpandableDetails("其他加總與計算說明", "totals-details") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (total.refundMinor > 0) Text("原始支出 ${format(total.grossExpenseMinor)} · 退款 ${format(total.refundMinor)}", color = Muted, style = MaterialTheme.typography.bodySmall)
                                Text("轉帳 ${format(total.transferMinor)} · 繳卡費 ${format(total.repaymentMinor)}", color = Muted, style = MaterialTheme.typography.bodySmall)
                                Text("轉帳及繳卡費各自加總，不重複計入支出。", color = Muted, style = MaterialTheme.typography.labelSmall)
                                if (categoryFiltered) Text("支出只計入符合分類的部分；同一筆拆分交易只算一筆。", color = Muted, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }, onFailure = { Text(it.message ?: "無法加總", color = Coral) })
                }
            }
        }
        if (shownDays.isEmpty()) item {
            EmptyState("找不到交易", "試試其他月份或篩選條件。", Icons.Default.SearchOff)
            val focusMonth = calendarDay?.take(7) ?: initialQuery?.takeIf {
                exactDates && it.startDate.take(7) == it.endDate.take(7)
            }?.startDate?.take(7)
            if (focusMonth != null || !allMonths) Row(Modifier.fillMaxWidth()) {
                if (focusMonth != null) TextButton(onClick = { broaden(focusMonth) },
                    modifier = Modifier.weight(1f).testTag("empty-whole-month")) { Text("改查整月") }
                TextButton(onClick = { broaden() },
                    modifier = Modifier.weight(1f).testTag("empty-all-months")) { Text("查所有月份") }
            }
            if (query.isNotBlank() || selectedType != null || majors.isNotEmpty() || accounts.isNotEmpty() || amountFilter != null)
                OutlinedButton(onClick = { query = ""; clearFilters() }, modifier = Modifier.fillMaxWidth().testTag("empty-clear-filters")) { Text("清除搜尋與篩選") }
            if (allMonths || selectedPeriod != null || month != YearMonth.from(today()))
                TextButton(onClick = { changePeriod(); allMonths = false; rangeStart = null; rangeEnd = null; onMonth(YearMonth.from(today())) }, modifier = Modifier.fillMaxWidth().testTag("empty-current-month")) { Text("回到本月") }
        }
        shownDays.forEach { date ->
            val transactions = transactionDays[date].orEmpty()
            val movements = investmentDays[date].orEmpty()
            val future = date > currentDate.toString()
            stickyHeader(key = "date-$date") {
                AdaptivePair(Modifier.fillMaxWidth().background(Ink).padding(vertical = 8.dp).testTag("daily-$date"), first = {
                    Text(LedgerDates.transactionLabel(date, currentDate), Modifier.testTag("date-label-$date"), color = if (future) Caution else Muted, style = MaterialTheme.typography.labelMedium)
                    }, second = { slot -> Column(slot, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (transactions.isEmpty()) Text("投資收付 · ${movements.size} 筆", color = Muted, style = MaterialTheme.typography.labelSmall)
                        else {
                        val day = runCatching { LedgerInsights.totals(snapshot, transactions, filter) }
                        day.fold(onSuccess = { total ->
                            Text("收入 ${format(total.incomeMinor)} · ${if (total.refundMinor > 0) "淨支出" else "支出"} ${format(total.expenseMinor)}", color = Muted, style = MaterialTheme.typography.labelSmall)
                            if (transactions.any { it.type == TransactionType.TRANSFER || it.type == TransactionType.REPAYMENT }) Text("轉帳 ${format(total.transferMinor)} · 繳卡費 ${format(total.repaymentMinor)}", color = Muted, style = MaterialTheme.typography.labelSmall)
                        }, onFailure = { Text(it.message ?: "無法加總", color = Coral, style = MaterialTheme.typography.labelSmall) })
                        }
                    } })
            }
            items(transactions, key = { it.id }) { tx ->
                val amount = if (categoryFiltered && tx.type in listOf(TransactionType.EXPENSE, TransactionType.REFUND)) SplitTransactions.categoryAmount(tx, snapshot.categories, filter.majorCategories, filter.categoryIds) else null
                var actionsOpen by rememberSaveable(tx.id) { mutableStateOf(false) }
                val flash by animateColorAsState(if (highlightId == tx.id) Accent.copy(alpha = .17f) else Color.Transparent,
                    tween(MOTION_MS), label = "saved row")
                Box(Modifier.animateItem(fadeInSpec = tween(MOTION_MS), placementSpec = tween(MOTION_MS),
                    fadeOutSpec = null).background(flash, RoundedCornerShape(14.dp))
                    .horizontalAction(actionsEnabled && (onDuplicate != null || onDelete != null || onTemplate != null)) {
                        actionsOpen = true
                    }) {
                    TransactionRow(tx, snapshot, onTransaction, amount, showDate = false,
                        onLongClick = if (onDuplicate != null || onDelete != null || onTemplate != null || (tx.type == TransactionType.EXPENSE && onNewRefund != null)) ({ actionsOpen = true }) else null,
                        query = query, onRefunds = onRefunds,
                        balanceAfter = balancesAfter?.getOrNull()?.transactions?.get(tx.id), creditBalance = balanceAccount?.kind == AccountKind.CREDIT, future = future)
                    DropdownMenu(actionsOpen, { actionsOpen = false }) {
                        DropdownMenuItem(text = { Text("編輯交易") }, leadingIcon = { Icon(Icons.Default.Edit, null) },
                            enabled = actionsEnabled, onClick = { actionsOpen = false; onTransaction(tx) })
                        if (onTemplate != null && canSaveTemplate(tx)) DropdownMenuItem(
                            text = { Text("存為常用項目") }, leadingIcon = { Icon(Icons.Default.BookmarkAdd, null) },
                            modifier = Modifier.testTag("quick-template-transaction"), enabled = actionsEnabled,
                            onClick = { actionsOpen = false; onTemplate(tx) })
                        if (onDuplicate != null && tx.type != TransactionType.REFUND) DropdownMenuItem(text = { Text("複製一筆") },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, null) }, enabled = actionsEnabled,
                            modifier = Modifier.testTag("quick-copy-transaction"),
                            onClick = { actionsOpen = false; onDuplicate(tx) })
                        if (onNewRefund != null && tx.type == TransactionType.EXPENSE) {
                            val remaining = Refunds.remaining(snapshot, tx).any { it.amountMinor > 0 }
                            DropdownMenuItem(text = { Text(if (remaining) "新增退款" else "已全額退款") },
                                leadingIcon = { Icon(Icons.Default.Replay, null) },
                                enabled = actionsEnabled && remaining,
                                modifier = Modifier.testTag("quick-refund-transaction"),
                                onClick = { actionsOpen = false; onNewRefund(tx) })
                        }
                        if (onDelete != null) DropdownMenuItem(text = { Text("移至垃圾桶", color = Coral) },
                            leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = Coral) }, enabled = actionsEnabled,
                            modifier = Modifier.testTag("quick-trash-transaction"),
                            onClick = { actionsOpen = false; onDelete(tx) })
                    }
                }
            }
            items(movements, key = { "investment-${it.id}" }) { event ->
                val pending = event.awaitingTwdSettlement
                val amount = if (pending) null else Investments.bankChange(event)
                val after = balancesAfter?.getOrNull()?.investments?.get(event.id)
                Card(Modifier.fillMaxWidth().testTag("account-investment-${event.id}")
                    .clickable(enabled = onInvestment != null) { onInvestment?.invoke(event.id) },
                    colors = CardDefaults.cardColors(containerColor = Panel)) {
                    AdaptivePair(Modifier.fillMaxWidth().padding(16.dp), first = { slot ->
                        Column(slot) {
                            Text(listOf(event.symbol, cashLabel(event)).filter { it.isNotBlank() }.joinToString(" · "), fontWeight = FontWeight.Medium)
                            val label = when {
                                pending -> "台幣待確認"
                                event.date > currentDate.toString() -> "預登投資"
                                future -> "待交割 · 尚未入帳"
                                else -> "投資收付"
                            }
                            Text(label, color = if (pending || future) Caution else Muted, style = MaterialTheme.typography.bodySmall)
                            if (event.date != event.cashDate) Text("成交 ${event.date} · 交割 ${event.cashDate}", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }, second = { slot ->
                        Column(slot, horizontalAlignment = Alignment.End) {
                            if (amount != null) AmountText(if (LocalAmountsHidden.current) "••••" else (if (amount >= 50) "+" else "") + format(amount), color = balanceColor(amount))
                            if (after != null) Text("${if (future) "預估餘額" else "餘額"} ${format(after)}", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    })
                }
            }
        }
    }
    if (calendarOpen) {
        val exact = initialQuery?.takeIf { exactDates }
        val current = YearMonth.from(currentDate)
        val months = if (allMonths) remember(periodRows, current, investmentPeriod) {
            (periodRows.map { it.date.take(7) } + investmentPeriod.keys.map { it.take(7) } + current.toString()).let { YearMonth.parse(it.min()) to YearMonth.parse(it.max()) }
        } else (selectedPeriod?.start ?: month) to (selectedPeriod?.end ?: month)
        val first = exact?.let { java.time.LocalDate.parse(it.startDate) } ?: months.first.atDay(1)
        val last = exact?.let { java.time.LocalDate.parse(it.endDate) } ?: months.second.atEndOfMonth()
        val anchor = calendarDay?.let { YearMonth.parse(it.take(7)) } ?: current.coerceIn(YearMonth.from(first), YearMonth.from(last))
        TransactionCalendar(snapshot, periodRows, filter, first, last, anchor, calendarDay, { calendarOpen = false }, investmentPeriod.keys) {
            previousWindow = null; calendarDay = it; calendarOpen = false
        }
    }
}

@Composable
private fun RemovableFilterChip(label: String, tag: String, onRemove: () -> Unit) {
    InputChip(selected = true, onClick = onRemove, label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingIcon = { Icon(Icons.Default.Close, null, Modifier.size(16.dp)) },
        modifier = Modifier.widthIn(max = 248.dp).testTag(tag).semantics { contentDescription = "移除篩選：$label" })
}

private fun List<String>.toggle(value: String) = if (value in this) filterNot { it == value } else this + value

@Composable
private fun CompactStat(label: String, value: Long, color: Color, modifier: Modifier) {
    Column(modifier) {
        Text(label, color = Muted, style = MaterialTheme.typography.labelSmall)
        AmountText(moneyFormatter()(value), color = color, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun QuickNamesManager(saved: List<String>, busy: Boolean, feedback: String?, onClose: () -> Unit, onSave: (List<String>) -> Unit, snapshot: LedgerSnapshot? = null) {
    var managing by rememberSaveable { mutableStateOf(false) }
    var names by rememberSaveable { mutableStateOf(saved) }
    var newName by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(saved) { if (pending == saved) onClose() }
    if (managing && snapshot != null) {
        EntryRuleManager(snapshot) { managing = false }
        return
    }
    EditorSheet("常用名稱", onClose) {
        Text("新增一般支出時，常用名稱也會帶入你記住的分類與付款帳戶。已手選的欄位、金額和日期會保留。", color = Muted)
        if (snapshot != null) TextButton(onClick = { managing = true }, enabled = !busy,
            modifier = Modifier.fillMaxWidth().testTag("manage-name-rules")) { Text("管理記住的分類與帳戶") }
        OutlinedTextField(newName, { newName = it }, Modifier.fillMaxWidth(), label = { Text("新增常用名稱") }, singleLine = true, enabled = !busy)
        OutlinedButton(onClick = {
            val name = newName.trim()
            error = when { name.isEmpty() -> "請輸入名稱。"; name.length > 100 -> "名稱最多 100 個字元。"; name in names -> "這個名稱已存在。"; names.size >= 100 -> "最多保存 100 個常用名稱。"; else -> null }
            if (error == null) { names = names + name; newName = "" }
        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("加入名稱") }
        names.forEachIndexed { index, name ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                IconButton(enabled = !busy && index > 0, onClick = { names = names.toMutableList().apply { add(index - 1, removeAt(index)) } }) { Icon(Icons.Default.KeyboardArrowUp, "上移 $name") }
                IconButton(enabled = !busy && index < names.lastIndex, onClick = { names = names.toMutableList().apply { add(index + 1, removeAt(index)) } }) { Icon(Icons.Default.KeyboardArrowDown, "下移 $name") }
                IconButton(enabled = !busy, onClick = { names = names.filterNot { it == name } }) { Icon(Icons.Default.DeleteOutline, "移除名稱 $name") }
            }
        }
        if (names.isEmpty()) Text("尚無常用名稱，仍可在記帳時自行輸入。", color = Muted)
        error?.let { Text(it, color = Coral) }
        feedback?.let { Text(it, color = Coral) }
        Button(onClick = { if (saved == names) onClose() else { pending = names; onSave(names) } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("儲存名稱") }
    }
}

private fun cashLabel(event: InvestmentEvent): String = when (event.kind) {
    InvestmentKind.DEPOSIT -> "券商入金"
    InvestmentKind.WITHDRAW -> "券商出金"
    InvestmentKind.BUY -> "買進交割"
    InvestmentKind.SELL -> "賣出交割"
    InvestmentKind.DIVIDEND -> "股息入帳"
    InvestmentKind.QUOTE -> "估值"
}
