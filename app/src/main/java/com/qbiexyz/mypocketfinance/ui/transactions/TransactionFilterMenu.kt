@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*

@Composable
internal fun TransactionFilterMenu(
    snapshot: LedgerSnapshot, type: TransactionType?, majors: List<String>, excluded: List<String>, accounts: List<String>,
    onType: (TransactionType?) -> Unit, onMajor: (String) -> Unit, onMinor: (Category) -> Unit,
    onAccount: (String) -> Unit, onClear: () -> Unit, amount: TransactionAmount?, onAmount: (TransactionAmount?) -> Unit,
    query: String, onShortcut: (TransactionFilter) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf("main") }
    var selectedMajor by remember { mutableStateOf<String?>(null) }
    val dismissInput = inputDismissAction()
    val format = exactMoneyFormatter()
    val count = (if (amount == null) 0 else 1) + (if (type == null) 0 else 1) + majors.size + accounts.size
    val scroll = remember(page, selectedMajor) { ScrollState(0) }
    Box {
        OutlinedButton(onClick = { dismissInput(); page = "main"; open = true }, modifier = Modifier.heightIn(min = 56.dp).testTag("transaction-filters"), contentPadding = PaddingValues(horizontal = 10.dp)) {
            Text(if (count == 0) "篩選" else "篩選 $count", color = if (count == 0) Muted else Accent)
            Icon(Icons.Default.ArrowDropDown, null, Modifier.size(20.dp))
        }
        if (open) ModalBottomSheet(onDismissRequest = { open = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Panel) {
          Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
           Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
               Text("篩選交易", Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
               if (page == "main") TextButton(onClick = { page = "shortcuts" }, modifier = Modifier.testTag("filter-shortcuts")) { Text("常用篩選") }
           }
           Column(Modifier.weight(1f, fill = false).verticalScroll(scroll).padding(horizontal = 8.dp)) {
            if (page != "main") {
                DropdownMenuItem(text = { Text(when (page) {
                    "minors" -> selectedMajor.orEmpty()
                    "categories" -> "大小分類"
                    "amount" -> "整筆交易金額"
                    "shortcuts" -> "常用篩選"
                    else -> "帳戶"
                }, fontWeight = FontWeight.SemiBold) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) }, modifier = Modifier.testTag("filter-back"),
                    onClick = { page = if (page == "minors") "categories" else "main" })
                HorizontalDivider()
            }
            when (page) {
                "main" -> {
                    Text("交易類型", Modifier.padding(16.dp, 8.dp), color = Muted, style = MaterialTheme.typography.labelMedium)
                    FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(type == null, { onType(null) }, label = { Text("全部") }, modifier = Modifier.testTag("type-all"))
                        TransactionType.entries.forEach { option ->
                            FilterChip(type == option, { onType(option) }, label = { Text(typeLabel(option)) }, modifier = Modifier.testTag("type-${option.name}"))
                        }
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Column {
                        Text("大小分類")
                        Text(if (majors.isEmpty()) "全部分類" else majors.joinToString("、"), color = Muted, style = MaterialTheme.typography.labelSmall)
                    } }, leadingIcon = { Icon(Icons.Default.Category, null) }, trailingIcon = { Icon(Icons.Default.ChevronRight, null) }, modifier = Modifier.testTag("category-filter"), onClick = { page = "categories" })
                    DropdownMenuItem(text = { Column {
                        Text("帳戶")
                        Text(if (accounts.isEmpty()) "全部帳戶" else snapshot.accounts.filter { it.id in accounts }.joinToString("、") { it.name }, color = Muted, style = MaterialTheme.typography.labelSmall)
                    } }, leadingIcon = { Icon(Icons.Default.AccountBalanceWallet, null) }, trailingIcon = { Icon(Icons.Default.ChevronRight, null) }, modifier = Modifier.testTag("account-filter"), onClick = { page = "accounts" })
                    DropdownMenuItem(text = { Text(amount?.label(format) ?: "整筆交易金額") },
                        leadingIcon = { Icon(Icons.Default.Calculate, null) }, trailingIcon = { Icon(Icons.Default.ChevronRight, null) },
                        modifier = Modifier.testTag("amount-filter"), onClick = { page = "amount" })
                    TextButton(onClick = onClear, modifier = Modifier.padding(horizontal = 8.dp).testTag("clear-filters")) { Text("清除篩選") }
                }
                "amount" -> AmountFilterFields(amount) { onAmount(it); page = "main" }
                "shortcuts" -> FilterShortcutsPage(snapshot, FilterShortcut.capture(snapshot, type, query, accounts, majors, excluded, amount)) {
                    dismissInput()
                    onShortcut(it)
                    open = false
                }
                "categories" -> {
                    Text("先選大分類，再點名稱細選小分類。可複選；分類篩選包含支出與退款。", Modifier.padding(16.dp, 12.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
                    snapshot.categories.groupBy { it.major }.forEach { (major, children) ->
                        val chosen = major in majors
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(chosen, { onMajor(major) }, modifier = Modifier.semantics { contentDescription = "選取大分類 $major" })
                            Row(Modifier.weight(1f).clickable {
                                if (chosen) { selectedMajor = major; page = "minors" } else onMajor(major)
                            }.padding(vertical = 12.dp, horizontal = 8.dp).testTag("filter-major-$major"), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(major)
                                    Text(if (!chosen) "${children.size} 個小分類" else if (children.none { it.id in excluded }) "全部小分類" else "已選 ${children.count { it.id !in excluded }} / ${children.size}", color = Muted, style = MaterialTheme.typography.labelSmall)
                                }
                                if (chosen) Icon(Icons.Default.ChevronRight, "細選 $major", tint = Accent)
                            }
                        }
                    }
                    if (snapshot.categories.isEmpty()) Text("尚未建立分類", Modifier.padding(16.dp), color = Muted)
                }
                "minors" -> {
                    val major = selectedMajor
                    val children = snapshot.categories.filter { it.major == major }
                    Text("勾選要保留的小分類；取消最後一項會取消這個大分類。", Modifier.padding(16.dp, 12.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
                    children.forEach { child ->
                        MenuCheckRow(child.minor + if (child.archived) "（已封存）" else "", child.id !in excluded && major in majors, "filter-minor-${child.id}") {
                            onMinor(child)
                            if (children.count { it.id !in excluded } == 1 && child.id !in excluded) page = "categories"
                        }
                    }
                }
                "accounts" -> {
                    Text("可複選，包含轉入與轉出；同筆交易只計一次。", Modifier.padding(16.dp, 12.dp), color = Muted, style = MaterialTheme.typography.bodySmall)
                    LedgerInsights.preferredAccounts(snapshot.accounts).forEach { account ->
                        MenuCheckRow(account.name + if (account.archived) "（已封存）" else "", account.id in accounts, "filter-account-${account.id}") { onAccount(account.id) }
                    }
                }
            }
           }
            HorizontalDivider()
            if (page != "amount") Button(onClick = { open = false }, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth().heightIn(min = 52.dp).testTag("finish-filters")) { Text("完成篩選") }
          }
        }
    }
}

@Composable
private fun MenuCheckRow(label: String, checked: Boolean, tag: String, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = { onToggle() }).testTag(tag).padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null)
        Text(label, Modifier.weight(1f).padding(vertical = 12.dp))
    }
}

@Composable
private fun AmountFilterFields(current: TransactionAmount?, onApply: (TransactionAmount?) -> Unit) {
    var mode by rememberSaveable { mutableStateOf(current?.mode ?: AmountMode.EQ) }
    var first by rememberSaveable { mutableStateOf(current?.first?.let(Ledger::inputAmount).orEmpty()) }
    var last by rememberSaveable { mutableStateOf(current?.takeIf { it.mode == AmountMode.BETWEEN }?.last?.let(Ledger::inputAmount).orEmpty()) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val dismissInput = inputDismissAction()
    Column(Modifier.fillMaxWidth().imePadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AmountMode.entries.forEach { option ->
                FilterChip(mode == option, { mode = option; error = null }, label = { Text(option.label) })
            }
        }
        if (mode != AmountMode.ANY) OutlinedTextField(first, { first = it; error = null }, Modifier.fillMaxWidth().testTag("amount-first"),
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            label = { Text(if (mode == AmountMode.BETWEEN) "起始金額（含）" else "金額") })
        if (mode == AmountMode.BETWEEN) OutlinedTextField(last, { last = it; error = null }, Modifier.fillMaxWidth().testTag("amount-last"),
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), label = { Text("結束金額（含）") })
        error?.let { Text(it, color = Coral) }
        Button(onClick = {
            try {
                val selection = TransactionAmount.parse(mode, if (mode == AmountMode.ANY) "" else first, if (mode == AmountMode.BETWEEN) last else "")
                dismissInput(); onApply(selection)
            } catch (e: IllegalArgumentException) { error = e.message }
        }, modifier = Modifier.fillMaxWidth().testTag("apply-amount")) { Text("套用金額條件") }
    }
}
