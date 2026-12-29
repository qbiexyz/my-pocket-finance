@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.time.YearMonth

internal fun periodLabel(period: MonthRange): String = if (period.start == period.end) "${period.start.year} 年 ${period.start.monthValue} 月"
    else "${period.start} ～ ${period.end}"

@Composable
internal fun OverviewScreen(
    snapshot: LedgerSnapshot, month: YearMonth, onMonth: (YearMonth) -> Unit,
    onCreateAccount: () -> Unit, onSetup: () -> Unit,
    onCategory: (String, String?, MonthRange) -> Unit,
    onAi: (MonthRange) -> Unit = {},
    onWeekly: ((MonthRange?) -> Unit)? = null,
    thresholdMinor: Long = CashForecast.DEFAULT_THRESHOLD_MINOR,
    onReview: ((ReviewItem) -> Unit)? = null,
    onForecast: (() -> Unit)? = null,
    onEntryExpanded: (Boolean) -> Unit = {},
    onTotals: ((TransactionType, MonthRange) -> Unit)? = null,
    onTrendMonth: ((YearMonth) -> Unit)? = null
) {
    val hidden = LocalAmountsHidden.current
    var custom by rememberSaveable { mutableStateOf(false) }
    var start by rememberSaveable { mutableStateOf(month.toString()) }
    var end by rememberSaveable { mutableStateOf(month.toString()) }
    var rangeDialog by rememberSaveable { mutableStateOf(false) }
    val period = if (custom) MonthRange(YearMonth.parse(start), YearMonth.parse(end)) else MonthRange(month)
    val currentDate = rememberLedgerToday()
    val reviewPeriod = period.takeIf { custom || month != YearMonth.from(currentDate) }
    val recorded = remember(snapshot, currentDate) {
        val cutoff = currentDate.toString()
        if (snapshot.transactions.none { it.date > cutoff }) snapshot
        else snapshot.copy(transactions = snapshot.transactions.filter { it.date <= cutoff })
    }
    val index = if (snapshot.transactions.size + snapshot.investments.size < 150) {
        remember(snapshot, currentDate) { runCatching { OverviewIndex(snapshot, currentDate) } }
    } else {
        val loaded = remember(snapshot, currentDate) { mutableStateOf<Result<OverviewIndex>?>(null) }
        LaunchedEffect(loaded) {
            loaded.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                runCatching { OverviewIndex(snapshot, currentDate) }
            }
        }
        loaded.value
    }
    val result = remember(index, period) { index?.mapCatching { it.summary(period) } }
    val withFuture = remember(index, period) {
        val cutoff = currentDate.toString()
        if (snapshot.transactions.any { it.date > cutoff && period.contains(it.date) })
            index?.mapCatching { it.summary(period, includeFuture = true) }?.getOrNull() else null
    }
    val forecast = if (onReview != null || onForecast != null) rememberForecast(snapshot, currentDate, thresholdMinor) else null
    // The funding card already opens all warnings. Other checks still link to their own editors.
    val reviewDays = if (onForecast == null) forecast?.getOrNull().orEmpty() else emptyList()
    val showFunding = forecast?.isFailure == true || CashForecast.warning(forecast?.getOrNull().orEmpty()) != null
    val pendingReviews by produceState<List<ReviewItem>?>(null, snapshot, currentDate, reviewDays, onReview != null) {
        value = if (onReview == null) emptyList() else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            reviewItems(snapshot, currentDate, reviewDays)
        }
    }
    var showReviews by rememberSaveable { mutableStateOf(false) }
    val reviews = pendingReviews.orEmpty()
    LaunchedEffect(pendingReviews) {
        if (pendingReviews?.isEmpty() == true) showReviews = false
    }
    if (showReviews && onReview != null && reviews.isNotEmpty()) {
        // Keep the review sheet under its editor. On return the snapshot supplies the remaining items.
        ReviewSheet(reviews, { showReviews = false }, onReview)
    }
    var showWorth by rememberSaveable { mutableStateOf(false) }
    if (showWorth) NetWorthTrendSheet(snapshot, currentDate) { showWorth = false }
    if (rangeDialog) MonthRangeDialog(period, { rangeDialog = false }) {
        start = it.start.toString(); end = it.end.toString(); custom = true; rangeDialog = false
    }
    Box {
        val format = moneyFormatter()
        val listState = rememberLazyListState()
        LazyColumn(Modifier.testTag("overview-list").transactionScroll(listState, onEntryExpanded), state = listState, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("總覽", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (onWeekly != null && snapshot.accounts.isEmpty()) TextButton(onClick = { onWeekly(reviewPeriod) }, modifier = Modifier.testTag("local-tools")) { Text("財務回顧") }
                    TextButton(onClick = { onAi(period) }, modifier = Modifier.testTag("overview-ai")) { Text("AI 助手") }
                    MoneyVisibilityButton("overview-privacy")
                }
            }
            if (snapshot.accounts.isEmpty()) item(key = "welcome") {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = onCreateAccount, modifier = Modifier.fillMaxWidth().testTag("first-account")) {
                        Icon(Icons.Default.Add, null)
                        Text("建立第一個帳戶")
                    }
                    TextButton(onClick = onSetup, modifier = Modifier.fillMaxWidth().testTag("first-restore")) {
                        Text("從備份還原")
                    }
                }
            } else item(key = "assets") { CurrentAssetsCard(snapshot, onNetWorth = { showWorth = true }) }
            if (reviews.isNotEmpty() || showFunding) item(key = "attention") {
                Column(Modifier.fillMaxWidth().animateContentSize(tween(MOTION_MS))) {
                    if (onForecast != null && showFunding) ForecastButton(snapshot, forecast, true, onForecast)
                    if (reviews.isNotEmpty()) {
                        TextButton(onClick = { showReviews = true }, modifier = Modifier.fillMaxWidth().testTag("review-list")) {
                            Icon(Icons.AutoMirrored.Filled.FactCheck, null)
                            Spacer(Modifier.width(8.dp))
                            Text("待核對 ${reviews.size} 項", Modifier.weight(1f))
                            Icon(Icons.Default.ChevronRight, null)
                        }
                    }
                }
            }
            item(key = "period") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    if (custom) {
                        Box(Modifier.weight(1f)) { MonthRangeButton(period, { rangeDialog = true }, "overview-period") }
                        TextButton(onClick = { custom = false }, modifier = Modifier.testTag("overview-single")) { Text("回單月") }
                    } else {
                        Box(Modifier.weight(1f).testTag("overview-single").semantics { selected = true }) { MonthSelector(month, onMonth) }
                        IconButton(onClick = { rangeDialog = true }, modifier = Modifier.testTag("overview-custom")) {
                            Icon(Icons.Default.DateRange, "自訂月份區間", tint = Accent)
                        }
                    }
                }
            }
            item(key = "summary") {
                Card(Modifier.fillMaxWidth().testTag("overview-summary").horizontalAction(!custom) { moveMonth(month, it, onMonth) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (custom) "所選期間結餘" else if (month == YearMonth.from(currentDate)) "本月結餘" else "所選月份結餘", style = MaterialTheme.typography.labelLarge, color = Muted)
                        if (result == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else result.fold(onSuccess = { summary ->
                            val net = summary.incomeMinor.toBigInteger() - summary.expenseMinor.toBigInteger()
                            AmountText(if (hidden) "NT$ ••••" else "NT$ ${money(net)}",
                                color = balanceColor(net.signum().toLong()), style = MaterialTheme.typography.headlineLarge)
                            AdaptivePair(equal = true, first = { slot ->
                                MoneyStat("收入", summary.incomeMinor, slot.testTag("overview-income")
                                    .clickable(enabled = onTotals != null, onClickLabel = "查看收入明細") { onTotals?.invoke(TransactionType.INCOME, period) }
                                    .heightIn(min = 52.dp), Mint, onTotals != null)
                            }, second = { slot ->
                                MoneyStat(if (summary.refundMinor > 0) "淨支出" else "支出", summary.expenseMinor,
                                    slot.testTag("overview-expense").clickable(enabled = onTotals != null, onClickLabel = "查看支出與退款") {
                                        onTotals?.invoke(TransactionType.EXPENSE, period)
                                    }.heightIn(min = 52.dp), Coral, onTotals != null)
                            })
                            withFuture?.let { planned ->
                                val balance = planned.incomeMinor.toBigInteger() - planned.expenseMinor.toBigInteger()
                                Text("以上截至今日 · 含預登後結餘 " + if (hidden) "••••" else "NT$ ${money(balance)}",
                                    color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                            if (!custom && month <= YearMonth.from(currentDate)) {
                                val days = if (month == YearMonth.from(currentDate)) currentDate.dayOfMonth else month.lengthOfMonth()
                                val average = if (hidden) "••••" else averageTwd(summary.expenseMinor, days)
                                Text("日均淨支出 $average · 已過 $days 天", color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                            if (summary.refundMinor > 0) Text("原始支出 ${format(summary.grossExpenseMinor)} · 退款 ${format(summary.refundMinor)}", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }, onFailure = { Text("加總超出可顯示範圍", color = Coral) })
                        if (!custom) {
                            val comparison = remember(recorded, month, currentDate) {
                                if (month > YearMonth.from(currentDate)) null
                                else runCatching { LedgerInsights.comparison(recorded, month.toString(), currentDate) }.getOrNull()
                            }
                            if (comparison?.previousAvailable == true) {
                                HorizontalDivider(color = Muted.copy(alpha = .3f))
                                Column(Modifier.testTag("overview-comparison"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    val days = minOf(comparison.elapsedDays, month.minusMonths(1).lengthOfMonth())
                                    Text(if (comparison.partialMonth) "與上月 1–$days 日相比" else "與上月相比", style = MaterialTheme.typography.labelMedium, color = Muted)
                                    Text(if (hidden) "收入 •••• · 支出 ••••"
                                        else comparisonText(comparison.incomeChangeMinor, true) + " · " +
                                            comparisonText(comparison.expenseChangeMinor, false),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            } else if (month <= YearMonth.from(currentDate) && comparison != null) {
                                Text("前期紀錄不足，暫不比較", color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
            if (onWeekly != null && snapshot.accounts.isNotEmpty()) item(key = "today") {
                DailyReviewLink(snapshot, currentDate, reviewPeriod) { onWeekly(reviewPeriod) }
            }
            item(key = "expenses") {
                result?.fold(onSuccess = { summary ->
                    ExpenseDonut(recorded, summary, period, onCategory)
                }, onFailure = { Text("無法計算支出，請縮小月份區間。", color = Coral) })
            }
            item(key = "trend") { OverviewTrend(recorded, YearMonth.from(currentDate), onTrendMonth, index?.getOrNull()) }

        }
    }
}

internal fun comparisonText(value: Long, income: Boolean): String {
    if (value == 0L) return if (income) "收入持平" else "支出持平"
    val delta = value.toBigInteger().abs()
    val direction = if (value > 0) "增加" else "減少"
    val amount = if (delta < 100.toBigInteger()) "不到 1 元" else "${money(delta)} 元"
    return (if (income) "收入" else "支出") + direction + " " + amount
}

@Composable
private fun DailyReviewLink(snapshot: LedgerSnapshot, today: java.time.LocalDate, period: MonthRange?, open: () -> Unit) {
    val digest by produceState<com.qbiexyz.mypocketfinance.ai.DailyDigest?>(null, snapshot, today, period) {
        value = null
        if (period != null) return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching { com.qbiexyz.mypocketfinance.ai.FinancialAdvisor.day(snapshot, today) }.getOrNull()
        }
    }
    val format = moneyFormatter()
    Surface(onClick = open, modifier = Modifier.fillMaxWidth().testTag("local-tools"),
        shape = RoundedCornerShape(16.dp), color = Accent.copy(alpha = .08f)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp).animateContentSize(tween(MOTION_MS)),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.Insights, null, tint = Accent)
            Column(Modifier.weight(1f)) {
                Text("財務回顧", fontWeight = FontWeight.SemiBold)
                val caption = if (period != null) "${periodLabel(period)} · 查看期間收支" else digest?.let { day ->
                    if (day.recordCount == 0) "今日尚無紀錄 · 查看週報"
                    else "今日 ${day.recordCount} 筆 · 淨支出 ${format(day.totals.expenseMinor)}"
                } ?: "查看今日摘要與週報"
                Text(caption, style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.testTag("daily-summary"))
            }
            Icon(Icons.Default.ChevronRight, null, tint = Muted)
        }
    }
}

@Composable
internal fun MonthRangeButton(period: MonthRange, onClick: () -> Unit, tag: String) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Icon(Icons.Default.DateRange, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
        Text(periodLabel(period)); Icon(Icons.Default.ExpandMore, null, Modifier.size(18.dp))
    }
}

@Composable
internal fun MonthRangeDialog(initial: MonthRange, onDismiss: () -> Unit, onSave: (MonthRange) -> Unit) {
    var startText by rememberSaveable { mutableStateOf(initial.start.toString()) }
    var endText by rememberSaveable { mutableStateOf(initial.end.toString()) }
    val start = YearMonth.parse(startText)
    val end = YearMonth.parse(endText)
    AlertDialog(onDismissRequest = onDismiss, title = { Text("月份區間") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("起始月份", color = Muted)
            Box(Modifier.testTag("range-start")) { MonthSelector(start, { startText = it.toString() }, "start-") }
            Text("結束月份", color = Muted)
            Box(Modifier.testTag("range-end")) { MonthSelector(end, { endText = it.toString() }, "end-") }
            if (start > end) Text("起始月份不可晚於結束月份", color = Coral, modifier = Modifier.testTag("range-error"))
        }
    }, confirmButton = {
        TextButton(onClick = { onSave(MonthRange(start, end)) }, enabled = start <= end, modifier = Modifier.testTag("apply-range")) { Text("套用") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}

@Composable
internal fun OverviewTrend(snapshot: LedgerSnapshot, current: YearMonth, onMonth: ((YearMonth) -> Unit)? = null, index: OverviewIndex? = null) {
    val format = moneyFormatter()
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("display_preferences", android.content.Context.MODE_PRIVATE) }
    var expanded by rememberSaveable { mutableStateOf(prefs.getBoolean("cashflow_expanded", false)) }
    fun expand(value: Boolean) {
        expanded = value
        prefs.edit { putBoolean("cashflow_expanded", value) }
    }
    var mode by rememberSaveable { mutableStateOf(TrendWindow.SIX_MONTHS.name) }
    var start by rememberSaveable { mutableStateOf(current.minusMonths(5).coerceAtLeast(YearMonth.of(1, 1)).toString()) }
    var end by rememberSaveable { mutableStateOf(current.toString()) }
    var dialog by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val window = TrendWindow.valueOf(mode)
    val period = window.period(current, MonthRange(YearMonth.parse(start), YearMonth.parse(end)))
    val result = if (expanded) remember(snapshot, period) { runCatching { OverviewReports.trend(snapshot, period) } } else null
    var selected by rememberSaveable(period.start.toString(), period.end.toString()) { mutableStateOf(period.end.toString()) }
    if (dialog) MonthRangeDialog(period, { dialog = false }) { start = it.start.toString(); end = it.end.toString(); mode = TrendWindow.CUSTOM.name; dialog = false }
    Card(Modifier.fillMaxWidth().testTag("cashflow-history").animateContentSize(tween(MOTION_MS)), colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 48.dp).testTag("trend-collapse")
                    .clickable { expand(!expanded) }, verticalAlignment = Alignment.CenterVertically) {
                    Text("收支趨勢", fontWeight = FontWeight.SemiBold)
                    DisclosureArrow(expanded, if (expanded) "收合趨勢" else "展開趨勢")
                }
                Box {
                    TextButton(onClick = { menu = true }, modifier = Modifier.testTag("trend-window")) { Text(window.label); Icon(Icons.Default.ExpandMore, null, Modifier.size(18.dp)) }
                    DropdownMenu(menu, { menu = false }) {
                        TrendWindow.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) }, onClick = { menu = false; expand(true); if (option == TrendWindow.CUSTOM) dialog = true else mode = option.name }, modifier = Modifier.testTag("trend-${option.name}"))
                        }
                    }
                }
            }
            if (expanded && (window == TrendWindow.THIS_YEAR || window == TrendWindow.YEAR)) {
                val totals = remember(snapshot, period, index) { runCatching { index?.summary(period) ?: OverviewReports.summary(snapshot, period) }.getOrNull() }
                if (totals != null) Text("收入 ${format(totals.incomeMinor)} · 淨支出 ${format(totals.expenseMinor)}",
                    modifier = Modifier.testTag("annual-totals"), style = MaterialTheme.typography.bodyMedium)
            }
            if (result != null) {
                Text(periodLabel(period), color = Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.testTag("trend-period"))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("● 收入", color = Mint, style = MaterialTheme.typography.labelMedium)
                    Text("● 淨支出", color = Coral, style = MaterialTheme.typography.labelMedium)
                }
                result.fold(onSuccess = { months ->
                    val max = months.maxOfOrNull { maxOf(it.incomeMinor.toDouble(), kotlin.math.abs(it.expenseMinor.toDouble())) }?.coerceAtLeast(1.0) ?: 1.0
                    val negative = months.any { it.expenseMinor < 0 }
                    val halfHeight = if (negative) 60f else 120f
                    if (negative) Text("零線以下代表退款多於支出。", color = Muted, style = MaterialTheme.typography.labelSmall)
                    @Composable fun Bar(flow: MonthlyCashFlow, modifier: Modifier) {
                        val active = selected == flow.month
                        val highlight by animateColorAsState(if (active) Accent.copy(alpha = .13f) else Color.Transparent,
                            tween(MOTION_MS), label = "trend month")
                        Column(modifier.height(158.dp).background(highlight, RoundedCornerShape(8.dp))
                            .clickable(onClickLabel = if (onMonth != null) "查看當月交易" else "選取月份") {
                                selected = flow.month
                                onMonth?.invoke(YearMonth.parse(flow.month))
                            }.semantics(mergeDescendants = true) {
                            this.selected = active
                            contentDescription = "${flow.month}，收入 ${format(flow.incomeMinor)}，支出 ${format(flow.expenseMinor)}"
                        }.testTag("trend-bar-${flow.month}"), horizontalAlignment = Alignment.CenterHorizontally) {
                            Column(Modifier.weight(1f).fillMaxWidth()) {
                                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
                                    Box(Modifier.weight(1f).height((halfHeight * flow.incomeMinor.toDouble() / max).toFloat().dp).background(Mint, RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)))
                                    Box(Modifier.weight(1f).height((halfHeight * flow.expenseMinor.toDouble().coerceAtLeast(0.0) / max).toFloat().dp).background(Coral, RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)))
                                }
                                if (negative) {
                                    HorizontalDivider(color = Muted.copy(alpha = .5f))
                                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Spacer(Modifier.weight(1f))
                                        Box(Modifier.weight(1f).height((halfHeight * (-flow.expenseMinor.toDouble()).coerceAtLeast(0.0) / max).toFloat().dp).background(Coral, RoundedCornerShape(bottomStart = 4.dp, bottomEnd = 4.dp)))
                                    }
                                }
                            }
                            Text(if (months.size <= 12) flow.month.takeLast(2) else "${flow.month.take(4).takeLast(2)}/${flow.month.takeLast(2)}", Modifier.padding(top = 8.dp), color = if (active) Accent else Muted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (months.size <= 6 && LocalDensity.current.fontScale < 1.3f) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        months.forEach { Bar(it, Modifier.weight(1f)) }
                    } else key(period) {
                        val timeline = rememberLazyListState(initialFirstVisibleItemIndex = months.lastIndex.coerceAtLeast(0))
                        LazyRow(Modifier.fillMaxWidth().testTag("trend-chart"), state = timeline, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(months, key = { it.month }) { Bar(it, Modifier.width(52.dp)) }
                        }
                    }
                    months.find { it.month == selected }?.let {
                        Text("${it.month} · 收入 ${format(it.incomeMinor)} · 支出 ${format(it.expenseMinor)}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("trend-selected"))
                        if (onMonth != null) Text("點月份查看當月交易", color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                }, onFailure = { Text("無法計算收支趨勢，請縮小月份區間。", color = Coral) })
            }
        }
    }
}
