@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.qbiexyz.mypocketfinance.ui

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

@Composable
internal fun CurrentAssetsCard(snapshot: LedgerSnapshot, compact: Boolean = false, onNetWorth: (() -> Unit)? = null) {
    val format = moneyFormatter()
    val asOf = rememberLedgerToday()
    val hidden = LocalAmountsHidden.current
    val result = remember(snapshot, asOf) { runCatching { MonthEndNetWorth.today(snapshot, asOf) } }
    var showInfo by rememberSaveable { mutableStateOf(false) }
    fun display(amount: java.math.BigInteger) = if (hidden) "••••" else money(amount)
    Card(Modifier.fillMaxWidth().testTag("current-assets"), colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("存款與現金", Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.titleSmall)
                IconButton(onClick = { showInfo = true }, modifier = Modifier.size(48.dp).testTag("assets-info")) {
                    Icon(Icons.Default.Info, "目前資金計算說明", Modifier.size(18.dp), tint = Muted)
                }
            }
            result.fold(onSuccess = { assets ->
                val deposits = requireNotNull(assets.depositsMinor)
                val debt = requireNotNull(assets.cardDebtMinor)
                val net = deposits - debt
                AmountText("NT$ ${display(deposits)}", color = if (deposits.signum() < 0) Coral else Paper,
                    style = if (compact) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineLarge)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("today-worth")
                    .clickable(enabled = onNetWorth != null) { onNetWorth?.invoke() }, verticalAlignment = Alignment.CenterVertically) {
                    Text("今日淨資產", color = Accent, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.width(10.dp))
                    AmountText(assets.totalMinor?.let { if (hidden) "NT$ ••••" else "NT$ ${estimatedTwd(it)}" } ?: "待補資料", Modifier.weight(1f),
                        color = if (assets.totalMinor != null) Paper else Caution, style = MaterialTheme.typography.titleMedium)
                    if (onNetWorth != null) Icon(Icons.Default.ChevronRight, "查看淨資產變化", tint = Muted)
                }
                if (assets.unknownSettlement) Text("美股台幣交割金額待確認", color = Caution, style = MaterialTheme.typography.bodySmall)
                if (assets.missingQuotes.isNotEmpty()) Text("缺估值或匯率 · ${assets.missingQuotes.joinToString("、")}", color = Caution, style = MaterialTheme.typography.bodySmall)
                if (assets.totalMinor != null && assets.estimatedFromTrade.isNotEmpty())
                    Text("部分持股暫用成交價估算", color = Muted, style = MaterialTheme.typography.bodySmall)
                if (compact || hidden || debt.signum() != 0)
                    Text("信用卡未繳 ${display(debt)}", color = if (debt.signum() > 0) Coral else Muted, style = MaterialTheme.typography.bodySmall)
                if (compact) {
                    ExpandableDetails("資金明細", "assets-details") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("扣除卡債後", color = Muted, style = MaterialTheme.typography.labelMedium)
                            AmountText(display(net), style = MaterialTheme.typography.titleMedium)
                            Text("券商現金 ${format(requireNotNull(assets.brokerCashMinor))}")
                            Text("持股市值 " + (assets.securitiesValueMinor?.let(format) ?: "待估值"))
                            Text("待交割淨額 " + (assets.settlementsMinor?.let(::display) ?: "待確認"))
                            if (onNetWorth != null) TextButton(onClick = onNetWorth, modifier = Modifier.testTag("open-net-worth")) { Text("查看月底淨資產") }
                        }
                    }
                } else if (hidden || debt.signum() != 0) Text("扣除卡債後 ${display(net)}", style = MaterialTheme.typography.bodySmall, color = Muted)
                if (debt.signum() < 0) Text("信用卡未繳為負數，代表溢繳餘額。", color = Muted, style = MaterialTheme.typography.labelSmall)
            }, onFailure = { Text("無法計算目前資金，請核對帳本", color = Coral) })
        }
    }
    if (showInfo) AlertDialog(onDismissRequest = { showInfo = false }, title = { Text("目前資金") }, text = {
        Text("存款與現金為銀行及現金帳戶的目前餘額，包含已封存帳戶，只計入截至今天的收付，不隨查看月份改變。\n\n今日淨資產以扣除卡債後的金額，加上券商現金、持股最新估值及待交割淨收付，合計後四捨五入至元。股票依成交日計入，交割前不重複計算現金。\n\n扣除卡債後為存款與現金減去信用卡未繳總額。信用卡未繳為負數時，代表溢繳餘額。")
    }, confirmButton = { TextButton(onClick = { showInfo = false }) { Text("知道了") } })
}

@Composable
internal fun TransactionsScreen(snapshot: LedgerSnapshot, month: YearMonth, onMonth: (YearMonth) -> Unit, initialMajor: String?, initialAccount: String? = null, onBack: (() -> Unit)? = null, initialCategory: String? = null, initialPeriod: MonthRange? = null, onDuplicate: ((Transaction) -> Unit)? = null, onDelete: ((Transaction) -> Unit)? = null, actionsEnabled: Boolean = true, initialType: TransactionType? = null, backLabel: String = if (initialAccount != null) "返回帳戶" else "返回總覽", onEntryExpanded: (Boolean) -> Unit = {}, onRefunds: ((Transaction) -> Unit)? = null, initialQuery: AiQuery? = null, onInvestment: ((String) -> Unit)? = null, onNewRefund: ((Transaction) -> Unit)? = null, onTransaction: (Transaction) -> Unit) {
    val format = moneyFormatter()
    val currentDate = rememberLedgerToday()
    var amountFilter by rememberSaveable { mutableStateOf(initialQuery?.amountFilter()) }
    var exactDates by rememberSaveable { mutableStateOf(initialQuery != null) }
    val aiCategories = snapshot.categories.filter { it.id in initialQuery?.categoryIds.orEmpty() }
    var showBalances by rememberSaveable(initialAccount) { mutableStateOf(false) }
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
    var calendarDay by rememberSaveable(month.toString(), allMonths, rangeStart, rangeEnd, exactDates) { mutableStateOf<String?>(null) }
    val periodRows = remember(snapshot, filter, initialQuery, exactDates) {
        val rows = LedgerInsights.filter(snapshot, filter)
        if (exactDates && initialQuery != null) rows.filter { it.date in initialQuery.startDate..initialQuery.endDate } else rows
    }
    val filtered = remember(periodRows, calendarDay) { calendarDay?.let { day -> periodRows.filter { it.date == day } } ?: periodRows }
    val totals = remember(snapshot, filtered, filter) { runCatching { LedgerInsights.totals(snapshot, filtered, filter) } }
    val categoryFiltered = filter.majorCategories.isNotEmpty() || filter.categoryIds.isNotEmpty()
    val clearFilters = { amountFilter = null; majors = emptyList(); excludedCategories = emptyList(); accounts = emptyList(); typeName = null }
    val listState = rememberLazyListState()
    // Removing/changing the account filter must never show another account's balances.
    val balanceAccount = snapshot.accounts.find { it.id == initialAccount && accounts == listOf(it.id) }
    val balancesAfter = remember(snapshot, balanceAccount?.id, showBalances) {
        if (balanceAccount != null && showBalances) runCatching { AccountLedger.movementBalances(snapshot, balanceAccount.id) } else null
    }
    val todayBalance = remember(snapshot, balanceAccount, currentDate) {
        balanceAccount?.let { runCatching { Ledger.balancesAsOf(snapshot, currentDate).getValue(it.id) }.getOrNull() }
    }
    // Include the same dated investment cash movements as AccountLedger.movementBalances,
    // with unresolved USD settlements shown separately and excluded from balances.
    val investmentPeriod = remember(snapshot, balanceAccount, filter, currentDate, exactDates) {
        if (balanceAccount == null || selectedType != null || categoryFiltered || amountFilter != null || exactDates) emptyMap()
        else snapshot.investments.asReversed().filter { event ->
            val day = event.cashDate
            event.bankAccountId == balanceAccount.id &&
                (allMonths || (selectedPeriod?.contains(day) ?: day.startsWith(month.toString()))) &&
                (query.isBlank() || "${event.symbol} ${event.name} ${cashLabel(event)} $day".contains(query.trim(), ignoreCase = true))
        }.groupBy { it.cashDate }
    }
    val investmentDays = remember(investmentPeriod, calendarDay) {
        if (calendarDay == null) investmentPeriod else investmentPeriod.filterKeys { it == calendarDay }
    }
    val transactionDays = remember(filtered) { filtered.groupBy { it.date } }
    val shownDays = remember(transactionDays, investmentDays) { (transactionDays.keys + investmentDays.keys).sortedDescending() }
    LazyColumn(Modifier.testTag("transactions-list").transactionScroll(listState, onEntryExpanded), state = listState, contentPadding = PaddingValues(20.dp, 20.dp, 20.dp, 100.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                OutlinedTextField(query, { query = it }, Modifier.weight(1f).testTag("transaction-search"), singleLine = true, placeholder = { Text("搜尋交易") }, leadingIcon = { Icon(Icons.Default.Search, null) }, trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "清除搜尋") } }, shape = RoundedCornerShape(18.dp))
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
                    onShortcut = { shortcut ->
                        typeName = shortcut.type?.name
                        query = shortcut.query
                        accounts = shortcut.accountIds.toList()
                        majors = shortcut.majorCategories.toList()
                        excludedCategories = if (shortcut.categoryIds.isEmpty()) emptyList() else snapshot.categories
                            .filter { it.major in shortcut.majorCategories && it.id !in shortcut.categoryIds }.map { it.id }
                        amountFilter = shortcut.amount
                    }
                )
            }
        }
        if (selectedType != null || majors.isNotEmpty() || accounts.isNotEmpty() || amountFilter != null) item(key = "filter-summary") {
            Row(Modifier.fillMaxWidth().testTag("active-filter-summary"), verticalAlignment = Alignment.CenterVertically) {
                LazyRow(Modifier.weight(1f).testTag("active-filter-chips"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    amountFilter?.let { amount -> item(key = "amount") {
                        RemovableFilterChip(amount.label(format), "remove-filter-amount") { amountFilter = null }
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
            if (exactDates && initialQuery != null) Text("${initialQuery.startDate}～${initialQuery.endDate}", color = Muted)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { TransactionPeriodSelector(month, allMonths, selectedPeriod,
                onMonth = { exactDates = false; allMonths = false; rangeStart = null; rangeEnd = null; onMonth(it) },
                onAll = { exactDates = false; allMonths = true },
                onRange = { exactDates = false; rangeStart = it.start.toString(); rangeEnd = it.end.toString(); allMonths = false }) }
                IconButton(onClick = { calendarOpen = true }, modifier = Modifier.testTag("transaction-calendar")) {
                    Icon(Icons.Default.CalendarMonth, "交易日曆")
                }
            }
            calendarDay?.let { day -> RemovableFilterChip(day, "remove-calendar-day") { calendarDay = null } }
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
            if (query.isNotBlank() || selectedType != null || majors.isNotEmpty() || accounts.isNotEmpty() || amountFilter != null)
                OutlinedButton(onClick = { query = ""; clearFilters() }, modifier = Modifier.fillMaxWidth().testTag("empty-clear-filters")) { Text("清除搜尋與篩選") }
            if (allMonths || selectedPeriod != null || month != YearMonth.from(today()))
                TextButton(onClick = { exactDates = false; allMonths = false; rangeStart = null; rangeEnd = null; onMonth(YearMonth.from(today())) }, modifier = Modifier.fillMaxWidth().testTag("empty-current-month")) { Text("回到本月") }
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
                Box {
                    TransactionRow(tx, snapshot, onTransaction, amount, showDate = false,
                        onLongClick = if (onDuplicate != null || onDelete != null || (tx.type == TransactionType.EXPENSE && onNewRefund != null)) ({ actionsOpen = true }) else null,
                        query = query, onRefunds = onRefunds,
                        balanceAfter = balancesAfter?.getOrNull()?.transactions?.get(tx.id), creditBalance = balanceAccount?.kind == AccountKind.CREDIT, future = future)
                    DropdownMenu(actionsOpen, { actionsOpen = false }) {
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
                            if (amount != null) AmountText(if (LocalAmountsHidden.current) "••••" else (if (amount > 0) "+" else "") + format(amount), color = balanceColor(amount))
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
            calendarDay = it; calendarOpen = false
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
internal fun QuickNamesManager(saved: List<String>, busy: Boolean, feedback: String?, onClose: () -> Unit, onSave: (List<String>) -> Unit) {
    var names by rememberSaveable { mutableStateOf(saved) }
    var newName by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(saved) { if (pending == saved) onClose() }
    EditorSheet("常用名稱", onClose) {
        Text("點選時只填入項目名稱，不改變金額、日期、帳戶或分類。", color = Muted)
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
