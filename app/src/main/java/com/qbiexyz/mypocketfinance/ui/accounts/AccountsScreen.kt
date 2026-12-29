@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.time.Instant
import java.time.ZoneId

private enum class AccountGroup(val title: String) {
    BANK("銀行"), CASH("現金"), CREDIT("信用卡 · 未繳"), SETTLEMENT("投資交割戶")
}

private fun groupAccounts(
    accounts: List<Account>, settlementIds: Set<String>, showArchived: Boolean
) = accounts.filter { showArchived || !it.archived }.groupBy { account ->
    when (account.kind) {
        AccountKind.BANK -> if (account.id in settlementIds) AccountGroup.SETTLEMENT else AccountGroup.BANK
        AccountKind.CASH -> AccountGroup.CASH
        AccountKind.CREDIT -> AccountGroup.CREDIT
    }
}

@Composable
internal fun AccountsScreen(snapshot: LedgerSnapshot, onAccount: (Account?) -> Unit, onReconcile: (Account) -> Unit, onTransactions: (Account) -> Unit, onQuickEntry: ((Account) -> Unit)? = null, actionsEnabled: Boolean = true, onInvestments: (() -> Unit)? = null, onBuy: ((Account) -> Unit)? = null, onConfirmSettlements: ((String) -> Unit)? = null, onCardStatement: ((String) -> Unit)? = null, thresholdMinor: Long = CashForecast.DEFAULT_THRESHOLD_MINOR, onForecast: (() -> Unit)? = null) {
    val format = moneyFormatter()
    val currentDate = rememberLedgerToday()
    val settlementId = rememberSettlementAccount(snapshot)
    val forecast = rememberForecast(snapshot, currentDate, thresholdMinor)
    val byAccount = remember(forecast) { forecast?.getOrNull()?.groupBy { it.accountId }.orEmpty() }
    val balances = remember(snapshot, currentDate) { Ledger.balancesAsOf(snapshot, currentDate) }
    val settlements = remember(snapshot.investments, balances, currentDate) {
        pendingSettlements(snapshot.investments, balances, currentDate)
    }
    val unconfirmed = remember(snapshot.investments, currentDate) {
        snapshot.investments.filter { it.awaitingTwdSettlement && it.date <= currentDate.toString() }
            .sortedBy { it.cashDate }.groupBy { it.bankAccountId }
    }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    var collapsed by rememberSaveable { mutableIntStateOf(0) }
    val groups = remember(snapshot.accounts, snapshot.investments, settlementId, showArchived) {
        val ids = snapshot.investments.asSequence()
            .filter { it.kind == InvestmentKind.BUY || it.kind == InvestmentKind.SELL }
            .mapNotNull { it.bankAccountId }.toMutableSet()
        if (settlementId != null) ids.add(settlementId)
        groupAccounts(snapshot.accounts, ids, showArchived)
    }
    var showNetWorth by rememberSaveable { mutableStateOf(false) }
    if (showNetWorth) NetWorthTrendSheet(snapshot, currentDate) { showNetWorth = false }
    LazyColumn(Modifier.testTag("accounts-list"), contentPadding = PaddingValues(20.dp, 16.dp, 20.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { PageHeading("我的帳戶") {
            MoneyVisibilityButton("accounts-privacy")
            IconButton(onClick = { onAccount(null) }) { Icon(Icons.Default.Add, "新增帳戶") }
        } }
        item { CurrentAssetsCard(snapshot, compact = true, onNetWorth = { showNetWorth = true }) }
        if (onInvestments != null) item {
            OutlinedButton(onClick = onInvestments, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("open-investments")) {
                Icon(Icons.AutoMirrored.Filled.ShowChart, null)
                Text("投資", Modifier.weight(1f).padding(horizontal = 12.dp))
                Icon(Icons.Default.ChevronRight, null)
            }
        }
        if (onForecast != null && snapshot.accounts.any { it.kind == AccountKind.BANK }) item {
            ForecastButton(snapshot, forecast, false, onForecast)
        }
        if (snapshot.accounts.isEmpty()) item { EmptyState("尚未新增帳戶", "先建立現金、銀行或信用卡帳戶。", Icons.Default.AccountBalanceWallet) }
        AccountGroup.entries.forEach { group ->
            val accounts = groups[group].orEmpty()
            if (accounts.isNotEmpty()) {
                val flag = 1 shl group.ordinal
                val expanded = collapsed and flag == 0
                item(key = "group-${group.name}") {
                    val total = if (expanded || LocalAmountsHidden.current) "" else {
                        val sum = accounts.sumOf { (balances[it.id] ?: it.openingMinor).toBigInteger() }
                        "　NT$ ${money(sum)}"
                    }
                    PlanningSectionToggle("${group.title}（${accounts.size}）$total", expanded,
                        "accounts-group-${group.name}") { collapsed = collapsed xor flag }
                }
                if (!expanded) return@forEach
                items(accounts, key = { "account-${it.id}" }) { account ->
                    val kind = account.kind
                    Card(onClick = { onTransactions(account) }, Modifier.fillMaxWidth().animateItem(fadeOutSpec = null).testTag("account-card-${account.id}"), colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (kind == AccountKind.CREDIT) Icons.Default.CreditCard else if (kind == AccountKind.BANK) Icons.Default.AccountBalance else Icons.Default.Payments, null, tint = if (kind == AccountKind.CREDIT) Coral else Accent)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(account.name, fontWeight = FontWeight.SemiBold)
                                if (account.archived || account.id == settlementId) Text(if (account.archived) "已封存" else "預設交割帳戶", color = Muted, style = MaterialTheme.typography.bodySmall)
                                Spacer(Modifier.height(6.dp))
                                val balance = balances[account.id] ?: account.openingMinor
                                AmountText("NT$ ${format(balance)}", color = if (kind == AccountKind.CREDIT) debtColor(balance) else if (balance < 0) Coral else if (balance == 0L) Muted else Paper, style = MaterialTheme.typography.titleLarge)
                            }
                            if (onBuy != null && account.id == settlementId) {
                                TextButton(onClick = { onBuy(account) }, enabled = actionsEnabled,
                                    modifier = Modifier.testTag("account-buy-${account.id}")) { Text("買進") }
                            } else if (kind == AccountKind.CREDIT && onCardStatement != null &&
                                (!account.archived || snapshot.planning.cardBills.any { it.cardId == account.id })) {
                                TextButton(onClick = { onCardStatement(account.id) }, enabled = actionsEnabled,
                                    modifier = Modifier.testTag("account-statement-${account.id}")) { Text("帳單") }
                            } else Icon(Icons.Default.ChevronRight, null, tint = Muted)
                        }
                        if (kind == AccountKind.CREDIT) snapshot.planning.cardBills
                            .filter { it.cardId == account.id && !it.confirmed }.minByOrNull { it.dueDate }?.let { bill ->
                                Text("${bill.dueDate} 核對扣款 · 本期帳單 NT$ ${format(bill.actualMinor)}", Modifier.padding(horizontal = 16.dp),
                                    color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                        val awaiting = unconfirmed[account.id].orEmpty()
                        if (awaiting.isNotEmpty() && onConfirmSettlements != null) {
                            TextButton(onClick = { onConfirmSettlements(account.id) }, enabled = actionsEnabled,
                                modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp)
                                    .testTag("confirm-settlements-${account.id}")) {
                                Text("核對美股交割 · ${awaiting.size} 筆")
                            }
                        }
                        settlements[account.id]?.let { days ->
                            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                                Text("僅計已記錄的交割收付", color = Muted, style = MaterialTheme.typography.labelSmall)
                                PendingSettlementLine(days.first(), currentDate, awaiting.any { it.cashDate <= days.first().date })
                                if (days.size > 1) ExpandableDetails("另有 ${days.size - 1} 個交割日", "pending-more-${account.id}") {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        days.drop(1).forEach { day -> PendingSettlementLine(day, currentDate, awaiting.any { it.cashDate <= day.date }) }
                                    }
                                }
                            }
                        }
                        byAccount[account.id]?.let { AccountFundingSummary(it, onForecast) }
                        val check = snapshot.planning.reconciliations.filter { it.accountId == account.id }.maxByOrNull { it.checkedAt }
                        val current = remember(snapshot, check, currentDate) { check?.let { Planning.isCurrent(snapshot, it) } ?: false }
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.surfaceVariant)
                        AdaptivePair(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 6.dp), first = { slot ->
                            Column(slot, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (check != null) Text("最後核對：${Instant.parse(check.checkedAt).atZone(ZoneId.of("Asia/Taipei")).toLocalDate().toString()}",
                                    Modifier.testTag("reconciliation-date-${account.id}"), color = Muted, style = MaterialTheme.typography.bodySmall)
                                Text(when {
                                    check == null -> "尚未對帳"
                                    !current -> "帳本已變更，待核對"
                                    check.actualBalanceMinor != check.ledgerBalanceMinor -> "上次核對有差異，待查明"
                                    else -> "已核對相符"
                                }, Modifier.testTag("reconciliation-status-${account.id}"), color = if (check != null && current && check.actualBalanceMinor != check.ledgerBalanceMinor) Coral else Muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }, second = { slot -> Row(slot, horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { onReconcile(account) }, modifier = Modifier.testTag("reconcile-${account.id}")) { Text("對帳") }
                            var menuOpen by remember { mutableStateOf(false) }
                            Box {
                                IconButton(onClick = { menuOpen = true }, modifier = Modifier.testTag("account-more-${account.id}")) {
                                    Icon(Icons.Default.MoreVert, "${account.name}更多操作", tint = Muted)
                                }
                                DropdownMenu(menuOpen, { menuOpen = false }) {
                                    if (!account.archived && onQuickEntry != null) DropdownMenuItem(
                                        text = { Text(if (kind == AccountKind.CREDIT) "繳卡費" else "轉帳") },
                                        leadingIcon = { Icon(if (kind == AccountKind.CREDIT) Icons.Default.CreditCard else Icons.Default.SwapHoriz, null) },
                                        enabled = actionsEnabled, modifier = Modifier.testTag("account-quick-${account.id}"),
                                        onClick = { menuOpen = false; onQuickEntry(account) })
                                    DropdownMenuItem(text = { Text("編輯帳戶") }, leadingIcon = { Icon(Icons.Default.Edit, null) },
                                        modifier = Modifier.testTag("edit-account-${account.id}"),
                                        onClick = { menuOpen = false; onAccount(account) })
                                }
                            }
                        } })
                    }
                }
            }
        }
        item {
            if (snapshot.accounts.any { it.archived }) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { showArchived = !showArchived }) { Checkbox(showArchived, { showArchived = it }); Text("顯示已封存帳戶", color = Muted) }
        }
    }
}

@Composable
private fun PendingSettlementLine(day: PendingSettlement, today: java.time.LocalDate, hasUnconfirmed: Boolean) {
    val hidden = LocalAmountsHidden.current
    val net = when {
        hidden -> "待交割 ••••"
        day.netMinor.signum() < 0 -> "待扣 ${money(day.netMinor.abs())} 元"
        day.netMinor.signum() > 0 -> "待收 ${money(day.netMinor)} 元"
        else -> "收付相抵 0 元"
    }
    Text("${LedgerDates.transactionLabel(day.date, today)}　$net", color = Paper, style = MaterialTheme.typography.bodyMedium)
    val after = if (hidden) "••••" else if (hasUnconfirmed) "待確認台幣款項" else "${money(day.balanceAfterMinor)} 元"
    Text("交割後預估 $after", color = Muted, style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun AccountFundingSummary(days: List<AccountForecastDay>, onForecast: (() -> Unit)?) {
    if (days.none { it.showInDetails }) return
    val low = CashForecast.minimum(days)
    val warning = CashForecast.warning(days)
    val first = CashForecast.firstShortfall(days)
    val hidden = LocalAmountsHidden.current
    val action = if (onForecast == null) Modifier else Modifier.clickable(onClickLabel = "查看預計收付", onClick = onForecast)
    Row(Modifier.fillMaxWidth().then(action).testTag("account-funding-${low.accountId}")
        .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            val date = "${low.date.monthValue}/${low.date.dayOfMonth}"
            val amount = if (hidden) "••••" else money(low.conservativeMinor)
            Text("未來 7 天 · $date 最低保守餘額", color = Muted, style = MaterialTheme.typography.labelSmall)
            Text("NT$ $amount", color = if (low.conservativeMinor.signum() < 0) Coral else Paper, style = MaterialTheme.typography.titleSmall)
            if (warning != null) {
                val prefix = if (warning.date == low.date) "" else "${warning.date.monthValue}/${warning.date.dayOfMonth} · "
                Text(prefix + warning.status(hidden), color = warning.tint(), style = MaterialTheme.typography.bodySmall)
            }
            if (first != null && first.date < low.date)
                Text("最早不足 · ${first.date.monthValue}/${first.date.dayOfMonth}", color = Coral, style = MaterialTheme.typography.bodySmall)
            if (days.any { it.unknown })
                Text("最低餘額僅含已知款項，仍有交割待確認", color = Caution, style = MaterialTheme.typography.bodySmall)
            if (low.overdue.count > 0)
                Text("尚未扣除逾期固定支出 ${low.overdue.count} 筆", color = Caution, style = MaterialTheme.typography.bodySmall)
        }
        if (onForecast != null) Icon(Icons.Default.ChevronRight, null, tint = Muted)
    }
}
