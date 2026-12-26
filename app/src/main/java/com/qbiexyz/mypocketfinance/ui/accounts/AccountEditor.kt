@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import com.qbiexyz.mypocketfinance.core.*
import java.util.UUID
import kotlinx.coroutines.launch

@Composable
internal fun AccountEditor(snapshot: LedgerSnapshot, original: Account?, busy: Boolean, feedback: String?, onClose: () -> Unit,
    allowedKinds: List<AccountKind> = AccountKind.entries, onSave: (Account) -> Unit) {
    val id = rememberSaveable { original?.id ?: UUID.randomUUID().toString() }
    var name by rememberSaveable { mutableStateOf(original?.name.orEmpty()) }
    val defaultKind = original?.kind ?: AccountKind.BANK.takeIf { it in allowedKinds } ?: allowedKinds.first()
    var kind by rememberSaveable { mutableStateOf(defaultKind) }
    var opening by rememberSaveable { mutableStateOf(Ledger.inputAmount(original?.openingMinor ?: 0)) }
    var error by remember { mutableStateOf<String?>(null) }
    var archiveConfirm by remember { mutableStateOf(false) }
    var openingConfirm by remember { mutableStateOf<Account?>(null) }
    val dirty = name.trim() != original?.name.orEmpty() || kind != defaultKind || canonicalAmount(opening) != (original?.openingMinor ?: 0).toString()
    val close = rememberFormClose(dirty, busy, onClose)
    val anchors = remember { List(2) { BringIntoViewRequester() } }
    val scope = rememberCoroutineScope()
    val hasHistory = (snapshot.transactions + snapshot.trash.map { it.transaction }).any { it.fromAccountId == id || it.toAccountId == id }
    fun save() {
        var field = 0
        try {
            require(name.isNotBlank()) { "請輸入帳戶名稱。" }
            require(snapshot.accounts.none { it.id != id && it.name.equals(name.trim(), ignoreCase = true) }) { "已經有同名帳戶，請換個名稱。" }
            field = 1
            val account = Account(id, name.trim(), kind, Ledger.parseAmount(opening), original?.archived ?: false)
            val errors = Ledger.validate(snapshot.copy(accounts = snapshot.accounts.filterNot { it.id == id } + account))
            require(errors.isEmpty()) { errors.firstOrNull().orEmpty() }
            error = null
            if (original != null && account.openingMinor != original.openingMinor) openingConfirm = account else onSave(account)
        } catch (e: IllegalArgumentException) {
            error = e.message
            scope.launch { anchors[field].bringIntoView() }
        }
    }
    EditorSheet(if (original == null) "新增帳戶" else "編輯帳戶", close, closeEnabled = !busy, footer = {
        FormFooter(busy, error, feedback, "儲存帳戶", "save-account", ::save)
    }) {
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().bringIntoViewRequester(anchors[0]).testTag("account-name"), label = { Text("帳戶名稱") }, singleLine = true, enabled = !busy)
        ChoiceField("帳戶類型", kind, allowedKinds, ::kindLabel, { kind = it }, !busy && !hasHistory && allowedKinds.size > 1)
        if (hasHistory) Text("此帳戶已有交易，帳戶類型固定，以維持歷史計算一致。", color = Muted, style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(opening, { opening = it }, Modifier.fillMaxWidth().bringIntoViewRequester(anchors[1]).testTag("account-opening"), label = { Text(if (kind == AccountKind.CREDIT) "期初未繳金額" else "期初餘額") }, prefix = { Text("NT$ ") }, trailingIcon = { TextButton(enabled = !busy, onClick = { opening = if (opening.startsWith('-')) opening.removePrefix("-") else "-" + opening.removePrefix("+") }) { Text("±") } }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), enabled = !busy, supportingText = { Text(if (kind == AccountKind.CREDIT) "正數代表卡債；溢繳可按 ± 切換成負數。" else "第一筆交易發生前的餘額，之後依交易計算。") })
        if (original != null) {
            Text("若帳戶來自 Sheet，請保留已核對的期初值。更改會影響目前餘額，請勿用來抵銷交易差異。", color = Muted, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { archiveConfirm = true }, enabled = !busy && !dirty, modifier = Modifier.fillMaxWidth()) { Text(if (original.archived) "重新啟用帳戶" else "封存帳戶") }
            if (dirty) Text("請先儲存或放棄編輯，再變更封存狀態。", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    openingConfirm?.let { account ->
        AlertDialog(onDismissRequest = { if (!busy) openingConfirm = null }, title = { Text("確認更改期初金額？") }, text = { Text("「${account.name}」的期初金額將從 NT$ ${exactMoneyFormatter()(original?.openingMinor ?: 0)} 改成 NT$ ${exactMoneyFormatter()(account.openingMinor)}。\n\n這會改變目前餘額；不會修改任何交易。") }, confirmButton = { TextButton(enabled = !busy, onClick = { openingConfirm = null; onSave(account) }) { Text("確認更改") } }, dismissButton = { TextButton(enabled = !busy, onClick = { openingConfirm = null }) { Text("取消") } })
    }
    if (archiveConfirm && original != null) AlertDialog(onDismissRequest = { if (!busy) archiveConfirm = false }, title = { Text(if (original.archived) "重新啟用帳戶？" else "封存帳戶？") }, text = { Text(if (original.archived) "「${original.name}」將重新出現在記帳選單。" else "歷史交易與餘額會保留，但新增交易不再提供此帳戶。之後可重新啟用。") }, confirmButton = { TextButton(enabled = !busy, onClick = { archiveConfirm = false; onSave(original.copy(archived = !original.archived)) }) { Text("確認") } }, dismissButton = { TextButton(enabled = !busy, onClick = { archiveConfirm = false }) { Text("取消") } })
}
