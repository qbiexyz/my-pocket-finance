package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.YearMonth

@Composable
internal fun MonthSelector(month: YearMonth, onChange: (YearMonth) -> Unit) = MonthSelector(month, onChange, "")

@Composable
internal fun MonthSelector(month: YearMonth, onChange: (YearMonth) -> Unit, tagPrefix: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    val current = YearMonth.from(rememberLedgerToday())
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onChange(month.minusMonths(1)) }, enabled = month > YearMonth.of(1, 1)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "上一個月") }
            TextButton(onClick = { open = true }, modifier = Modifier.weight(1f).testTag("${tagPrefix}choose-month")) {
                Text("${month.year} 年 ${month.monthValue} 月", style = MaterialTheme.typography.titleMedium)
            }
            IconButton(onClick = { onChange(month.plusMonths(1)) }, enabled = month < YearMonth.of(9999, 12)) { Icon(Icons.AutoMirrored.Filled.ArrowForward, "下一個月") }
        }
        if (month != current) TextButton(onClick = { onChange(current) }, modifier = Modifier.align(Alignment.CenterHorizontally).testTag("current-month"), contentPadding = PaddingValues(horizontal = 12.dp)) { Text("回到本月") }
    }
    if (open) MonthPickerDialog(month, { open = false }) { onChange(it); open = false }
}

@Composable
internal fun MonthPickerDialog(month: YearMonth, onDismiss: () -> Unit, onChange: (YearMonth) -> Unit) {
        var yearText by rememberSaveable { mutableStateOf(month.year.toString()) }
        val current = YearMonth.from(rememberLedgerToday())
        val year = yearText.toIntOrNull()?.takeIf { it in 1..9999 }
        AlertDialog(onDismissRequest = onDismiss, title = { Text("選擇月份") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { yearText = (requireNotNull(year) - 1).toString() }, enabled = year != null && year > 1) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "上一年") }
                    OutlinedTextField(yearText, { if (it.length <= 4 && it.all(Char::isDigit)) yearText = it }, Modifier.weight(1f).testTag("month-year"), label = { Text("年份") }, singleLine = true, isError = year == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    IconButton(onClick = { yearText = (requireNotNull(year) + 1).toString() }, enabled = year != null && year < 9999) { Icon(Icons.AutoMirrored.Filled.ArrowForward, "下一年") }
                }
                (1..12).chunked(3).forEach { months ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        months.forEach { value ->
                            val chosen = year == month.year && value == month.monthValue
                            val isCurrent = year == current.year && value == current.monthValue
                            OutlinedButton(onClick = { onChange(YearMonth.of(requireNotNull(year), value)) }, enabled = year != null,
                                modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag("month-option-$value").semantics { selected = chosen },
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (chosen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                    contentColor = if (chosen) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary),
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    if (chosen) Icon(Icons.Default.Check, "已選月份", Modifier.size(16.dp))
                                    Text("$value 月")
                                    if (isCurrent) Text("本月", style = MaterialTheme.typography.labelSmall, modifier = Modifier.testTag("month-current-indicator"))
                                }
                            }
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { onChange(current) }) { Text("回到本月") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}
