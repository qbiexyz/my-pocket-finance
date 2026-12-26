@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.AmountCalculator
import com.qbiexyz.mypocketfinance.core.Ledger

@Composable
internal fun AmountCalculatorSheet(initial: String, onClose: () -> Unit, onApply: (String) -> Unit) {
    var expression by rememberSaveable { mutableStateOf(initial) }
    val result = remember(expression) { runCatching { AmountCalculator.calculate(expression) } }
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val maximumHeight = with(LocalDensity.current) { windowHeight.toDp() * .8f }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().heightIn(max = maximumHeight).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("金額計算機", style = MaterialTheme.typography.titleLarge)
            Text(expression.ifEmpty { "0" }, Modifier.testTag("calculator-expression"), style = MaterialTheme.typography.headlineSmall, maxLines = 3)
            Text(result.fold({ "= ${exactMoney(it)}" }, { it.message ?: "請檢查算式" }), Modifier.testTag("calculator-result"), color = if (result.isSuccess) Accent else Muted)
            listOf(listOf("7", "8", "9", "÷"), listOf("4", "5", "6", "×"), listOf("1", "2", "3", "−"), listOf("0", ".", "⌫", "+")).forEach { keys ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { keys.forEach { key ->
                    OutlinedButton(onClick = { if (key == "⌫") expression = expression.dropLast(1) else if (expression.length < 200) expression += key },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("calculator-key-$key"), contentPadding = PaddingValues(4.dp)) { Text(key) }
                } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = { expression = "" }, modifier = Modifier.testTag("calculator-clear")) { Text("清除") }
                Button(onClick = { result.getOrNull()?.let { onApply(Ledger.inputAmount(it)) } }, enabled = result.isSuccess,
                    modifier = Modifier.weight(1f).testTag("calculator-apply")) { Text("套用金額") }
            }
        }
    }
}
