package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.InvestmentEvent
import com.qbiexyz.mypocketfinance.core.InvestmentKind
import java.time.LocalDate

internal data class InvestmentFilter(
    val symbol: String? = null, val query: String = "", val kind: InvestmentKind? = null,
    val from: String? = null, val through: String? = null
) {
    fun matches(event: InvestmentEvent): Boolean =
        (symbol == null || event.symbol == symbol) &&
            (query.isBlank() || event.symbol.contains(query, true) || event.name.contains(query, true)) &&
            (kind == null || event.kind == kind) &&
            (from == null || event.date >= from) && (through == null || event.date <= through)
}

@Composable
internal fun investmentFilters(): InvestmentFilter {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf("") }
    var from by rememberSaveable { mutableStateOf<String?>(null) }
    var through by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    val dismiss = inputDismissAction()
    val kind = InvestmentKind.entries.firstOrNull { it.name == selected }
    val dates = if (from != null || through != null) "${from ?: "最早"} ～ ${through ?: "最近"}" else null
    val caption = listOfNotNull(kind?.uiName(), dates).joinToString(" · ").ifEmpty { "全部類型與日期" }
    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().testTag("investment-filter-query"),
        singleLine = true, label = { Text("代號或名稱") })
    ExpandableDetails(caption, "investment-filters") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceField("篩選紀錄類型", selected, listOf("") + InvestmentKind.entries.map { it.name },
                { if (it.isEmpty()) "全部類型" else InvestmentKind.valueOf(it).uiName() }, { selected = it })
            AdaptivePair(equal = true, first = { slot ->
                OutlinedButton({ dismiss(); picking = "from" }, slot.testTag("investment-filter-start")) {
                    Text(from ?: "起始日")
                }
            }, second = { slot ->
                OutlinedButton({ dismiss(); picking = "through" }, slot.testTag("investment-filter-end")) {
                    Text(through ?: "結束日")
                }
            })
            if (from != null && through != null && requireNotNull(from) > requireNotNull(through)) {
                Text("起始日不可晚於結束日。", color = Coral)
            }
            Text("依紀錄日期篩選，買賣依成交日。", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (query.isNotEmpty() || selected.isNotEmpty() || dates != null) {
        TextButton({ dismiss(); query = ""; selected = ""; from = null; through = null },
            Modifier.testTag("investment-filter-reset")) { Text("清除篩選") }
    }
    picking?.let { field ->
        val date = if (field == "from") from else through
        InvestmentDatePicker(date?.let(LocalDate::parse) ?: today(), { picking = null }) {
            if (field == "from") from = it.toString() else through = it.toString()
            picking = null
        }
    }
    return InvestmentFilter(query = query.trim(), kind = kind, from = from, through = through)
}
