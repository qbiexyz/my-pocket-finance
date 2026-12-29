package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.investment.QuoteStatus
import com.qbiexyz.mypocketfinance.investment.quoteStatus
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun InvestmentSheet(
    snapshot: LedgerSnapshot, busy: Boolean, feedback: String?, onClose: () -> Unit,
    onSave: (InvestmentEvent) -> Unit, onDelete: (String) -> Unit, initialSymbol: String? = null,
    initialBuyAccountId: String? = null, onRefresh: (() -> Unit)? = null,
    thresholdMinor: Long = CashForecast.DEFAULT_THRESHOLD_MINOR, initialEventId: String? = null
) {
    val today = rememberLedgerToday()
    val portfolio = remember(snapshot.investments, snapshot.accounts, snapshot.closeHistory, today) { Investments.portfolio(snapshot, today) }
    var symbol by rememberSaveable(initialSymbol) { mutableStateOf(initialSymbol) }
    // Editing a fill replaces the detail dialog. Keep its selected order with the active holding.
    var cashOrder by rememberSaveable(symbol) { mutableStateOf(false) }
    var history by rememberSaveable { mutableStateOf(false) }
    var order by rememberSaveable { mutableStateOf(HoldingOrder.MARKET_VALUE) }
    val historyState = rememberSaveableStateHolder()
    var editingId by rememberSaveable(initialBuyAccountId, initialEventId) {
        mutableStateOf(initialEventId ?: if (initialBuyAccountId != null) "" else null)
    }
    var newKind by rememberSaveable { mutableStateOf(InvestmentKind.BUY) }
    val selected = portfolio.positions.firstOrNull { it.symbol == symbol }
    val selectedAccount = remember(snapshot.investments, selected?.symbol, today) {
        // Prefer the latest dated fill, breaking same-day ties by ledger order.
        if (selected == null) null else snapshot.investments.asReversed().asSequence()
            .filter { it.symbol == selected.symbol && it.date <= today.toString() &&
                it.kind in setOf(InvestmentKind.BUY, InvestmentKind.SELL) }
            .maxByOrNull { it.date }?.let { fill -> fill.bankAccountId ?: "".takeIf { fill.us == null } }
    }
    val hide = LocalAmountsHidden.current
    fun newEvent(kind: InvestmentKind) {
        newKind = kind
        editingId = ""
    }
    when {
        editingId != null -> key(editingId) {
            InvestmentEditor(snapshot, snapshot.investments.firstOrNull { it.id == editingId },
                selected, newKind, busy, feedback, {
                    if (initialBuyAccountId != null || initialEventId != null) onClose() else editingId = null
                }, onSave, onDelete, initialAccountId = initialBuyAccountId ?: selectedAccount, thresholdMinor = thresholdMinor)
        }
        selected != null -> historyState.SaveableStateProvider("position-${selected.symbol}") {
          EditorSheet(selected.name.ifBlank { selected.symbol }, {
            if (initialSymbol != null) onClose() else symbol = null
        }, actions = { MoneyVisibilityButton("investment-detail-privacy") }) {
            val us = selected.us
            val placeholder = selected.incompleteLabel()
            Text(listOfNotNull(if (us != null) "美股" else "台股", selected.symbol, "${if (hide) "••••" else holdingShares(selected.shares)} 股")
                .joinToString(" · "), color = Muted)
            PlanningCard("investment-detail-summary") {
                if (selected.shares > 0) {
                    AveragePriceDetails(selected)
                    HorizontalDivider()
                    InvestmentDetailLine("持股市值", selected.marketValueMinor, missing = placeholder)
                    InvestmentDetailLine("未實現損益", selected.unrealizedMinor, true, placeholder)
                    ReturnRate(selected)
                }
                InvestmentDetailLine(if (us == null) "累計損益" else "含息損益（台幣）", selected.totalGainMinor, true, placeholder)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { newEvent(InvestmentKind.BUY) }, enabled = !busy,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("investment-add-selected")) { Text("買進") }
                if (selected.shares > 0L) OutlinedButton(onClick = { newEvent(InvestmentKind.SELL) }, enabled = !busy,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("investment-sell-selected")) { Text("賣出") }
            }
            PlanningCard {
                InvestmentDetailLine("剩餘持股成本", selected.costMinor, missing = placeholder)
                if (us == null) InvestmentDetailLine("每股估值", selected.priceMinor, exact = true)
                else {
                    InvestmentDetailLine("每股估值（美元）", us.priceUsdMinor, unit = "US$ ")
                    Text(if (us.usdTwdRate == null) "美元兌台幣匯率待填" else
                        "估值匯率　${if (hide) "••••" else us.usdTwdRate}",
                        color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                ValuationCaption(selected, today)
                OutlinedButton(onClick = { newEvent(InvestmentKind.QUOTE) }, enabled = !busy,
                    modifier = Modifier.testTag("investment-update-price")) { Text("更新估值") }
                ExpandableDetails("歷來損益與股息", "investment-gain-details") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        InvestmentDetailLine("已實現損益", selected.realizedMinor, true, placeholder)
                        InvestmentDetailLine(if (us == null) "實收股息" else "實收股息（台幣）", selected.dividendsMinor)
                        if (us != null) InvestmentDetailLine("美元股價損益（不含股息與費稅）", us.totalPriceGainUsdMinor, true, unit = "US$ ")
                    }
                }
                AveragePriceDetails(selected, history = true)
                ExpandableDetails("歷史損益", "investment-profit-history") {
                    HistoricalProfits(snapshot, selected.symbol, today)
                }
            }
            SectionTitle("這檔的紀錄") {
                TextButton(onClick = { newEvent(InvestmentKind.DIVIDEND) }, enabled = !busy,
                    modifier = Modifier.testTag("investment-dividend-selected")) { Icon(Icons.Default.Add, null); Text("配息") }
            }
            InvestmentHistory(snapshot, selected.symbol, cashOrder, { cashOrder = it }) { editingId = it }
          }
        }
        history -> historyState.SaveableStateProvider("investment-records") {
            EditorSheet("投資紀錄", { history = false }, actions = { MoneyVisibilityButton("investment-history-privacy") }) {
                InvestmentHistory(snapshot, null) { editingId = it }
            }
        }
        else -> historyState.SaveableStateProvider("portfolio") {
            EditorSheet("投資", onClose, actions = { MoneyVisibilityButton("investment-privacy") }) {
                val positions = portfolio.positions
                val (held, closed) = remember(positions) { positions.partition { it.shares > 0 } }
                PlanningCard("investment-summary", compact = true) {
                    PortfolioSummary(portfolio) { history = true }
                    remember(held, today) { staleValuationLabel(held, today) }?.let {
                        Text(it, Modifier.testTag("portfolio-stale"), color = Caution, style = MaterialTheme.typography.bodySmall)
                    }
                    if (onRefresh != null) MarketStatus(snapshot, held, onRefresh)
                }
                SectionTitle("持股 · ${held.size} 檔") {
                    if (held.size > 1 && !hide) HoldingOrderPicker(order) { order = it }
                    Button(onClick = { newEvent(InvestmentKind.BUY) }, enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("investment-add")) {
                        Icon(Icons.Default.Add, null)
                        Text("新增紀錄", Modifier.padding(start = 4.dp))
                    }
                }
                if (positions.isEmpty()) {
                    EmptyState("尚無持股", "新增第一筆買進，開始追蹤每檔損益。", Icons.AutoMirrored.Filled.ShowChart)
                }
                val displayOrder = if (hide) HoldingOrder.SYMBOL else order
                for (position in remember(held, displayOrder) { displayOrder.arrange(held) }) {
                    key(position.symbol) {
                        HoldingCard(position, today, showCumulative = displayOrder == HoldingOrder.GAIN) { symbol = position.symbol }
                    }
                }
                if (positions.isNotEmpty()) {
                    PlanningCard("portfolio-analysis", compact = true) {
                        HoldingsMix(portfolio)
                        YearDividends(snapshot.investments, portfolio, today)
                    }
                }
                if (closed.isNotEmpty()) {
                    val pending = closed.sumOf { it.us?.pendingCount ?: 0 }
                    val suffix = if (pending > 0) " · $pending 筆台幣待確認" else ""
                    ExpandableDetails("已清倉與無持股 · ${closed.size} 檔$suffix", "investment-sold") {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            for (position in displayOrder.arrange(closed)) {
                                HoldingCard(position, today) { symbol = position.symbol }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MarketStatus(snapshot: LedgerSnapshot, held: List<InvestmentPosition>, onRefresh: () -> Unit) {
    val context = LocalContext.current
    val markets = snapshot.investments.filter { it.kind == InvestmentKind.BUY }.map { it.us != null }.distinct().sorted()
    if (markets.isEmpty()) return
    val rows = markets.map { usMarket ->
        key(usMarket) {
            val symbols = held.filter { (it.us != null) == usMarket }.mapTo(mutableSetOf()) { it.symbol }
            val flow = remember(context, snapshot.investments, snapshot.closeHistory, symbols) {
                quoteStatus(context, snapshot, symbols, usMarket)
            }
            val status by flow.collectAsStateWithLifecycle(QuoteStatus("讀取行情狀態中", enabled = false))
            val market = if (usMarket) "美股" else "台股"
            status.copy(message = "$market · ${status.message}")
        }
    }
    // Both market workers are refreshed by the same scheduler.
    val action = rows.firstOrNull { it.enabled && it.button == "重試" }
        ?: rows.firstOrNull { it.enabled } ?: rows.first()
    QuoteStatusRow(action.copy(message = rows.joinToString("\n") { it.message }), markets.singleOrNull() == true, onRefresh)
}

@Composable
internal fun QuoteStatusRow(status: QuoteStatus, usMarket: Boolean = false, onRefresh: () -> Unit) {
    val prefix = if (usMarket) "investment-us" else "investment"
    Row(Modifier.fillMaxWidth().testTag("$prefix-quote-status"), verticalAlignment = Alignment.CenterVertically) {
        Text(status.message, Modifier.weight(1f).padding(end = 8.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onRefresh, enabled = status.enabled,
            modifier = Modifier.heightIn(min = 48.dp).testTag("$prefix-refresh")) { Text(status.button) }
    }
}

@Composable
private fun HistoricalProfits(snapshot: LedgerSnapshot, symbol: String, today: LocalDate) {
    val format = moneyFormatter()
    val precise = exactMoneyFormatter()
    val hidden = LocalAmountsHidden.current
    val closes = remember(snapshot.closeHistory.prices, symbol) {
        snapshot.closeHistory.prices.filter { it.symbol == symbol }.associateBy { it.date }
    }
    val usCloses = remember(snapshot.closeHistory.usPrices, symbol) {
        snapshot.closeHistory.usPrices.filter { it.symbol == symbol }.associateBy { it.date }
    }
    val dates = remember(closes, usCloses, snapshot.investments, today, symbol) {
        val eventDates = snapshot.investments.filter { it.symbol == symbol }.map { it.date }
        (closes.keys + usCloses.keys + eventDates).filter { it <= today.toString() }.sortedDescending()
    }
    val pageSize = 5
    var page by rememberSaveable(symbol) { mutableIntStateOf(0) }
    val lastPage = (dates.size - 1).coerceAtLeast(0) / pageSize
    val currentPage = page.coerceIn(0, lastPage)
    val pageDates = dates.drop(currentPage * pageSize).take(pageSize)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val us = snapshot.investments.any { it.symbol == symbol && it.us != null }
        Text(if (us) "累計含息損益（台幣）" else "累計含息損益", color = Muted, style = MaterialTheme.typography.labelMedium)
        key(pageDates, snapshot.investments, closes, usCloses) {
            val rows by produceState<List<Pair<String, InvestmentPosition>>?>(null, snapshot.accounts) {
                value = withContext(Dispatchers.Default) {
                    pageDates.mapNotNull { day ->
                        Investments.portfolio(snapshot, LocalDate.parse(day)).positions.find { it.symbol == symbol }?.let { day to it }
                    }
                }
            }
            val current = rows
            if (current == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else for ((date, position) in current) {
                Column(Modifier.fillMaxWidth().testTag("investment-profit-$date")) {
                    AdaptivePair(first = { slot -> Text(date, slot, color = Paper) }, second = { slot ->
                        val gain = position.totalGainMinor
                        AmountText(gain?.let(format) ?: position.incompleteLabel(), slot,
                            color = if (hidden || gain == null) Paper else balanceColor(gain), style = MaterialTheme.typography.titleMedium)
                    })
                    position.priceMinor?.let { price ->
                        val actualDay = if (position.priceDate == date) "" else " ${position.priceDate}"
                        Text("${position.priceSource}$actualDay　${precise(price)}", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    position.us?.priceUsdMinor?.let { price ->
                        val actualDay = if (position.priceDate == date) "" else " ${position.priceDate}"
                        Text("${position.priceSource}$actualDay · US$ ${precise(price)}", color = Muted,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    usCloses[date]?.takeIf { position.priceSource == "手動估值" }?.let { close ->
                        Text("同日 Market History 收盤價　US$ ${precise(close.priceUsdMinor)}", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    val official = closes[date]
                    if (official != null && position.priceSource == "手動估值") {
                        Text("同日${official.source.label}　${precise(official.priceMinor)}", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            }
        }
        if (lastPage > 0) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { page = currentPage - 1 }, enabled = currentPage > 0) { Text("較新") }
            TextButton(onClick = { page = currentPage + 1 }, enabled = currentPage < lastPage) { Text("較早") }
        }
    }
}

@Composable
internal fun InvestmentMetric(label: String, value: Long?, gain: Boolean = false, missing: String = "待估值") {
    Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
    if (value == null) Text(missing, color = Muted)
    else AmountText(moneyFormatter()(value), color = if (gain && !LocalAmountsHidden.current) balanceColor(value) else Paper)
}

internal fun InvestmentPosition.incompleteLabel() = when {
    (us?.pendingCount ?: 0) > 0 -> "待確認台幣收付"
    us?.let { it.usdTwdRate == null } == true -> "待匯率"
    else -> "待估值"
}

@Composable
private fun InvestmentDetailLine(label: String, value: Long?, gain: Boolean = false, missing: String = "待估值", unit: String = "", exact: Boolean = unit.isNotEmpty()) {
    val format = if (exact) exactMoneyFormatter() else moneyFormatter()
    AdaptivePair(first = { Text(label, it, color = Muted) }, second = {
        AmountText(value?.let { amount -> unit + format(amount) } ?: missing, it,
            color = if (gain && value != null && !LocalAmountsHidden.current) balanceColor(value) else Paper,
            style = MaterialTheme.typography.titleMedium)
    })
}

internal fun InvestmentKind.uiName() = when (this) {
    InvestmentKind.BUY -> "買進"
    InvestmentKind.SELL -> "賣出"
    InvestmentKind.DIVIDEND -> "配息"
    InvestmentKind.QUOTE -> "估值"
    InvestmentKind.DEPOSIT -> "入金"
    InvestmentKind.WITHDRAW -> "出金"
}

@Composable
private fun InvestmentHistory(
    snapshot: LedgerSnapshot, symbol: String?, byCash: Boolean = false,
    onCashOrder: (Boolean) -> Unit = {}, onEdit: (String) -> Unit
) {
    val filters = if (symbol == null) investmentFilters() else InvestmentFilter(symbol = symbol)
    val matching = remember(snapshot.investments, filters) {
        snapshot.investments.asReversed().filter(filters::matches)
    }
    val canSwitch = symbol != null && matching.any { it.kind != InvestmentKind.QUOTE }
    val cashMode = canSwitch && byCash
    if (canSwitch) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!cashMode, { onCashOrder(false) }, { Text("成交日") },
                modifier = Modifier.testTag("investment-history-trade"))
            FilterChip(cashMode, { onCashOrder(true) }, { Text("收付日") },
                modifier = Modifier.testTag("investment-history-cash"))
        }
        if (cashMode) Text("僅列交割與股息，收付日未定的紀錄排在最後。", color = Muted,
            style = MaterialTheme.typography.bodySmall)
    }
    val rows = remember(matching, cashMode) {
        if (!cashMode) matching.sortedByDescending { it.date }
        else matching.filterNot { it.kind == InvestmentKind.QUOTE }.sortedByDescending {
            if (it.awaitingTwdSettlement) it.settlementDate.orEmpty() else it.cashDate
        }
    }
    val accounts = remember(snapshot.accounts) { snapshot.accounts.associateBy { it.id } }
    val today = rememberLedgerToday()
    var limit by rememberSaveable(filters, cashMode) { mutableIntStateOf(25) }
    val format = moneyFormatter()
    val precise = exactMoneyFormatter()
    val hide = LocalAmountsHidden.current
    if (rows.isEmpty()) Text(if (snapshot.investments.isEmpty()) "尚無投資紀錄" else "沒有符合條件的紀錄", color = Muted)
    rows.take(limit).forEach { event ->
        Card(onClick = { onEdit(event.id) }, modifier = Modifier.fillMaxWidth().testTag("investment-event-${event.id}"),
            colors = CardDefaults.cardColors(containerColor = Panel)) {
            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(listOf(event.kind.uiName(), event.symbol).filter { it.isNotBlank() }.joinToString(" · "),
                        fontWeight = FontWeight.Medium)
                    val us = event.us
                    val unit = if (us == null) "" else "US$ "
                    val future = event.cashDate > today.toString()
                    val detail = when (event.kind) {
                        InvestmentKind.BUY, InvestmentKind.SELL -> "${if (hide) "••••" else holdingShares(event.shares)} 股 × $unit${precise(event.priceMinor)}"
                        InvestmentKind.QUOTE -> "每股 $unit${precise(event.priceMinor)}"
                        InvestmentKind.DIVIDEND -> (if (future) "預計 NT$ " else "實收 NT$ ") + format(event.amountMinor)
                        else -> "NT$ ${format(event.amountMinor)}"
                    }
                    val date = when {
                        !cashMode -> event.date
                        event.awaitingTwdSettlement && event.settlementDate == null -> "收付日待定"
                        event.awaitingTwdSettlement -> "預計 ${event.cashDate}"
                        else -> event.cashDate
                    }
                    Text("$date · $detail", color = Muted, style = MaterialTheme.typography.bodySmall)
                    if (us != null && event.kind == InvestmentKind.DIVIDEND) {
                        val details = listOfNotNull(
                            us.grossDividendUsdMinor?.let { "稅前 US$ ${precise(it)}" },
                            us.withholdingUsdMinor?.let { "預扣稅 US$ ${precise(it)}" }
                        )
                        if (details.isNotEmpty()) Text(details.joinToString(" · "), color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    val trade = event.kind == InvestmentKind.BUY || event.kind == InvestmentKind.SELL
                    if (trade || event.kind == InvestmentKind.DIVIDEND) {
                        val bank = event.bankAccountId?.let { accounts[it]?.name ?: "交割帳戶" } ?: "券商餘額"
                        if (trade && (event.cashDate != event.date || cashMode && event.awaitingTwdSettlement && event.settlementDate == null)) {
                            val day = when {
                                cashMode -> "成交日　${event.date}"
                                event.awaitingTwdSettlement -> "預計交割　${event.cashDate}"
                                else -> "銀行交割　${event.cashDate}"
                            }
                            Text(day, color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        val cash = when {
                            event.awaitingTwdSettlement -> "待確認台幣收付"
                            !trade -> if (future) "股息預計入帳" else "股息入帳"
                            else -> {
                                val net = Investments.settlementMinor(event)
                                val label = when {
                                    net < 0 -> if (future) "待扣" else "實扣"
                                    else -> if (future) "待收" else "實收"
                                }
                                "$label NT$ ${format(kotlin.math.abs(net))}"
                            }
                        }
                        Text("$bank · $cash", Modifier.testTag("investment-cash-line-${event.id}"),
                            color = if (event.awaitingTwdSettlement || future) Caution else Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Icon(Icons.Default.ChevronRight, "編輯紀錄", tint = Muted)
            }
        }
    }
    if (rows.size > limit) TextButton(onClick = { limit += 25 }) { Text("顯示更多紀錄") }
}
