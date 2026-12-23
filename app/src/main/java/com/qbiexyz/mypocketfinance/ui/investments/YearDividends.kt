package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.InvestmentEvent
import com.qbiexyz.mypocketfinance.core.InvestmentKind
import com.qbiexyz.mypocketfinance.core.Portfolio
import java.time.LocalDate

@Composable
internal fun YearDividends(events: List<InvestmentEvent>, portfolio: Portfolio, today: LocalDate) {
    val received = remember(events, today) {
        val last = today.toString()
        events.filter { it.kind == InvestmentKind.DIVIDEND && it.cashDate <= last }
            .sortedByDescending { it.cashDate }.groupBy { it.cashDate.take(4).toInt() }
    }
    var selected by rememberSaveable(today.year) { mutableIntStateOf(today.year) }
    val year = selected.takeIf { it in received } ?: today.year
    val byMonth = remember(received, year) { received[year].orEmpty().groupBy { it.cashDate.take(7) } }
    val hidden = LocalAmountsHidden.current
    val format = moneyFormatter()
    val total = remember(byMonth) { byMonth.values.sumOf { rows -> rows.sumOf { it.amountMinor.toBigInteger() } } }
    val value = if (hidden) "••••" else money(total)
    val period = if (year == today.year) "今年" else "$year 年"
    ExpandableDetails("${period}實收股息　NT$ $value", "investment-year-dividends") {
        val names = remember(portfolio) { portfolio.positions.associate { it.symbol to it.name } }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (received.keys.any { it < today.year }) {
                val years = (received.keys + today.year).sortedDescending()
                ChoiceField("股息入帳年度", year, years, { "$it 年" }, { selected = it })
            }
            if (byMonth.isEmpty()) Text("今年尚無股息入帳", color = Muted, style = MaterialTheme.typography.bodySmall)
            for ((month, rows) in byMonth) {
                Text(month, color = Muted, style = MaterialTheme.typography.labelMedium)
                for (e in rows) {
                    val title = listOf(e.symbol, e.name.ifBlank { names[e.symbol].orEmpty() }).filter { it.isNotBlank() }
                        .distinct().joinToString(" · ")
                    AdaptivePair(first = { slot -> Text("${e.cashDate.takeLast(2)} 日　$title", slot, color = Paper) },
                        second = { slot -> Text("NT$ ${format(e.amountMinor)}", slot, color = Paper) })
                }
            }
        }
    }
}
