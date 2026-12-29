package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.math.BigInteger

/** One net posting per bank and cash date. Keep expanded fills lazy, even for a busy trading day. */
internal fun LazyListScope.accountCashRows(
    movements: List<BankCashMatch>, today: String, balances: Map<String, Long>?,
    toggledDays: List<String>, toggle: (String) -> Unit, onInvestment: ((String) -> Unit)?
) {
    for ((line, details, onlyDetails) in movements) {
        val expanded = (line.date in toggledDays) != onlyDetails
        val balance = balances?.get(line.lastId)
        if (line.grouped) {
            item(key = "settlement-${line.date}", contentType = "bank-net") {
                SettlementHeader(line, balance, line.date > today, expanded, if (onlyDetails) details.size else null) {
                    toggle(line.date)
                }
            }
            if (!expanded) continue
        }
        items(details.asReversed(), key = { "investment-${it.id}" }, contentType = { "bank-fill" }) { event ->
            BankCashRow(event, today, line.grouped, line.hasPendingTrades, balance, onInvestment)
        }
    }
}

@Composable
private fun SettlementHeader(
    line: BankCashLine, after: Long?, future: Boolean, expanded: Boolean, matchCount: Int?, onToggle: () -> Unit
) {
    val net = requireNotNull(line.netMinor)
    val state = if (expanded) "已展開" else "已收合"
    val label = when {
        line.hasPendingTrades -> "已知交割"
        future -> "預計交割"
        else -> "交割"
    } + when (net.signum()) {
        -1 -> "淨扣款"
        1 -> "淨收款"
        else -> "淨額"
    }
    Card(onClick = onToggle, modifier = Modifier.fillMaxWidth().testTag("account-net-${line.date}")
        .semantics { stateDescription = state }, colors = CardDefaults.cardColors(containerColor = Panel)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            AdaptivePair(Modifier.weight(1f), first = { slot ->
                Column(slot) {
                    Text(label, fontWeight = FontWeight.Medium)
                    val count = "同日 ${line.events.size} 筆"
                    Text(if (matchCount == null) count else "$count · 符合 $matchCount 筆",
                        color = Muted, style = MaterialTheme.typography.bodySmall)
                    if (line.hasPendingTrades) Text("另有台幣待確認", color = Caution, style = MaterialTheme.typography.bodySmall)
                }
            }, second = { slot -> BankAmounts(net, after, future, slot) })
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                if (expanded) "收合交割明細" else "展開交割明細", tint = Muted)
        }
    }
}

@Composable
private fun BankCashRow(
    event: InvestmentEvent, today: String, child: Boolean, hasPending: Boolean, balance: Long?,
    onInvestment: ((String) -> Unit)?
) {
    val future = event.cashDate > today
    val amount = if (event.awaitingTwdSettlement) null else Investments.bankChange(event).toBigInteger()
    Card(Modifier.fillMaxWidth().padding(start = if (child) 16.dp else 0.dp).testTag("account-investment-${event.id}")
        .clickable(enabled = onInvestment != null) { onInvestment?.invoke(event.id) },
        colors = CardDefaults.cardColors(containerColor = if (child) Panel.copy(alpha = .65f) else Panel)) {
        AdaptivePair(Modifier.fillMaxWidth().padding(14.dp), first = { slot ->
            Column(slot) {
                val kind = if (future && event.kind == InvestmentKind.DIVIDEND) "股息預計入帳" else event.bankLabel
                Text(listOf(event.symbol, kind).filter { it.isNotBlank() }.joinToString(" · "), fontWeight = FontWeight.Medium)
                val label = when {
                    amount == null && event.settlementDate == null -> "台幣與收付日待確認"
                    amount == null -> "台幣待確認"
                    event.date > today -> "預登 · 尚未入帳"
                    future -> "待交割 · 尚未入帳"
                    child -> "已含於當日交割"
                    else -> "投資收付"
                }
                Text(label, color = if (amount == null || future) Caution else Muted, style = MaterialTheme.typography.bodySmall)
                if (hasPending && !child) Text("另有台幣待確認", color = Caution, style = MaterialTheme.typography.bodySmall)
                if (event.date != event.cashDate) Text("成交 ${event.date} · 交割 ${event.cashDate}", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }, second = { slot ->
            if (amount != null) BankAmounts(amount, if (child) null else balance, future, slot)
        })
    }
}

@Composable
private fun BankAmounts(amount: BigInteger, after: Long?, future: Boolean, modifier: Modifier) {
    val hidden = LocalAmountsHidden.current
    Column(modifier, horizontalAlignment = Alignment.End) {
        AmountText(if (hidden) "••••" else (if (amount >= BigInteger.valueOf(50)) "+" else "") + money(amount),
            color = if (hidden) Paper else balanceColor(amount.signum().toLong()))
        if (after != null) Text("${if (future) "預估餘額" else "餘額"} ${moneyFormatter()(after)}", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun AccountPeriodChange(change: AccountNetChange, credit: Boolean) {
    val hidden = LocalAmountsHidden.current
    val label = when {
        credit -> "期間未繳額淨變動"
        change.pendingCount > 0 -> "期間已知淨變動"
        else -> "期間帳戶淨變動"
    }
    val value = if (hidden) "••••" else "NT$ ${money(change.knownMinor)}"
    Text("$label　$value", Modifier.testTag("account-period-change"), style = MaterialTheme.typography.bodyMedium)
    if (change.pendingCount > 0) Text("未含 ${change.pendingCount} 筆待確認交割", color = Caution,
        style = MaterialTheme.typography.bodySmall)
}
