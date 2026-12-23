package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*

/** Read-only overlay: the editor underneath keeps its draft, scroll position and focus state. */
@Composable
internal fun TransactionPreviewSheet(snapshot: LedgerSnapshot, transactions: List<Transaction>, onClose: () -> Unit) {
    val format = moneyFormatter()
    EditorSheet("交易明細", onClose, footer = {
        Button(onClick = onClose, modifier = Modifier.padding(20.dp).fillMaxWidth().heightIn(min = 52.dp).testTag("preview-back")) { Text("返回草稿") }
    }) {
        Column(Modifier.fillMaxWidth().testTag("transaction-preview"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            transactions.forEach { tx ->
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(tx.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text("NT$ ${format(tx.amountMinor)}", style = MaterialTheme.typography.headlineSmall)
                        Text("${tx.date} · ${typeLabel(tx.type)}", color = Muted)
                        tx.fromAccountId?.let { id -> Text("付款帳戶 · ${snapshot.accounts.find { it.id == id }?.name.orEmpty()}") }
                        tx.toAccountId?.let { id -> Text("收款帳戶 · ${snapshot.accounts.find { it.id == id }?.name.orEmpty()}") }
                        tx.categoryId?.let { id -> Text(categoryName(snapshot.categories.find { it.id == id }), color = Muted) }
                        tx.splits.forEach { part ->
                            Text("${categoryName(snapshot.categories.find { it.id == part.categoryId })} · ${format(part.amountMinor)}${part.title.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()}", color = Muted)
                        }
                        if (tx.note.isNotBlank()) Text(tx.note, color = Muted)
                    }
                }
            }
        }
    }
}
