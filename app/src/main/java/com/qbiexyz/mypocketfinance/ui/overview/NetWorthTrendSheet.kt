package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.core.MonthEndNetWorth
import com.qbiexyz.mypocketfinance.core.MonthEndWorth
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun NetWorthTrendSheet(snapshot: LedgerSnapshot, today: LocalDate, close: () -> Unit) {
    var months by rememberSaveable { mutableIntStateOf(6) }
    val hidden = LocalAmountsHidden.current
    EditorSheet("月底淨資產", close) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (period in listOf(6, 12)) FilterChip(months == period, { months = period },
                label = { Text("近 ${period} 個月") }, modifier = Modifier.testTag("net-worth-period-$period"))
        }
        key(snapshot, today, months) {
            val result by produceState<Result<List<MonthEndWorth>>?>(null) {
                value = withContext(Dispatchers.Default) { runCatching { MonthEndNetWorth.history(snapshot, today, months) } }
            }
            val history = result?.getOrNull()
            when {
                result == null -> Text("計算中…", color = Muted)
                history == null -> Text("無法計算月底淨資產，請核對帳本資料。", color = Coral)
                history.isEmpty() -> Text("這段期間還沒有已結束月份的帳務紀錄。", color = Muted)
                else -> {
                    if (!hidden && history.any { it.totalMinor != null }) NetWorthLine(history)
                    val savings = remember(snapshot) { snapshot.transactions.groupBy { it.date.take(7) }.mapValues { (_, entries) ->
                        entries.fold(java.math.BigInteger.ZERO) { sum, tx ->
                            when (tx.type) {
                                TransactionType.INCOME, TransactionType.REFUND -> sum + tx.amountMinor.toBigInteger()
                                TransactionType.EXPENSE -> sum - tx.amountMinor.toBigInteger()
                                else -> sum
                            }
                        }
                    } }
                    for ((i, point) in history.withIndex().toList().asReversed()) {
                        Column(Modifier.fillMaxWidth().testTag("net-worth-${point.date}"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            AdaptivePair(equal = true, first = { slot ->
                                Text(point.date.toString(), slot, style = MaterialTheme.typography.bodyMedium)
                            }, second = { slot ->
                                val total = point.totalMinor
                                Box(slot, contentAlignment = Alignment.CenterEnd) {
                                    if (total == null) Text("資料不完整", color = Muted)
                                    else AmountText(if (hidden) "••••" else "NT$ ${estimatedTwd(total)}", style = MaterialTheme.typography.bodyLarge)
                                }
                            })
                            val previous = history.getOrNull(i - 1)?.totalMinor
                            val total = point.totalMinor
                            if (previous != null && total != null && !hidden) {
                                val change = total - previous
                                val saved = savings[point.date.toString().take(7)] ?: java.math.BigInteger.ZERO
                                Text("月變化 ${estimatedTwd(change)} · 收支結餘 ${money(saved)} · 投資與其他 ${estimatedTwd(change - saved)}",
                                    color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                            if (point.missingQuotes.isNotEmpty()) Text("缺月底估值或匯率 · ${point.missingQuotes.joinToString("、")}",
                                color = Muted, style = MaterialTheme.typography.bodySmall)
                            if (point.unknownSettlement) Text("美股台幣交割金額待確認", color = Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text("依帳戶期初餘額回算，合計現金、存款、券商現金與持股市值，扣除卡債並計入待交割收付。估值以元顯示，月變化依原始金額計算。", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun NetWorthLine(history: List<MonthEndWorth>) {
    val values = history.mapNotNull { it.totalMinor }
    val minimum = values.min()
    val spread = values.max() - minimum
    Canvas(Modifier.fillMaxWidth().height(88.dp).testTag("net-worth-line")) {
        val margin = 5.dp.toPx()
        var previous: Offset? = null
        history.forEachIndexed { i, point ->
            val current = point.totalMinor?.let { amount ->
                val heightFraction = if (spread.signum() == 0) 0.5f else ((amount - minimum).toDouble() / spread.toDouble()).toFloat()
                val x = if (history.size == 1) size.width / 2 else margin + (size.width - 2 * margin) * i / (history.size - 1)
                Offset(x, size.height - margin - heightFraction * (size.height - 2 * margin))
            }
            if (current != null) {
                previous?.let { drawLine(Accent, it, current, strokeWidth = 2.dp.toPx()) }
                drawCircle(Accent, radius = 3.dp.toPx(), center = current)
            }
            previous = current
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(history.first().date.toString().take(7), color = Muted, style = MaterialTheme.typography.labelSmall)
        if (history.size > 1) Text(history.last().date.toString().take(7), color = Muted, style = MaterialTheme.typography.labelSmall)
    }
}
