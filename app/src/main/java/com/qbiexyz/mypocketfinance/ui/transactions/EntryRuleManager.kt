package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.qbiexyz.mypocketfinance.core.LedgerSnapshot

@Composable
internal fun EntryRuleManager(snapshot: LedgerSnapshot, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val rules = remember(context) { EntryTitleRules(context) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    val names = remember(snapshot.quickNames, result, selected) {
        (snapshot.quickNames + rules.titles()).distinctBy { it.trim().lowercase() }
    }
    val name = selected
    if (name == null) {
        EditorSheet("名稱帶入規則", close) {
            Text("只用於本機新增一般支出。更改規則不會改動舊交易，移除常用名稱也不會刪除規則。", color = Muted)
            result?.let { Text(it, color = Mint) }
            if (names.isEmpty()) Text("尚未記住任何規則。可先在記帳時勾選記住分類或帳戶。", color = Muted)
            names.forEach { label ->
                val category = rules.category(label, snapshot.categories)
                val account = rules.account(label, snapshot.accounts)
                val detail = listOfNotNull(
                    snapshot.categories.find { it.id == category }?.let { "${it.major}／${it.minor}" },
                    snapshot.accounts.find { it.id == account }?.name
                ).joinToString(" · ")
                TextButton(onClick = { selected = label; result = null }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(label)
                        Text(detail.ifEmpty { "未設定或已封存" }, color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        return
    }
    val categories = snapshot.categories.filterNot { it.archived }
    val accounts = snapshot.accounts.filterNot { it.archived }
    var category by rememberSaveable(name) { mutableStateOf(rules.category(name, categories)) }
    var account by rememberSaveable(name) { mutableStateOf(rules.account(name, accounts)) }
    var changeCategory by rememberSaveable(name) { mutableStateOf(false) }
    var changeAccount by rememberSaveable(name) { mutableStateOf(false) }
    var clear by rememberSaveable(name) { mutableStateOf(false) }
    EditorSheet(name, { selected = null }) {
        Text("只修改在這裡重新選擇的欄位。", color = Muted)
        ChoiceField("帶入分類", category, listOf("") + categories.map { it.id },
            { id -> categories.find { it.id == id }?.let { "${it.major}／${it.minor}" } ?: "不帶入分類" },
            { category = it; changeCategory = true }, placeholder = "未設定或已封存")
        ChoiceField("帶入帳戶", account, listOf("") + accounts.map { it.id },
            { id -> accounts.find { it.id == id }?.name ?: "沿用預設帳戶" },
            { account = it; changeAccount = true }, placeholder = "未設定或已封存")
        Button(onClick = {
            if (changeCategory) rules.rememberCategory(name, category?.ifBlank { null })
            if (changeAccount) rules.rememberAccount(name, account?.ifBlank { null })
            result = "已更新「$name」"
            selected = null
        }, enabled = changeCategory || changeAccount, modifier = Modifier.fillMaxWidth()) { Text("儲存規則") }
        TextButton(onClick = { clear = true }, modifier = Modifier.fillMaxWidth()) { Text("清除兩項規則", color = Coral) }
    }
    if (clear) AlertDialog(onDismissRequest = { clear = false }, title = { Text("清除「$name」的帶入規則？") },
        text = { Text("常用名稱和已記錄的交易都會保留。") },
        confirmButton = { TextButton(onClick = {
            rules.rememberCategory(name, null)
            rules.rememberAccount(name, null)
            result = "已清除「$name」的規則"
            selected = null
        }) { Text("清除", color = Coral) } },
        dismissButton = { TextButton(onClick = { clear = false }) { Text("取消") } })
}
