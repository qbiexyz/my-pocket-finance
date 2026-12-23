package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.data.FinancePreferences

@Composable
internal fun rememberFinancePreferences(): FinancePreferences {
    val context = LocalContext.current.applicationContext
    return remember(context) { FinancePreferences(context) }
}

@Composable
internal fun rememberExpenseAccount(snapshot: LedgerSnapshot): String? {
    val preferences = rememberFinancePreferences()
    return remember(preferences, snapshot.accounts) { preferences.expense(snapshot) }
}
@Composable
internal fun rememberSettlementAccount(snapshot: LedgerSnapshot): String? {
    val preferences = rememberFinancePreferences()
    return remember(preferences, snapshot.accounts) { preferences.settlement(snapshot) }
}
@Composable
internal fun rememberAutomaticSettlementAccount(snapshot: LedgerSnapshot): String? {
    val preferences = rememberFinancePreferences()
    return remember(preferences, snapshot.accounts) { preferences.automaticSettlement(snapshot) }
}

@Composable
internal fun AccountDefaultsSheet(snapshot: LedgerSnapshot, threshold: Long, close: () -> Unit, save: (Long) -> Unit) {
    val prefs = rememberFinancePreferences()
    val accounts = snapshot.accounts.filterNot { it.archived }
    val banks = accounts.filter { it.kind == AccountKind.BANK }
    var expense by rememberSaveable { mutableStateOf(prefs.expense(snapshot)) }
    var bank by rememberSaveable { mutableStateOf(prefs.settlement(snapshot)) }
    var automatic by rememberSaveable { mutableStateOf(prefs.automaticSettlement(snapshot)) }
    var amount by rememberSaveable { mutableStateOf(Ledger.formatAmount(threshold).removeSuffix(".00")) }
    val value = runCatching { Ledger.parseAmount(amount) }.getOrNull()?.takeIf { it >= 0 }
    EditorSheet("預設帳戶與交割提醒", close, footer = {
        Button(onClick = {
            prefs.select(expense, bank, automatic)
            save(requireNotNull(value))
            close()
        }, enabled = value != null, modifier = Modifier.padding(16.dp).fillMaxWidth().heightIn(min = 50.dp).testTag("save-account-defaults")) { Text("儲存") }
    }) {
        if (accounts.isNotEmpty()) ChoiceField("日常付款帳戶", accounts.find { it.id == expense }, accounts, { it.name }, { expense = it.id })
        if (banks.isNotEmpty()) ChoiceField("預設交割帳戶", banks.find { it.id == bank }, banks, { it.name }, { bank = it.id })
        if (bank != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("台股交割採 T+2")
                    val current = banks.find { it.id == automatic && it.id != bank }
                    Text(if (current == null) "此帳戶新交易自動估算交割日，成交價金取整元。"
                         else "目前套用於${current.name}。開啟後改用此帳戶，成交價金取整元。",
                         style = MaterialTheme.typography.bodySmall, color = Muted)
                }
                Switch(checked = automatic == bank, onCheckedChange = { automatic = if (it) bank else null },
                    modifier = Modifier.testTag("tw-auto-settlement"))
            }
        }
        OutlinedTextField(amount, { amount = it }, Modifier.fillMaxWidth().testTag("settlement-threshold"),
            label = { Text("交割安全餘額（NT$）") }, isError = value == null, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            supportingText = { Text(if (value == null) "請填入非負數，最多兩位小數" else "低於此金額時提醒，設為 0 只提醒不足或待確認。") })
        Text("安全餘額適用於預設交割帳戶和未來七天含今日有交割的銀行，任何扣款低於門檻都會提醒。所有銀行餘額不足或交割款待確認時也會提醒。只在 App 內顯示。", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}
