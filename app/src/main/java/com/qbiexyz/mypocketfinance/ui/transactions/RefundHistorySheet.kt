package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*

@Composable
internal fun RefundHistorySheet(snapshot: LedgerSnapshot, expenseId: String, busy: Boolean, onClose: () -> Unit, onRefund: (Transaction) -> Unit) {
    val expense = snapshot.transactions.find { it.id == expenseId }
    val refunds = Refunds.linked(snapshot, expenseId).sortedWith(compareByDescending<Transaction> { it.date }.thenByDescending { it.createdAt }.thenBy { it.id })
    val format = moneyFormatter()
    EditorSheet("退款紀錄", onClose, actions = { MoneyVisibilityButton("refund-history-privacy") }, footer = {
        Button(onClick = onClose, modifier = Modifier.padding(20.dp).fillMaxWidth().heightIn(min = 52.dp).testTag("refund-history-back")) { Text("返回交易") }
    }) {
        if (expense == null) Text("原消費已移至垃圾桶。", color = Muted)
        else {
            Text(expense.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(expense.date, color = Muted)
            Card(Modifier.fillMaxWidth().testTag("refund-history-totals"), colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("原支出 NT$ ${format(expense.amountMinor)}", color = Muted)
                    Text("已退款 NT$ ${format(refunds.sumOf { it.amountMinor })}", color = Mint)
                    Text("剩餘可退 NT$ ${format(Refunds.remaining(snapshot, expense).sumOf { it.amountMinor })}")
                }
            }
            if (refunds.isEmpty()) Text("目前沒有有效退款紀錄。", color = Muted)
            refunds.forEach { refund ->
                Card(onClick = { onRefund(refund) }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("refund-history-${refund.id}"), colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(refund.date, color = Muted, style = MaterialTheme.typography.bodySmall)
                            Text(refund.title, fontWeight = FontWeight.Medium)
                            Text(snapshot.accounts.find { it.id == refund.toAccountId }?.name.orEmpty(), color = Muted)
                            val amount = format(refund.amountMinor)
                            AmountText(if (amount == "0") amount else "+$amount", color = Mint, style = MaterialTheme.typography.titleMedium)
                        }
                        Icon(Icons.Default.ChevronRight, null, tint = Muted)
                    }
                }
            }
        }
    }
}
