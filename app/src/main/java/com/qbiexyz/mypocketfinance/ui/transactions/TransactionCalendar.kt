package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.time.LocalDate
import java.time.YearMonth

@Composable
internal fun TransactionCalendar(snapshot: LedgerSnapshot, rows: List<Transaction>, filter: TransactionFilter,
    first: LocalDate, last: LocalDate, anchor: YearMonth, selected: String?, onClose: () -> Unit, investmentDates: Set<String> = emptySet(), onDay: (String) -> Unit) {
    var shown by rememberSaveable { mutableStateOf(anchor.toString()) }
    val month = YearMonth.parse(shown)
    val days = remember(snapshot, rows, filter, month) {
        rows.asSequence().filter { it.date.startsWith(shown) }.groupBy { it.date }.mapValues { (_, entries) ->
            runCatching { LedgerInsights.totals(snapshot, entries, filter).expenseMinor }.getOrNull()
        }
    }
    val format = moneyFormatter()
    EditorSheet("交易日曆", onClose) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { shown = month.minusMonths(1).toString() }, enabled = month > YearMonth.from(first)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "日曆上個月")
            }
            Text("${month.year} 年 ${month.monthValue} 月", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = { shown = month.plusMonths(1).toString() }, enabled = month < YearMonth.from(last)) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, "日曆下個月")
            }
        }
        Text("每日淨支出 · 點日期查看交易", color = Muted, style = MaterialTheme.typography.labelMedium)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val width = maxOf(maxWidth, (336 * fontScale).dp)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Column(Modifier.width(width)) {
                    Row { listOf("一", "二", "三", "四", "五", "六", "日").forEach { label ->
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Text(label, style = MaterialTheme.typography.labelSmall, color = Muted) }
                    } }
                    val offset = month.atDay(1).dayOfWeek.value - 1
                    repeat((offset + month.lengthOfMonth() + 6) / 7) { week ->
                        Row {
                            repeat(7) { weekday ->
                                val day = week * 7 + weekday - offset + 1
                                if (day !in 1..month.lengthOfMonth()) Spacer(Modifier.weight(1f)) else {
                                    val date = month.atDay(day)
                                    val key = date.toString()
                                    val active = date in first..last
                                    val amount = days[key]
                                    val value = if (amount == null && key in investmentDates) "投資" else if (amount == null) "—" else format(amount)
                                    Surface(Modifier.weight(1f).padding(1.dp), shape = RoundedCornerShape(8.dp),
                                        color = if (selected == key) MaterialTheme.colorScheme.secondaryContainer else Panel) {
                                        Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = active) { onDay(key) }
                                            .testTag("calendar-$key").semantics { contentDescription = "$key，" + when {
                                                !days.containsKey(key) && key in investmentDates -> "投資收付"
                                                !days.containsKey(key) -> "沒有符合交易"
                                                amount == null -> "金額無法加總"
                                                else -> "淨支出 $value 元"
                                            } }, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(day.toString(), color = if (active) Paper else Muted, fontWeight = if (selected == key) FontWeight.Bold else FontWeight.Normal)
                                            Text(value, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = if (amount == null) Muted else Accent)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
