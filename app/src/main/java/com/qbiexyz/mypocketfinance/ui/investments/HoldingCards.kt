package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.InvestmentPosition
import com.qbiexyz.mypocketfinance.core.Portfolio
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

/** Preserve all calculated decimals. Display rounding is never fed back to the ledger. */
internal fun holdingPrice(value: BigDecimal): String {
    val stripped = value.stripTrailingZeros()
    return NumberFormat.getNumberInstance(Locale.TAIWAN).apply {
        maximumFractionDigits = stripped.scale().coerceAtLeast(0)
        isGroupingUsed = true
    }.format(stripped)
}

internal fun holdingShares(value: Number): String = NumberFormat.getIntegerInstance(Locale.TAIWAN).format(value)

internal fun InvestmentPosition.valuationDates(): String {
    val rateDate = us?.rateDate
    return listOfNotNull(
        priceDate?.let { if (it == rateDate) "估值與匯率 $it" else "估值 $it" },
        rateDate?.takeUnless { it == priceDate }?.let { "匯率 $it" },
        priceSource?.takeUnless { it == "成交價" && shares > 0L }
    ).joinToString(" · ")
}

private fun InvestmentPosition.oldestValuationDate() = listOfNotNull(priceDate, us?.rateDate).minOrNull()

internal fun staleValuationLabel(held: List<InvestmentPosition>, asOf: java.time.LocalDate): String? {
    val cutoff = asOf.minusDays(7).toString()
    val stale = held.asSequence().filter { it.shares > 0L }.mapNotNull { it.oldestValuationDate() }
        .filter { it <= cutoff }.toList()
    if (stale.isEmpty()) return null
    return "${stale.size} 檔估值或匯率已達 7 天，最早 ${stale.min()}"
}

internal fun InvestmentPosition.valuationNotice(asOf: java.time.LocalDate): String? {
    if (shares <= 0L) return null
    val details = us
    if (marketValueMinor == null) return when {
        details != null && details.usdTwdRate == null && details.priceUsdMinor != null -> "缺美元兌台幣匯率"
        else -> "缺估值或匯率"
    }
    if (priceSource == "成交價") return "暫用成交價估算"
    val oldest = oldestValuationDate() ?: return null
    val age = asOf.toEpochDay() - java.time.LocalDate.parse(oldest).toEpochDay()
    if (age < 7) return null
    val kind = when {
        us?.rateDate == oldest && priceDate == oldest -> "估值與匯率"
        us?.rateDate == oldest -> "匯率"
        else -> "估值"
    }
    return "${kind}距今 $age 天"
}

@Composable
internal fun ValuationCaption(position: InvestmentPosition, asOf: java.time.LocalDate) {
    val notice = position.valuationNotice(asOf)
    val dates = position.valuationDates()
    val label = listOfNotNull(notice, dates.takeIf { it.isNotBlank() }).joinToString(" · ")
    if (label.isNotEmpty()) Text(label, color = if (notice == null) Muted else Caution, style = MaterialTheme.typography.bodySmall)
}

internal enum class HoldingOrder(val title: String) {
    MARKET_VALUE("市值由高到低"), GAIN("含息損益由高到低"), RETURN("未實現報酬率由高到低"), SYMBOL("代號順序");

    fun arrange(rows: List<InvestmentPosition>): List<InvestmentPosition> {
        val order: Comparator<InvestmentPosition> = when (this) {
            MARKET_VALUE -> compareByDescending<InvestmentPosition> { it.marketValueMinor }
            GAIN -> compareByDescending { it.totalGainMinor }
            RETURN -> compareByDescending { it.stats.returnPercent }
            SYMBOL -> compareBy { it.symbol }
        }
        return rows.sortedWith(order.thenBy { it.symbol })
    }
}

@Composable
internal fun HoldingOrderPicker(order: HoldingOrder, select: (HoldingOrder) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton({ expanded = true }, Modifier.testTag("holding-order")) {
            Icon(Icons.AutoMirrored.Filled.Sort, "持股排序 · ${order.title}")
        }
        DropdownMenu(expanded, { expanded = false }) {
            HoldingOrder.entries.forEach { option ->
                DropdownMenuItem(text = { Text(option.title, color = if (option == order) Accent else Paper) },
                    onClick = { select(option); expanded = false })
            }
        }
    }
}

@Composable
internal fun PortfolioSummary(portfolio: Portfolio, onHistory: () -> Unit) {
    val format = moneyFormatter()
    val hidden = LocalAmountsHidden.current
    val positions = portfolio.positions
    val total = remember(positions) {
        if (positions.any { it.totalGainMinor == null }) null
        else positions.sumOf { requireNotNull(it.totalGainMinor).toBigInteger() }
    }
    val incomplete = if (positions.any { (it.us?.pendingCount ?: 0) > 0 }) "待確認台幣收付" else "待估值"
    val current = remember(positions) { currentHoldingsReturn(positions) }
    AdaptivePair(equal = true, first = { slot ->
        Column(slot) { InvestmentMetric("投資總值（台幣）", portfolio.totalValueMinor) }
    }, second = { slot ->
        Column(slot) {
            Text("累計含息損益", color = Muted, style = MaterialTheme.typography.labelMedium)
            val gain = if (hidden) "••••" else total?.let { money(it) } ?: incomplete
            AmountText(gain, color = if (hidden || total == null) Paper else balanceColor(total.signum().toLong()))
        }
    })
    if (positions.any { it.shares > 0 }) {
        val value = when {
            hidden -> "••••"
            current == null -> incomplete
            else -> "NT$ ${money(current.gain)}" + (current.percent?.let { "　${it.toPlainString()}%" } ?: "")
        }
        Text("未實現損益　$value", Modifier.testTag("portfolio-unrealized"),
            color = if (hidden || current == null) Muted else balanceColor(current.gain.signum().toLong()),
            style = MaterialTheme.typography.bodyMedium)
    }
    AdaptivePair(first = { slot ->
        Column(slot) {
            Text("持股市值 ${portfolio.securitiesValueMinor?.let(format) ?: "待估值"}", color = Muted, style = MaterialTheme.typography.bodySmall)
            Text("券商現金 ${format(portfolio.brokerCashMinor)}", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }, second = { slot ->
        TextButton(onClick = onHistory, modifier = slot.heightIn(min = 48.dp).testTag("investment-history")) {
            Text("全部紀錄")
            Icon(Icons.Default.ChevronRight, null)
        }
    })
}

internal data class HoldingsReturn(val gain: java.math.BigInteger, val percent: BigDecimal?)

/** Weight by open cost, never by the number of holdings. An unknown basis is not a zero cost. */
internal fun currentHoldingsReturn(positions: List<InvestmentPosition>): HoldingsReturn? {
    val held = positions.filter { it.shares > 0 }
    if (held.isEmpty() || held.any { it.costMinor == null || it.unrealizedMinor == null }) return null
    val cost = held.sumOf { requireNotNull(it.costMinor).toBigInteger() }
    val gain = held.sumOf { requireNotNull(it.unrealizedMinor).toBigInteger() }
    val percent = if (cost.signum() <= 0) null else gain.toBigDecimal().movePointRight(2)
        .divide(cost.toBigDecimal(), 2, RoundingMode.HALF_UP)
    return HoldingsReturn(gain, percent)
}

@Composable
internal fun HoldingCard(p: InvestmentPosition, asOf: java.time.LocalDate, showCumulative: Boolean = false, onClick: () -> Unit) {
    val hidden = LocalAmountsHidden.current
    val unit = if (p.us == null) "NT$" else "US$"
    val caption = listOf(p.symbol, p.name).filter { it.isNotBlank() }.distinct().joinToString(" · ")
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag("holding-${p.symbol}"),
        colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(caption, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                Icon(Icons.Default.ChevronRight, "查看 ${p.symbol} 明細", tint = Muted)
            }
            if (p.shares > 0L) {
                val qty = if (hidden) "••••" else holdingShares(p.shares)
                val avg = if (hidden) "••••" else p.stats.avgPrice?.let(::holdingPrice) ?: "—"
                val market = if (p.us == null) "台股" else "美股"
                Text("$market · $qty 股 · 成交均價 $unit $avg", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            AdaptivePair(equal = true, first = { slot -> Column(slot) { InvestmentMetric("持股市值", p.marketValueMinor) } },
                second = { slot -> Column(slot) {
                    if (showCumulative || p.shares == 0L) InvestmentMetric("累計含息損益", p.totalGainMinor, true, p.incompleteLabel())
                    else InvestmentMetric("未實現損益", p.unrealizedMinor, true, p.incompleteLabel())
                } })
            ReturnRate(p)
            p.us?.pendingCount?.takeIf { it > 0 }?.let { count ->
                Text("$count 筆待確認台幣收付", color = Caution, style = MaterialTheme.typography.bodySmall)
            }
            if (p.shares > 0L) ValuationCaption(p, asOf)
        }
    }
}

@Composable
internal fun ReturnRate(position: InvestmentPosition) {
    val rate = position.stats.returnPercent ?: return
    val hidden = LocalAmountsHidden.current
    Text("未實現報酬率　" + if (hidden) "••••" else "${rate.toPlainString()}%",
        Modifier.testTag("holding-return-${position.symbol}"),
        color = if (hidden) Muted else balanceColor(rate.signum().toLong()), style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun AveragePriceDetails(position: InvestmentPosition, history: Boolean = false) {
    val stats = position.stats
    val hidden = LocalAmountsHidden.current
    val unit = if (position.us == null) "NT$" else "US$"
    fun amount(value: BigDecimal?, currency: String): String = when {
        hidden -> "••••"
        value == null -> "待確認台幣收付"
        else -> "$currency ${holdingPrice(value)}"
    }
    if (!history && position.shares > 0) {
        Text("持股成交均價（不含費稅）　${amount(stats.avgPrice, unit)}",
            modifier = Modifier.testTag("holding-average-price"), style = MaterialTheme.typography.bodyMedium)
        Text("每股成本（含費稅）　${amount(stats.avgCostTwd, "NT$")}",
            modifier = Modifier.testTag("holding-average-cost"), style = MaterialTheme.typography.bodyMedium)
    }
    if (history && stats.boughtShares.signum() > 0) {
        ExpandableDetails("歷來買賣股數與成交均價", "investment-fill-averages") {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                val bought = if (hidden) "••••" else holdingShares(stats.boughtShares)
                val sold = if (hidden) "••••" else holdingShares(stats.soldShares)
                Text("買進 $bought 股 · 均價 ${amount(stats.avgBuyPrice, unit)}")
                Text(if (stats.avgSellPrice == null) "尚無賣出" else "賣出 $sold 股 · 均價 ${amount(stats.avgSellPrice, unit)}")
                Text("歷來均價按各筆股數加權，不含費稅。持股均價只計目前部位，清倉後重算。",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
