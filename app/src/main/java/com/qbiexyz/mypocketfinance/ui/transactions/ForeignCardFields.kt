package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

@Composable
internal fun ForeignAmountDialog(initial: ForeignCardCharge?, close: () -> Unit, apply: (ForeignCardCharge) -> Unit) {
    var unit by rememberSaveable { mutableStateOf(initial?.currency ?: "JPY") }
    var raw by rememberSaveable { mutableStateOf(initial?.originalText().orEmpty()) }
    // Repricing invalidates the previous quote and confirmation, never the chosen statement.
    val value = runCatching {
        ForeignCardCharge(unit, Ledger.parseAmount(raw), feeBps = initial?.feeBps ?: 150,
            statementMonth = initial?.statementMonth)
    }.getOrNull()?.takeIf { it.valid() }
    AlertDialog(onDismissRequest = close, title = { Text("外幣刷卡") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((code, label) in listOf("JPY" to "日幣", "USD" to "美元", "CNY" to "人民幣")) {
                    FilterChip(unit == code, { unit = code }, { Text(label) })
                }
            }
            OutlinedTextField(raw, { raw = it }, label = { Text("原幣金額") }, prefix = { Text("$unit ") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true,
                modifier = Modifier.testTag("foreign-original-input"))
            if (initial != null) Text("重新估算後請再核對含費台幣總額。", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(onClick = { value?.let(apply) }, enabled = value != null) { Text("估算台幣") } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } })
}

@Composable
internal fun ForeignChargeDetails(charge: ForeignCardCharge, amount: String, date: String, loading: Boolean,
    enabled: Boolean, onChange: (ForeignCardCharge) -> Unit, onEditOriginal: () -> Unit, onRequestRate: () -> Unit,
    billingMonth: String? = null) {
    var monthOpen by rememberSaveable { mutableStateOf(false) }
    val estimate = charge.estimateMinor()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("foreign-card-details")) {
        Text("${charge.currency} ${charge.originalText()} · " + (if (charge.confirmed) "帳單已核對" else "待核對"),
            color = Paper, style = MaterialTheme.typography.bodyMedium)
        val message = when {
            loading -> "取得參考匯率中…"
            estimate != null -> "匯率 ${charge.referenceRate}（${charge.rateDate}）· 含 ${BigDecimal.valueOf(charge.feeBps.toLong(), 2).stripTrailingZeros().toPlainString()}% 估 NT$ ${money(estimate)}"
            amount.isBlank() -> "暫無參考匯率，可重試或直接輸入含費台幣總額。"
            else -> "手動輸入含費台幣總額"
        }
        Text(message, color = Muted, style = MaterialTheme.typography.bodySmall)
        if (billingMonth != null && !charge.confirmed) TextButton(onClick = {
            onChange(charge.copy(confirmed = true, statementMonth = billingMonth))
        }, enabled = enabled && amount.isNotBlank(), modifier = Modifier.testTag("foreign-confirm-bill")) {
            Text("確認含費金額並歸入 $billingMonth")
        }
        ExpandableDetails("外幣明細", "foreign-card-more") {
            TextButton(onClick = onEditOriginal, enabled = enabled, modifier = Modifier.testTag("foreign-edit-original")) { Text("修改原幣") }
            if (!charge.confirmed) TextButton(onClick = onRequestRate, enabled = enabled && !loading) { Text("重新估算台幣") }
            FilterChip(charge.confirmed, { onChange(charge.copy(confirmed = !charge.confirmed)) },
                { Text("已按帳單核對台幣總額") }, enabled = enabled && amount.isNotBlank())
            TextButton(onClick = { monthOpen = true }, enabled = enabled) { Text("帳單月份 · ${charge.statementMonth ?: "依刷卡日估算"}") }
            if (charge.statementMonth != null) TextButton(onClick = { onChange(charge.copy(statementMonth = null)) }, enabled = enabled) { Text("改回依刷卡日估算") }
        }
    }
    if (monthOpen) MonthPickerDialog(YearMonth.parse(charge.statementMonth ?: billingMonth ?: date.take(7)), { monthOpen = false }) {
        onChange(charge.copy(statementMonth = it.toString())); monthOpen = false
    }
}

@Composable
internal fun ForeignStatementItems(snapshot: LedgerSnapshot, bill: CardBill, onEdit: (Transaction) -> Unit) {
    val (here, adjacent) = remember(snapshot.transactions, bill.cardId, bill.month, bill.startDate, bill.closeDate) {
        val (included, other) = snapshot.transactions.asSequence()
            .filter { it.fromAccountId == bill.cardId && it.foreignCard != null }
            .sortedByDescending { it.date }
            .partition { CardStatements.includes(it, bill) }
        val nearby = LocalDate.parse(bill.startDate).minusMonths(1).toString()..LocalDate.parse(bill.closeDate).plusMonths(1).toString()
        included to other.filter { it.foreignCard?.confirmed == false && it.date in nearby }
    }
    if (here.isEmpty() && adjacent.isEmpty()) return
    val formatTwd = moneyFormatter()
    val hidden = LocalAmountsHidden.current
    @Composable fun Item(tx: Transaction) {
        val fx = requireNotNull(tx.foreignCard)
        TextButton(onClick = { onEdit(tx) }, modifier = Modifier.testTag("foreign-bill-${tx.id}")) {
            Text("${tx.date}　${tx.title} · ${fx.currency} ${if (hidden) "••••" else fx.originalText()}\nNT$ ${formatTwd(tx.amountMinor)} · ${if (fx.confirmed) "已核對" else "待核對"}")
        }
    }
    ExpandableDetails("外幣交易 · 本期 ${here.size} 筆", "foreign-bill-lines") {
        here.forEach { Item(it) }
        if (adjacent.isNotEmpty()) ExpandableDetails("查看相鄰帳期的待核對交易", "foreign-adjacent") {
            adjacent.forEach { Item(it) }
        }
    }
}
