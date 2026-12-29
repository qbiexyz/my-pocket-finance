package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.ai.*
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.planning.ReviewClock
import java.math.BigInteger
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Local-only content inside EditorSheet's single scroll container. A report changes no ledger state. */
@Composable
internal fun FinanceReviewPanel(
    snapshot: LedgerSnapshot, asOf: LocalDate, weekStart: String?, thresholdMinor: Long,
    onTransaction: (Transaction) -> Unit, onInvestment: (String) -> Unit, onForecast: () -> Unit, onReview: () -> Unit,
    reviewPeriod: MonthRange? = null, onInvestmentEvent: ((String) -> Unit)? = null
) {
    if (reviewPeriod != null && weekStart == null) {
        var periodMode by rememberSaveable(reviewPeriod.start.toString(), reviewPeriod.end.toString()) { mutableStateOf(true) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(periodMode, { periodMode = true }, { Text("所選期間") }, Modifier.testTag("review-period"))
            FilterChip(!periodMode, { periodMode = false }, { Text("今日與週報") }, Modifier.testTag("review-current"))
        }
        if (periodMode) {
            if (LocalAmountsHidden.current) Text("已隱藏金額與明細，點右上角眼睛即可查看。", color = Muted)
            else ReviewPeriod(snapshot, reviewPeriod, asOf, onTransaction)
            return
        }
    }
    val monday = FinancialAdvisor.mondayOf(asOf)
    // A deep link pins the period even if the user opens the notification on a later day.
    var pinned by rememberSaveable(weekStart) { mutableStateOf(weekStart) }
    val selected = pinned?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        ?.takeIf { it <= monday && it.year in 1..9999 && it == FinancialAdvisor.mondayOf(it) } ?: monday
    FinancialAdvisorPanel(snapshot, AiUiState(), {}, null, onTransaction, onInvestment, asOf) {
        val forecast = rememberForecast(snapshot, asOf, thresholdMinor)
        val previous = monday.minusWeeks(1)
        // Keep the rest of the page mounted when a user switches weeks.
        val weeklyResult = key(snapshot, asOf, selected) {
            produceState<Result<WeeklyDigest>?>(null) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    runCatching { FinancialAdvisor.week(snapshot, asOf, selected) }
                }
            }.value
        }
        val weekName = when (selected) { monday -> "本週"; previous -> "上週"; else -> "該週" }
        weeklyResult?.getOrNull()?.let {
            WeeklyHighlights(it, weekName, forecast?.getOrNull().orEmpty(), selected == monday,
                onForecast, onTransaction)
        }
        val weekly: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("每週收支", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                FilterChip(selected == previous, { pinned = previous.toString() }, { Text("上週") },
                    Modifier.testTag("review-previous-week"))
                FilterChip(selected == monday, { pinned = null }, { Text("本週") }, Modifier.testTag("review-this-week"))
            }
            key(selected) {
                when {
                    weeklyResult == null -> LinearProgressIndicator()
                    weeklyResult.isFailure -> Text("無法計算，請檢查帳本金額與日期。", color = Coral)
                    else -> ReviewWeek(weeklyResult.getOrThrow(), weekName, asOf, onTransaction)
                }
            }
        }
        if (weekStart != null) weekly()
        ReviewToday(snapshot, asOf, onTransaction, onReview)
        ReviewForecast(snapshot, asOf, forecast, onForecast)
        if (weekStart == null) weekly()
        ReviewMonth(snapshot, asOf, onTransaction)
        AdvisorCalculation(snapshot, selected, asOf, calculate = {
            FinanceReview.investments(snapshot, selected, minOf(asOf, selected.plusDays(6)))
        }) { week ->
            if (week != null) ReviewInvestments(week, selected, minOf(asOf, selected.plusDays(6)), onInvestment, onInvestmentEvent)
        }
    }
}

@Composable
private fun WeeklyHighlights(
    digest: WeeklyDigest, name: String, forecast: List<AccountForecastDay>, current: Boolean,
    onForecast: () -> Unit, onTransaction: (Transaction) -> Unit
) {
    val risk = if (current) CashForecast.firstShortfall(forecast) ?: CashForecast.warning(forecast) else null
    val week = digest.current
    val hasSpending = week.transactions.any { it.type != TransactionType.INCOME }
    val top = digest.topExpenses.firstOrNull()
    if (risk == null && !hasSpending) return
    ReviewBlock("review-highlights") {
        Text("${name}重點", color = Accent, style = MaterialTheme.typography.labelLarge)
        if (risk != null) {
            TextButton(onForecast, Modifier.fillMaxWidth().testTag("highlight-funding"), contentPadding = PaddingValues(0.dp)) {
                Text("${risk.date} · ${risk.status(false)}　查看預估", Modifier.weight(1f), color = risk.tint())
            }
        }
        if (hasSpending) {
            val label = if (digest.baselineAvailable)
                "淨支出較前四週同期平均${changeText(digest.changeNumerator, digest.history.size)}"
            else "淨支出 ${money(week.totals.expenseMinor)} · 同期紀錄不足"
            ExpandableDetails(label, "highlight-sources") {
                Text("${week.start} ～ ${week.end} · 僅列支出與退款", color = Muted)
                AdvisorTransactions(week.transactions.filter { it.type != TransactionType.INCOME }, onTransaction, "highlight-tx")
            }
        }
        if (top != null) {
            val gross = week.totals.grossExpenseMinor
            val concentrated = top.amountMinor > gross / 2 && gross > top.amountMinor
            ReviewExpenseRow(top, if (concentrated) "單筆占原始支出過半" else "最大一筆", "highlight-largest", onTransaction)
        }
    }
}

@Composable
private fun ReviewPeriod(
    snapshot: LedgerSnapshot, range: MonthRange, asOf: LocalDate, onTransaction: (Transaction) -> Unit
) {
    AdvisorCalculation(snapshot, range, asOf, calculate = { FinanceReview.period(snapshot, range, asOf) }) { result ->
        if (result == null) {
            Text("所選期間尚未開始，沒有已入帳的收支。", color = Muted)
            return@AdvisorCalculation
        }
        val totals = result.totals
        ReviewBlock("review-period-summary") {
            Text("${result.window.start} ～ ${result.window.end}", color = Accent, style = MaterialTheme.typography.labelLarge)
            Text("淨支出 ${money(totals.expenseMinor)}", style = MaterialTheme.typography.titleLarge)
            Text("收入 ${money(totals.incomeMinor)}　結餘 ${money(totals.netMinor)}")
            if (totals.refundMinor > 0L) Text("原始支出 ${money(totals.grossExpenseMinor)} · 退款 ${money(totals.refundMinor)}",
                color = Muted, style = MaterialTheme.typography.bodySmall)
            if (result.window.end < range.end.atEndOfMonth()) Text("截至今天，不含預登。", color = Muted)
            if (result.rows.isEmpty()) Text("這段期間沒有已入帳交易。", color = Muted)
            else ExpandableDetails("已入帳 ${result.rows.size} 筆 · 交易明細", "review-period-sources") {
                AdvisorTransactions(result.rows, onTransaction, "period-tx")
            }
        }
        if (result.categories.isNotEmpty()) ReviewBlock("review-period-categories") {
            val prior = result.previous
            Text(if (prior == null) "主要分類淨支出" else "分類淨支出變化", fontWeight = FontWeight.SemiBold)
            Text(if (prior == null) "同期紀錄不足，暫不比較。" else "與 ${prior.start} ～ ${prior.end} 比較",
                color = Muted, style = MaterialTheme.typography.bodySmall)
            result.categories.take(3).forEach { item ->
                val change = item.change?.let { " · ${changeText(it, 1)}" }.orEmpty()
                Text("${item.major}　${money(item.amount)}$change")
            }
            if (prior != null) ExpandableDetails("查看上期交易", "review-period-previous") {
                AdvisorTransactions(result.priorRows, onTransaction, "prior-tx")
            }
        }
    }
}

@Composable
private fun ReviewBlock(tag: String, body: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth().testTag(tag), shape = MaterialTheme.shapes.large, color = Panel) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp), content = body)
    }
}

@Composable
private fun ReviewToday(snapshot: LedgerSnapshot, asOf: LocalDate, onTransaction: (Transaction) -> Unit, onReview: () -> Unit) {
    AdvisorCalculation(snapshot, asOf, calculate = {
        FinancialAdvisor.day(snapshot, asOf) to reviewItems(snapshot, asOf, emptyList())
    }) { (day, reviews) ->
        ReviewBlock("review-today") {
            Text("今天 · $asOf", color = Accent, style = MaterialTheme.typography.labelLarge)
            if (day.recordCount == 0) Text("今天尚無交易紀錄")
            else {
                Text("淨支出 ${money(day.totals.expenseMinor)}　·　${day.recordCount} 筆交易",
                    style = MaterialTheme.typography.titleMedium)
                Text("收入 ${money(day.totals.incomeMinor)}　結餘 ${money(day.totals.netMinor)}",
                    color = Muted, style = MaterialTheme.typography.bodyMedium)
                day.largestExpense?.let { ReviewExpenseRow(it, "最大支出", "review-today-largest", onTransaction) }
                if (day.recordCount > 1 || day.largestExpense == null) {
                    ExpandableDetails("今日交易明細", "review-today-sources") {
                        AdvisorTransactions(day.transactions, onTransaction, "review-today-tx")
                    }
                }
            }
            if (reviews.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                TextButton(onReview, Modifier.fillMaxWidth().testTag("review-pending")) {
                    Text("待核對 ${reviews.size} 項 · ${reviews.first().label}", maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ReviewExpenseRow(tx: Transaction, prefix: String, tag: String, onTransaction: (Transaction) -> Unit) {
    TextButton({ onTransaction(tx) }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag),
        contentPadding = PaddingValues(0.dp)) {
        Text("$prefix · ${tx.title}", Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(8.dp))
        AmountText(money(tx.amountMinor), Modifier.weight(.8f).wrapContentWidth(Alignment.End),
            color = Paper, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ReviewForecast(
    snapshot: LedgerSnapshot, asOf: LocalDate, result: Result<List<AccountForecastDay>>?, onForecast: () -> Unit
) {
    if (snapshot.accounts.none { it.kind == AccountKind.BANK }) return
    OutlinedCard(onClick = onForecast, modifier = Modifier.fillMaxWidth().testTag("review-forecast")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("今日與未來 7 天 · 查看資金預估", color = Accent, style = MaterialTheme.typography.labelLarge)
            when {
                result == null -> LinearProgressIndicator()
                result.isFailure -> Text("無法預估，請核對帳本", color = Coral)
                else -> {
                    val days = result.getOrThrow()
                    val first = days.filter { it.showInDetails && it.risk > 0 }
                        .minWithOrNull(compareBy<AccountForecastDay> { it.date }.thenByDescending { it.risk })
                    val shortfall = CashForecast.firstShortfall(days)?.takeIf { it != first }
                    val worst = CashForecast.warning(days)?.takeIf {
                        first != null && (it.risk > first.risk || it.knownGapMinor > first.knownGapMinor)
                    }
                    listOfNotNull(first, shortfall ?: worst).forEach { day ->
                        val account = snapshot.accounts.find { it.id == day.accountId }?.name.orEmpty()
                        val label = if (day.date == asOf) "今天" else day.date.toString().takeLast(5).replace('-', '/')
                        Text("$label · $account　${day.status(false)}", color = day.tint(),
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    }
                    val posted = days.filter { it.postedCount > 0 }
                    if (posted.isNotEmpty()) {
                        val net = posted.sumOf { it.postedNetMinor }
                        Text("今日已列帳交割 ${posted.sumOf { it.postedCount }} 筆 · 淨額 ${money(net)}",
                            color = Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                    val items = remember(snapshot, days) { FinanceReview.preview(snapshot, days) }
                    if (items.isEmpty() && first == null && posted.isEmpty()) Text("沒有已排定的銀行收付", color = Muted)
                    // Keep the first settlement visible even when several earlier scheduled payments fill the card.
                    val firstTrade = items.indexOfFirst { it.isSettlement }
                    val preview = if (firstTrade >= 3) items.take(2) + items[firstTrade] else items.take(3)
                    preview.forEach { item ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            val whenDue = if (item.amountMinor == null) "待核對" else item.date.toString().takeLast(5).replace('-', '/')
                            Text("$whenDue · ${item.label}",
                                Modifier.weight(1f), color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.width(8.dp))
                            AmountText(item.amountMinor?.let { if (!item.isTransfer && it >= 50L) "+${money(it)}" else money(it) } ?: "待確認",
                                Modifier.weight(.65f).wrapContentWidth(Alignment.End), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (items.size > 3) Text("另有 ${items.size - 3} 筆", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** Divide only once, including just-below-half-dollar values and totals exceeding Long. */
private fun changeText(numerator: BigInteger, count: Int): String {
    if (numerator.signum() == 0) return "持平"
    val direction = if (numerator.signum() > 0) "多" else "少"
    val amount = if (numerator.abs() < (count * 100).toBigInteger()) "不到 1 元"
        else TwdDisplay.average(numerator.abs(), count)
    return direction + amount
}

@Composable
private fun ReviewWeek(
    digest: WeeklyDigest, name: String, asOf: LocalDate, onTransaction: (Transaction) -> Unit
) {
    val week = digest.current
    val cutoff = remember(digest, asOf) {
        if (week.end == asOf) LocalTime.now(ReviewClock.zone).format(DateTimeFormatter.ofPattern("HH:mm"))
        else null
    }
    ReviewBlock("review-week") {
        Text("${week.start} ～ ${week.end}" + if (cutoff == null) "" else " · 截至 $cutoff",
            color = Muted, style = MaterialTheme.typography.labelLarge, modifier = Modifier.testTag("review-week-period"))
        Text("${name}淨支出 ${money(week.totals.expenseMinor)}", Modifier.testTag("advisor-weekly-result"),
            style = MaterialTheme.typography.titleLarge)
        Text("收入 ${money(week.totals.incomeMinor)}　結餘 ${money(week.totals.netMinor)}",
            style = MaterialTheme.typography.bodyMedium)
        if (week.totals.refundMinor > 0) Text("原始支出 ${money(week.totals.grossExpenseMinor)} · 退款 ${money(week.totals.refundMinor)}",
            color = Muted, style = MaterialTheme.typography.bodySmall)
        if (week.transactions.none { it.type != TransactionType.INCOME }) {
            Text("這段期間尚無支出或退款紀錄", color = Muted)
        } else if (digest.baselineAvailable) {
            val n = digest.history.size
            val average = TwdDisplay.average(digest.previousTotal, n)
            Text("較前四週同期平均 $average　${changeText(digest.changeNumerator, n)}", color = Accent,
                style = MaterialTheme.typography.bodyMedium)
            listOfNotNull(digest.largestIncrease, digest.largestDecrease).forEach { item ->
                Text("${item.major} ${changeText(item.changeNumerator, n)} · $name ${money(item.current)}",
                    color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
        } else Text("前四週同期的支出紀錄不足，暫不比較。", color = Muted, style = MaterialTheme.typography.bodySmall)
        val top = digest.topExpenses
        if (top.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            Text("最大 ${top.size} 筆原始支出", style = MaterialTheme.typography.labelMedium, color = Muted)
            top.forEach { ReviewExpenseRow(it, it.date.takeLast(5).replace('-', '/'), "review-top-${it.id}", onTransaction) }
        }
        if (week.transactions.isNotEmpty()) ExpandableDetails("${name}明細與比較來源", "advisor-sources") {
            AdvisorTransactions(week.transactions, onTransaction)
            if (digest.baselineAvailable) digest.history.forEach {
                ExpandableDetails("${it.start}～${it.end} · 淨支出 ${money(it.totals.expenseMinor)}", "advisor-week-${it.start}") {
                    AdvisorTransactions(it.transactions, onTransaction)
                }
            }
        }
    }
}

@Composable
private fun ReviewMonth(snapshot: LedgerSnapshot, asOf: LocalDate, onTransaction: (Transaction) -> Unit) {
    ReviewBlock("review-month") {
        Text("本月概況", color = Accent, style = MaterialTheme.typography.labelLarge)
        if (snapshot.accounts.any { it.kind == AccountKind.BANK }) {
            AdvisorCalculation(snapshot, asOf, calculate = { FinancialAdvisor.cash(snapshot, asOf, 0, null, null) }) {
                val label = if (it.unknownSettlements == 0) "月底預估銀行餘額" else "月底已知收付後餘額"
                Text("$label ${money(it.projected)}", Modifier.testTag("review-month-balance"),
                    style = MaterialTheme.typography.titleMedium)
                PendingIncomeNote(it)
                Text(if (it.unknownSettlements == 0) "含預計固定收支，未含尚未記錄的日常開支。"
                    else "另有 ${it.unknownSettlements} 筆交割金額待確認，未計入。",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        AdvisorCalculation(snapshot, asOf, calculate = { FinanceReview.month(snapshot, asOf) }) { focus ->
            if (focus == null) Text("本月尚無支出", color = Muted)
            else {
                val remaining = focus.total - focus.amount
                val pct = String.format(Locale.TAIWAN, "%.1f%%", focus.amount.toDouble() / focus.total * 100)
                Text("${focus.category}占本月原始支出 $pct，其他分類合計 ${money(remaining)}。",
                    style = MaterialTheme.typography.bodyMedium)
                if (focus.priorCategoryTotal != null && focus.priorOtherTotal != null) {
                    val main = changeText(focus.amount.toBigInteger() * 3.toBigInteger() - requireNotNull(focus.priorCategoryTotal), 3)
                    val others = changeText(remaining.toBigInteger() * 3.toBigInteger() - requireNotNull(focus.priorOtherTotal), 3)
                    Text("較前三個月同期平均，${focus.category}$main，其他分類$others。", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                ExpandableDetails("本月原始支出 ${money(focus.total)} · 查看明細", "review-month-sources") {
                    AdvisorCalculation(snapshot, asOf, calculate = {
                        val period = asOf.withDayOfMonth(1).toString()..asOf.toString()
                        snapshot.transactions.filter { it.type == TransactionType.EXPENSE && it.date in period }
                            .sortedByDescending { it.amountMinor }
                    }) { AdvisorTransactions(it, onTransaction, "review-month-tx") }
                }
            }
        }
    }
}

@Composable
private fun ReviewInvestments(week: InvestmentWeek, start: LocalDate, end: LocalDate, onInvestment: (String) -> Unit, onEvent: ((String) -> Unit)?) {
    ReviewBlock("review-investments") {
        Text("投資週報 · $start ～ $end", color = Accent, style = MaterialTheme.typography.labelLarge)
        Text("買進 ${week.buys} 筆 · 賣出 ${week.sells} 筆 · 實收股息 ${money(week.dividends)}",
            style = MaterialTheme.typography.bodyMedium)
        Text("銀行交割淨額 ${money(week.settlements)}" + if (week.unknownSettlements > 0) " · 另有 ${week.unknownSettlements} 筆待確認" else "")
        if (week.sells > 0) Text("已實現損益 " + (week.realized?.let { money(it) } ?: "交割成本待確認"))
        ExpandableDetails("依成交日看買賣，依收付日看交割與股息", "review-investment-details") {
            week.events.forEach { event ->
                val pending = event.awaitingTwdSettlement
                val amount = if (pending) "台幣待確認" else money(Investments.settlementMinor(event))
                val cash = if (event.cashDate != event.date) " · ${event.cashDate} 交割" else ""
                TextButton({ onEvent?.invoke(event.id) ?: onInvestment(event.symbol) }, Modifier.fillMaxWidth().testTag("review-investment-${event.id}")) {
                    Text("${event.date} · ${event.symbol} ${investmentKindLabel(event.kind)} $amount$cash")
                }
            }
        }
    }
}
