package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.ai.AiEntryDraft
import com.qbiexyz.mypocketfinance.core.*

@Composable
internal fun ConfirmAiDraft(
    snapshot: LedgerSnapshot, current: EntryDraft, draft: AiEntryDraft, nextCategory: String?,
    busy: Boolean, cancel: () -> Unit, apply: () -> Unit
) {
    fun categoryLabel(id: String?) = snapshot.categories.find { it.id == id }?.let(::categoryName).orEmpty()
    fun accountLabel(id: String?) = snapshot.accounts.find { it.id == id }?.name.orEmpty()
    val changes = listOf(
        "金額" to (current.amount to draft.amountMinor?.let(Ledger::formatAmount).orEmpty()),
        "名稱" to (current.title to draft.title),
        "分類" to (categoryLabel(current.category) to categoryLabel(nextCategory)),
        "付款帳戶" to (accountLabel(current.from) to accountLabel(draft.accountId)),
        "日期" to (current.date.orEmpty() to draft.date), "備註" to (current.note to "")
    )
    AlertDialog(onDismissRequest = cancel, title = { Text("套用記帳草稿？") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            changes.filter { it.second.first != it.second.second }.forEach { (label, values) ->
                Text("$label　${values.first.ifEmpty { "空白" }} → ${values.second.ifEmpty { "空白" }}")
            }
            if (current.split) Text("拆分 ${current.parts.size} 項 → 單一分類")
            if (current.makeFavorite) Text("取消同時存為常用項目")
            if (draft.defaultAccount || draft.defaultDate) Text(listOfNotNull(
                "使用預設付款帳戶".takeIf { draft.defaultAccount }, "日期預設今天".takeIf { draft.defaultDate }
            ).joinToString("、"), color = Muted)
        }
    }, confirmButton = {
        TextButton(onClick = apply, enabled = !busy, modifier = Modifier.testTag("confirm-apply-ai")) { Text("套用草稿") }
    }, dismissButton = {
        TextButton(onClick = cancel, enabled = !busy, modifier = Modifier.testTag("cancel-apply-ai")) { Text("保留目前內容") }
    })
}

@Composable
internal fun ConfirmFavorite(
    item: Favorite?, keepAmount: Boolean, split: Boolean, busy: Boolean, cancel: () -> Unit, apply: (Favorite) -> Unit
) {
    AlertDialog(onDismissRequest = { if (!busy) cancel() }, title = { Text("套用常用範本？") }, text = {
        Text(when {
            item == null -> "這個常用項目已不存在，請重新選擇。"
            keepAmount -> "保留已輸入的金額與日期，其餘內容改用「${item.title}」。"
            else -> "將以「${item.title}」取代目前內容${if (split) "與拆分項目" else ""}，保留已選日期。"
        })
    }, confirmButton = {
        TextButton(onClick = { if (item != null) apply(item) }, enabled = !busy && item != null,
            modifier = Modifier.testTag("confirm-apply-favorite")) { Text("套用") }
    }, dismissButton = {
        TextButton(onClick = cancel, enabled = !busy, modifier = Modifier.testTag("cancel-apply-favorite")) { Text("保留目前內容") }
    })
}

@Composable
internal fun ConfirmDuplicate(
    snapshot: LedgerSnapshot, candidate: Transaction, busy: Boolean, cancel: () -> Unit, save: () -> Unit
) {
    val matches = DuplicateTransactions.matches(snapshot, candidate)
    val format = moneyFormatter()
    var preview by remember(candidate) { mutableStateOf(false) }
    if (preview) TransactionPreviewSheet(snapshot, matches, cancel)
    else AlertDialog(onDismissRequest = cancel, title = { Text("可能重複記帳") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("已有 ${matches.size} 筆同日、同帳戶、同金額與名稱的${typeLabel(candidate.type)}。")
            Text("${candidate.title} · NT$ ${format(candidate.amountMinor)}")
            OutlinedButton(onClick = { preview = true }, modifier = Modifier.fillMaxWidth().testTag("duplicate-preview")) {
                Text("查看既有紀錄")
            }
        }
    }, confirmButton = {
        TextButton(onClick = save, enabled = !busy, modifier = Modifier.testTag("duplicate-save-anyway")) { Text("仍要儲存") }
    }, dismissButton = {
        TextButton(onClick = cancel, modifier = Modifier.testTag("duplicate-cancel")) { Text("返回編輯") }
    })
}
