@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.MonthRange
import java.time.YearMonth

@Composable
internal fun TransactionPeriodSelector(month: YearMonth, allMonths: Boolean, period: MonthRange?, onMonth: (YearMonth) -> Unit, onAll: () -> Unit, onRange: (MonthRange) -> Unit) {
    var panel by rememberSaveable { mutableStateOf<String?>(null) }
    val single = !allMonths && period == null
    val current = YearMonth.from(rememberLedgerToday())
    val dismissInput = inputDismissAction()
    Row(Modifier.fillMaxWidth().testTag("transaction-period-row").horizontalAction(single) { moveMonth(month, it, onMonth) }, verticalAlignment = Alignment.CenterVertically) {
        if (single) IconButton(onClick = { dismissInput(); onMonth(month.minusMonths(1)) }, enabled = month > YearMonth.of(1, 1)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "上一個月") }
        TextButton(onClick = { dismissInput(); panel = "options" }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)
            .testTag(if (single) "choose-month" else if (allMonths) "transactions-all-period" else "transactions-period")) {
            if (single) MonthLabel(month) else Text(if (allMonths) "全部月份" else periodLabel(requireNotNull(period)), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(4.dp)); Icon(Icons.Default.ExpandMore, null, Modifier.size(18.dp))
        }
        if (single) IconButton(onClick = { dismissInput(); onMonth(month.plusMonths(1)) }, enabled = month < YearMonth.of(9999, 12)) { Icon(Icons.AutoMirrored.Filled.ArrowForward, "下一個月") }
    }
    when (panel) {
        "options" -> ModalBottomSheet(onDismissRequest = { panel = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Panel) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Text("查看期間", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 12.dp))
                listOf(Triple("單月", "month", single), Triple("全部月份", "all", allMonths), Triple("自訂月份區間", "range", !allMonths && period != null)).forEach { (label, choice, chosen) ->
                    DropdownMenuItem(text = { Text(label, color = if (chosen) Accent else Paper) },
                        leadingIcon = { Icon(if (chosen) Icons.Default.RadioButtonChecked else Icons.Default.RadioButtonUnchecked, null, tint = if (chosen) Accent else Muted) },
                        modifier = Modifier.testTag("period-option-$choice").semantics { selected = chosen },
                        onClick = { if (choice == "all") { onAll(); panel = null } else panel = choice })
                }
                if (!single || month != current) TextButton(onClick = { onMonth(current); panel = null }, modifier = Modifier.fillMaxWidth().testTag("period-current-month")) { Text("回到本月") }
            }
        }
        "month" -> MonthPickerDialog(month, { panel = null }) { onMonth(it); panel = null }
        "range" -> MonthRangeDialog(period ?: MonthRange(month, month), { panel = null }) { onRange(it); panel = null }
    }
}
