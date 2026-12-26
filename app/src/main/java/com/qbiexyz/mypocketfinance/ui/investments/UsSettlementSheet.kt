package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.time.LocalDate

@Composable
internal fun UsSettlementSheet(
    snapshot: LedgerSnapshot, accountId: String, today: LocalDate, busy: Boolean, feedback: String?,
    onClose: () -> Unit, requestedDate: String? = null, onConfirm: (List<UsSettlementConfirmation>) -> Unit
) {
    val cutoff = today.toString()
    val pending = remember(snapshot.investments, accountId, cutoff) {
        snapshot.investments.filter { it.bankAccountId == accountId && it.awaitingTwdSettlement && it.date <= cutoff }
            .sortedWith(compareBy<InvestmentEvent> { it.settlementDate == null }.thenBy { it.settlementDate }.thenBy { it.date })
    }
    val groups = remember(pending, requestedDate) {
        pending.sortedBy { it.settlementDate.orEmpty() != requestedDate }.groupBy { it.settlementDate.orEmpty() }
    }
    var amounts by rememberSaveable(accountId) { mutableStateOf(linkedMapOf<String, String>()) }
    var dates by rememberSaveable(accountId) { mutableStateOf(linkedMapOf<String, String>()) }
    var picking by rememberSaveable(accountId) { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val entered = pending.filter { !amounts[it.id].isNullOrBlank() }
    val hidden = LocalAmountsHidden.current
    val format = exactMoneyFormatter()
    val close = rememberFormClose(entered.isNotEmpty(), busy, onClose)

    LaunchedEffect(pending) {
        val ids = pending.mapTo(hashSetOf()) { it.id }
        if (amounts.keys.any { it !in ids }) amounts = LinkedHashMap(amounts.filterKeys { it in ids })
        if (dates.keys.any { it !in groups }) dates = LinkedHashMap(dates.filterKeys { it in groups })
    }

    EditorSheet("核對美股交割", close, closeEnabled = !busy, footer = {
        if (pending.isNotEmpty() || feedback != null) {
            if (entered.isNotEmpty()) {
                // Avoid netting payments with receipts from different days.
                val summary = remember(entered, amounts, hidden) {
                    if (hidden) "本次收付 ••••"
                    else try {
                        val (payments, receipts) = entered.partition { it.kind == InvestmentKind.BUY }
                        fun total(rows: List<InvestmentEvent>) = money(rows.sumOf {
                            readInvestmentAmount(amounts.getValue(it.id), "台幣收付").toBigInteger()
                        })
                        listOfNotNull(
                            if (payments.isNotEmpty()) "實扣 NT$ ${total(payments)}" else null,
                            if (receipts.isNotEmpty()) "實收 NT$ ${total(receipts)}" else null
                        ).joinToString(" · ")
                    } catch (_: IllegalArgumentException) {
                        "請先確認已填的台幣金額"
                    }
                }
                Text(summary, modifier = Modifier.padding(horizontal = 20.dp).testTag("us-settlement-totals"),
                    color = Muted, style = MaterialTheme.typography.bodyMedium)
            }
            FormFooter(busy, error, feedback, if (entered.isEmpty()) "確認交割" else "確認 ${entered.size} 筆",
                "us-settlement-confirm", onSave = {
                    val confirmations = try {
                        entered.map { trade ->
                            val group = trade.settlementDate.orEmpty()
                            val date = dates[group] ?: trade.settlementDate
                            require(date != null) { "請選擇 ${trade.symbol} 的扣款或入帳日。" }
                            UsSettlementConfirmation(trade, readInvestmentAmount(amounts.getValue(trade.id),
                                "${trade.symbol} 台幣金額"), LocalDate.parse(date))
                        }
                    } catch (invalid: IllegalArgumentException) {
                        error = invalid.message
                        return@FormFooter
                    }
                    error = null
                    onConfirm(confirmations)
                }, saveEnabled = entered.isNotEmpty())
        }
    }) {
        if (pending.isEmpty()) Text("目前沒有待核對的交割。", color = Muted)
        else {
            Text("${snapshot.accounts.firstOrNull { it.id == accountId }?.name.orEmpty()} · ${pending.size} 筆待核對",
                color = Muted, style = MaterialTheme.typography.bodyMedium)
            Text("同組共用收付日。這次只確認有填金額的交易。", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        val dismiss = inputDismissAction()
        for ((group, trades) in groups) key(group) {
            PlanningCard {
                if (group == requestedDate) ForecastSelection("資金預估所選交割", "settlement-focus-$group")
                val label = when {
                    trades.all { it.kind == InvestmentKind.BUY } -> "扣款日"
                    trades.all { it.kind == InvestmentKind.SELL } -> "入帳日"
                    else -> "收付日"
                }
                val date = dates[group] ?: group
                OutlinedButton(onClick = { dismiss(); picking = group }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("us-settlement-date-$group")) {
                    Icon(Icons.Default.CalendarToday, null)
                    Text(if (date.isEmpty()) "選擇$label" else "$label　$date", Modifier.padding(start = 8.dp))
                }
                trades.forEachIndexed { index, trade ->
                    if (index > 0) HorizontalDivider()
                    key(trade.id) {
                        val receive = trade.kind == InvestmentKind.SELL
                        val title = if (trade.name.isBlank() || trade.name == trade.symbol) trade.symbol else "${trade.symbol} · ${trade.name}"
                        Text(title, style = MaterialTheme.typography.titleSmall)
                        val fill = if (hidden) "••••" else "${trade.shares} 股 · US$ ${format(trade.priceMinor)}/股"
                        Text("${trade.date} ${if (receive) "賣出" else "買進"} · $fill", color = Muted,
                            style = MaterialTheme.typography.bodySmall)
                        PlanningTextField(amounts[trade.id].orEmpty(), { value ->
                            amounts = LinkedHashMap(amounts).apply { if (value.isBlank()) remove(trade.id) else put(trade.id, value) }
                            error = null
                        }, if (receive) "實收台幣（已扣費稅）" else "實扣台幣（含費稅）",
                            "us-settlement-amount-${trade.id}", busy, amount = true)
                    }
                }
            }
        }
        picking?.let { group ->
            InvestmentDatePicker((dates[group] ?: group).takeIf { it.isNotEmpty() }?.let(LocalDate::parse) ?: today,
                { picking = null }) { day ->
                dates = LinkedHashMap(dates).apply { put(group, day.toString()) }
                picking = null
                error = null
            }
        }
    }
}
