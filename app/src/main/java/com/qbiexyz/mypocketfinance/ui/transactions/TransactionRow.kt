@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*

@Composable
internal fun TransactionRow(tx: Transaction, snapshot: LedgerSnapshot, onClick: (Transaction) -> Unit, categoryAmountMinor: Long? = null, showDate: Boolean = true, onLongClick: (() -> Unit)? = null, query: String = "", onRefunds: ((Transaction) -> Unit)? = null, balanceAfter: Long? = null, creditBalance: Boolean = false, future: Boolean = false) {
    val format = moneyFormatter()
    val from = snapshot.accounts.find { it.id == tx.fromAccountId }?.name
    val to = snapshot.accounts.find { it.id == tx.toAccountId }?.name
    val detail = when (tx.type) {
        TransactionType.EXPENSE -> if (tx.splits.isEmpty()) "${categoryName(snapshot.categories.find { it.id == tx.categoryId })} · ${from.orEmpty()}"
            else "拆分 ${tx.splits.size} 筆 · ${tx.splits.map { split -> snapshot.categories.find { it.id == split.categoryId }?.major.orEmpty() }.distinct().joinToString("／")} · ${from.orEmpty()}"
        TransactionType.INCOME -> "收入 · ${to.orEmpty()}"
        TransactionType.REFUND -> "退款 · ${snapshot.transactions.find { it.id == tx.refundedTransactionId }?.title.orEmpty()} · ${to.orEmpty()}"
        else -> "${from.orEmpty()} → ${to.orEmpty()}"
    }
    val color = when (tx.type) { TransactionType.INCOME, TransactionType.REFUND -> Mint; TransactionType.EXPENSE -> Coral; else -> Muted }
    val icon = when (tx.type) { TransactionType.INCOME, TransactionType.REFUND -> Icons.Default.SouthWest; TransactionType.EXPENSE -> Icons.Default.NorthEast; else -> Icons.Default.SwapHoriz }
    Row(Modifier.fillMaxWidth().testTag("transaction-row-${tx.id}").combinedClickable(onClick = { onClick(tx) }, onLongClick = onLongClick, onLongClickLabel = "交易快捷操作").padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(42.dp).background(Panel, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) { Icon(icon, null, tint = color, modifier = Modifier.size(20.dp)) }
        Spacer(Modifier.width(12.dp))
        AdaptivePair(Modifier.weight(1f), first = { slot -> Column(slot) {
            Text(tx.title, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (future) Text("預登 · 尚未入帳", color = Caution, style = MaterialTheme.typography.labelSmall)
            if (tx.type == TransactionType.EXPENSE) {
                val refunded = Refunds.linked(snapshot, tx.id).sumOf { it.amountMinor }
                if (refunded > 0) Box(Modifier.then(if (onRefunds != null) Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "查看退款紀錄") { onRefunds(tx) } else Modifier.padding(top = 4.dp)).testTag("refund-status-${tx.id}"), contentAlignment = Alignment.CenterStart) {
                  Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(6.dp)) {
                    Text(if (refunded == tx.amountMinor) "已全退" else "部分退款", color = Accent, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                  }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (query.isNotBlank() && tx.splits.isNotEmpty() && !LedgerInsights.matchesMoney(tx.amountMinor, query)) {
                val matched = tx.splits.filter { LedgerInsights.matchesMoney(it.amountMinor, query) }
                if (matched.isNotEmpty()) {
                    val first = matched.first()
                    val label = first.title.ifBlank { snapshot.categories.find { it.id == first.categoryId }?.minor.orEmpty() }
                    val more = if (matched.size > 1) " 等 ${matched.size} 項" else ""
                    Text("拆分命中 $label ${format(first.amountMinor)}$more", Modifier.testTag("split-match-${tx.id}"),
                        color = Accent, style = MaterialTheme.typography.labelSmall)
                }
            }
            TransactionSearch.snippet(tx, query)?.let { snippet ->
                val highlight = MaterialTheme.colorScheme.primaryContainer
                val annotated = buildAnnotatedString {
                    append("${snippet.label}：")
                    val offset = length
                    append(snippet.text)
                    addStyle(SpanStyle(color = Accent, background = highlight, fontWeight = FontWeight.SemiBold), offset + snippet.matchStart, offset + snippet.matchEnd)
                }
                Text(annotated, Modifier.padding(top = 4.dp).testTag("search-snippet-${tx.id}"), color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } }, second = { slot -> Column(slot, horizontalAlignment = Alignment.End) {
            val amount = format(categoryAmountMinor ?: tx.amountMinor)
            val sign = when {
                amount == "0" -> ""
                tx.type == TransactionType.INCOME || tx.type == TransactionType.REFUND -> "+"
                tx.type == TransactionType.EXPENSE -> "−"
                else -> ""
            }
            AmountText(sign + amount, color = color, style = MaterialTheme.typography.bodyMedium)
            if (categoryAmountMinor != null && tx.splits.isNotEmpty()) {
                Text("本次分類 ${format(categoryAmountMinor)}", color = Muted, style = MaterialTheme.typography.labelSmall)
                Text("整筆 ${format(tx.amountMinor)}", color = Muted, style = MaterialTheme.typography.labelSmall)
            }
            if (showDate) Text(tx.date.takeLast(5).replace('-', '/'), color = Muted, style = MaterialTheme.typography.labelSmall)
            if (balanceAfter != null) Text("${if (future) "預估" else "帳本"}${if (creditBalance) "未繳" else "餘額"} ${format(balanceAfter)}", Modifier.testTag("balance-after-${tx.id}"), color = Muted, style = MaterialTheme.typography.labelSmall)
        } })
    }
}
