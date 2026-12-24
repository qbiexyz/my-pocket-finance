package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.EventNote
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun rememberForecast(snapshot: LedgerSnapshot, today: LocalDate, threshold: Long): Result<List<AccountForecastDay>>? {
    val defaultId = rememberSettlementAccount(snapshot)
    return key(snapshot, today, threshold, defaultId) {
        val state by produceState<Result<List<AccountForecastDay>>?>(null) {
            value = withContext(Dispatchers.Default) {
                runCatching { CashForecast.days(snapshot, today, thresholdMinor = threshold, defaultSettlementId = defaultId) }
            }
        }
        state
    }
}

private fun AccountForecastDay.status(hidden: Boolean): String = when {
    unknown && conservativeMinor.signum() < 0 -> if (hidden) "交割待確認 · 已知款項不足"
        else "待確認 · 已知款項不足 NT$ ${money(-conservativeMinor)}"
    unknown -> "交割金額待確認"
    conservativeMinor.signum() < 0 -> {
        val label = if (hasSettlement && items.all { it.isSettlement }) "預估交割不足" else "預估餘額不足"
        if (hidden) label else "$label NT$ ${money(knownGapMinor)}"
    }
    possibleGapMinor.signum() > 0 -> if (hidden) "若仍應付，餘額可能不足" else "若仍應付，可能不足 NT$ ${money(possibleGapMinor)}"
    warnLow -> {
        val label = if (items.any { it.isSettlement }) "可交割，低於安全餘額" else "低於安全餘額"
        if (hidden) label else "$label NT$ ${money(requireNotNull(safetyGapMinor))}"
    }
    hasSettlement -> "交割充足"
    else -> "預計收付"
}

private fun AccountForecastDay.settlementLabel(): String? {
    val entries = items.filter { it.isSettlement }
    val known = entries.mapNotNull { it.amountMinor }
    if (postedCount == 0 && known.isEmpty()) return null
    val net = postedNetMinor + known.sumOf { it.toBigInteger() }
    val prefix = when {
        entries.isEmpty() -> "已列帳"
        known.size < entries.size -> "已知"
        entries.any { !it.executed } -> "預計"
        else -> ""
    }
    val direction = when (net.signum()) {
        -1 -> "淨付"
        1 -> "淨收"
        else -> "淨額"
    }
    return "${prefix}交割$direction NT$ ${money(net.abs())}"
}

private fun AccountForecastDay.tint() = when {
    conservativeMinor.signum() < 0 -> Coral
    unknown -> Accent
    risk > 0 -> Caution
    else -> Mint
}

@Composable
internal fun ForecastButton(snapshot: LedgerSnapshot, today: LocalDate, threshold: Long, alertsOnly: Boolean, onOpen: () -> Unit) {
    ForecastButton(snapshot, rememberForecast(snapshot, today, threshold), alertsOnly, onOpen)
}

@Composable
internal fun ForecastButton(snapshot: LedgerSnapshot, result: Result<List<AccountForecastDay>>?, alertsOnly: Boolean, onOpen: () -> Unit) {
    val days = result?.getOrNull().orEmpty().filter { it.showInDetails }
    val issue = CashForecast.warning(days)
    if (alertsOnly && issue == null && result?.isFailure != true) return
    val day = issue ?: days.filter { day -> day.items.any { it.isSettlement } }.minByOrNull { it.date }
        ?: days.minByOrNull { it.conservativeMinor }
    val hidden = LocalAmountsHidden.current
    OutlinedCard(onClick = onOpen, modifier = Modifier.fillMaxWidth().testTag(if (alertsOnly) "forecast-warning" else "open-forecast")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (issue != null) Icons.Default.WarningAmber else Icons.AutoMirrored.Filled.EventNote, null, tint = issue?.tint() ?: Accent)
            Column(Modifier.padding(horizontal = 12.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(if (alertsOnly) "近期資金提醒" else "未來 7 天資金預估", fontWeight = FontWeight.SemiBold)
                when {
                    result?.isFailure == true -> Text("無法預估，請核對帳本", color = Coral)
                    day != null -> {
                        val account = snapshot.accounts.find { it.id == day.accountId }?.name.orEmpty()
                        val date = "${day.date.monthValue}/${day.date.dayOfMonth}"
                        if (issue == null) {
                            Text("$account · $date ${day.status(hidden)}", color = day.tint(), style = MaterialTheme.typography.bodyMedium)
                        } else {
                            Text("$account · $date", color = Muted, style = MaterialTheme.typography.bodySmall)
                            Text(day.status(hidden), color = day.tint(), fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        if (!hidden && (issue != null || day.hasSettlement)) {
                            val detail = when {
                                day.unknown -> null
                                day.knownGapMinor.signum() > 0 && (day.safetyMinor ?: 0) > 0 ->
                                    "補至安全餘額共需 NT$ ${money(requireNotNull(day.safetyGapMinor))}"
                                day.conservativeMinor.signum() >= 0 -> "已知款項扣後剩 NT$ ${money(day.conservativeMinor)}"
                                else -> null
                            }
                            listOfNotNull(day.settlementLabel(), detail).forEach {
                                Text(it, color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (!day.unknown && days.any { it.unknown })
                            Text("另有交割款待確認", color = Caution, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Icon(Icons.Default.ChevronRight, "查看預計收付", tint = Muted)
        }
    }
}

@Composable
internal fun ForecastSheet(
    snapshot: LedgerSnapshot, today: LocalDate, threshold: Long, onClose: () -> Unit,
    onCardStatement: ((String) -> Unit)? = null, onRecurring: (() -> Unit)? = null,
    onConfirm: (String) -> Unit
) {
    val result = rememberForecast(snapshot, today, threshold)
    val hidden = LocalAmountsHidden.current
    val format = moneyFormatter()
    EditorSheet("未來 7 天資金預估", onClose, actions = { MoneyVisibilityButton("forecast-privacy") }) {
        Text("安全餘額 NT$ ${format(threshold)}，適用預設交割戶及期間有交割的銀行。保守餘額只預計已成交的交割入款。", color = Muted, style = MaterialTheme.typography.bodySmall)
        val all = result?.getOrNull()
        val rows = all?.filter { it.showInDetails }
        if (all != null) {
            val names = snapshot.accounts.associate { it.id to it.name }
            for ((id, days) in all.groupBy { it.accountId }) {
                if (days.none { it.showInDetails }) continue
                ForecastMinimum(names.getValue(id), days, hidden, onRecurring)
            }
        }
        when {
            result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            rows == null -> Text("無法預估，請核對帳本。", color = Coral)
            rows.isEmpty() -> Text("目前沒有待交割或預計收付。", color = Muted)
            else -> for (day in rows) {
                val bank = snapshot.accounts.first { it.id == day.accountId }
                val settlement = day.hasSettlement
                Card(Modifier.fillMaxWidth().testTag("forecast-${day.accountId}-${day.date}"), colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${LedgerDates.transactionLabel(day.date.toString(), today)} · ${bank.name}", fontWeight = FontWeight.SemiBold)
                        if (day.postedCount > 0) Text("今日已列帳交割 ${day.postedCount} 筆 · ${if (hidden) "••••" else money(day.postedNetMinor)}",
                            color = Muted, style = MaterialTheme.typography.bodyMedium)
                        else if (day.debitAlreadyPosted)
                            Text("今日已入帳的扣款已反映在餘額。", color = Muted, style = MaterialTheme.typography.bodySmall)
                        day.items.groupBy { it.kind to it.label }.forEach { (_, items) ->
                            val sum = if (items.any { it.amountMinor == null }) null else items.fold(java.math.BigInteger.ZERO) { acc, it -> acc + requireNotNull(it.amountMinor).toBigInteger() }
                            AdaptivePair(first = { slot ->
                                Text(items.first().label + if (items.size > 1) " × ${items.size}" else "", slot, color = Muted, style = MaterialTheme.typography.bodyMedium)
                            }, second = { slot ->
                                Text(if (sum == null) "待確認" else if (hidden) "••••" else money(sum), slot, color = Paper)
                            })
                        }
                        val possibleCard = day.items.sumOf { it.possibleCardPaymentMinor.toBigInteger() }
                        if (possibleCard.signum() > 0)
                            Text("已抵扣可能屬本期的繳款 ${if (hidden) "••••" else money(possibleCard)}，請到帳單核對。", color = Caution, style = MaterialTheme.typography.bodySmall)
                        HorizontalDivider()
                        val balance = day.balanceMinor
                        Text("預估餘額 " + when { balance == null -> "待確認"; hidden -> "••••"; else -> "NT$ ${money(balance)}" })
                        if (balance != day.conservativeMinor) {
                            val label = if (balance == null) "僅計已知款項的保守餘額" else "未計其他入款"
                            Text("$label ${if (hidden) "••••" else money(day.conservativeMinor)}", style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                        if (settlement || day.risk > 0)
                            Text(day.status(hidden), color = day.tint(), fontWeight = FontWeight.Medium)
                        ForecastActions(day, snapshot, onCardStatement, onRecurring, onConfirm)
                    }
                }
            }
        }
    }
}

@Composable
private fun ForecastActions(
    day: AccountForecastDay, snapshot: LedgerSnapshot, onCardStatement: ((String) -> Unit)?,
    onRecurring: (() -> Unit)?, onConfirm: (String) -> Unit
) {
    if (day.items.any { it.isSettlement && it.executed && it.amountMinor == null }) {
        TextButton(onClick = { onConfirm(day.accountId) }) { Text("核對美股交割") }
    }
    if (onCardStatement != null) {
        // Forecast bill sources end in :YYYY-MM. Account IDs need not be colon-free.
        val cards = day.items.filter { it.kind == ForecastKind.BILL }.map { it.sourceId.substringBeforeLast(':') }.distinct()
        for (id in cards) {
            val card = snapshot.accounts.find { it.id == id && it.kind == AccountKind.CREDIT } ?: continue
            TextButton(onClick = { onCardStatement(id) }, modifier = Modifier.testTag("forecast-card-$id-${day.date}")) {
                Text("核對${card.name}帳單")
            }
        }
    }
    if (onRecurring != null && day.items.any { it.kind == ForecastKind.RECURRING }) {
        TextButton(onClick = onRecurring, modifier = Modifier.testTag("forecast-recurring-${day.accountId}-${day.date}")) {
            Text(if (day.openingDay) "核對固定收支" else "查看固定收支")
        }
    }
}

@Composable
private fun ForecastMinimum(name: String, days: List<AccountForecastDay>, hidden: Boolean, onRecurring: (() -> Unit)?) {
    val low = days.minBy { it.conservativeMinor }
    val exposure = days.maxBy { it.possibleGapMinor }
    fun show(value: java.math.BigInteger) = if (hidden) "••••" else money(value)
    PlanningCard("forecast-minimum-${low.accountId}", compact = true) {
        Text("$name · ${low.date.monthValue}/${low.date.dayOfMonth} 最低保守餘額 NT$ ${show(low.conservativeMinor)}",
            color = if (low.knownGapMinor.signum() > 0) Coral else Paper, fontWeight = FontWeight.SemiBold)
        if (days.any { it.unknown }) Text("有交割款待確認，僅列已知金額。", color = Caution, style = MaterialTheme.typography.bodySmall)
        val amounts = buildList {
            if (low.knownGapMinor.signum() > 0) add("補足缺口 ${show(low.knownGapMinor)}")
            low.safetyGapMinor?.takeIf { it.signum() > 0 && low.safetyMinor != 0L }?.let { add("補至安全餘額共需 ${show(it)}") }
        }
        if (amounts.isNotEmpty()) Text(amounts.joinToString(" · "), color = Caution, style = MaterialTheme.typography.bodySmall)
        if (low.overdue.count > 0) {
            Text("逾期固定支出 ${low.overdue.count} 筆，合計 ${show(low.overdue.amountMinor)}，尚未扣除。若仍應付，缺口 ${show(low.overdueGapMinor)}。",
                color = Caution, style = MaterialTheme.typography.bodySmall)
            if (onRecurring != null) TextButton(onClick = onRecurring, modifier = Modifier.testTag("forecast-overdue-${low.accountId}")) {
                Text("核對逾期固定支出")
            }
        }
        if (exposure.unverifiedCardMinor.signum() > 0 && exposure.possibleGapMinor > low.overdueGapMinor)
            Text("${exposure.date} 若已抵扣的繳款不屬本期，連同逾期固定支出最多差 ${show(exposure.possibleGapMinor)}。",
                color = Caution, style = MaterialTheme.typography.bodySmall)
    }
}
