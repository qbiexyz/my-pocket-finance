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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EntryDatePicker(date: String, busy: Boolean, cancel: () -> Unit, choose: (String) -> Unit) {
    val selected = runCatching { LocalDate.parse(date) }.getOrNull()?.takeIf { it.year in 1..9999 } ?: today()
    // Imported dates can be outside Material's default year range.
    val defaultYears = DatePickerDefaults.YearRange
    val years = minOf(selected.year, defaultYears.first)..maxOf(selected.year, defaultYears.last)
    val picker = rememberDatePickerState(
        initialSelectedDateMillis = selected.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        yearRange = years
    )
    DatePickerDialog(onDismissRequest = cancel, confirmButton = {
        TextButton(enabled = !busy && picker.selectedDateMillis != null, onClick = {
            picker.selectedDateMillis?.let { choose(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString()) }
        }) { Text("確認") }
    }, dismissButton = { TextButton(onClick = cancel) { Text("取消") } }) { DatePicker(picker) }
}

@Composable
internal fun ConfirmDiscardEntry(busy: Boolean, cancel: () -> Unit, discard: () -> Unit) {
    AlertDialog(onDismissRequest = cancel, title = { Text("尚未儲存") },
        text = { Text("這筆內容已變更，離開會放棄本次編輯。") },
        confirmButton = { TextButton(onClick = cancel, enabled = !busy) { Text("繼續編輯") } },
        dismissButton = { TextButton(onClick = discard, enabled = !busy) { Text("放棄離開", color = Coral) } })
}

@Composable
internal fun ConfirmDiscardSplits(count: Int, busy: Boolean, cancel: () -> Unit, discard: () -> Unit) {
    AlertDialog(onDismissRequest = cancel, title = { Text("改回單一分類？") },
        text = { Text("$count 筆拆分內容將從此表單移除，整筆金額保持不變。儲存前不會變更原交易。") },
        confirmButton = { TextButton(onClick = discard, enabled = !busy) { Text("改為單一分類") } },
        dismissButton = { TextButton(onClick = cancel) { Text("保留拆分") } })
}

@Composable
internal fun ConfirmAiDraft(
    snapshot: LedgerSnapshot, current: EntryDraft, draft: AiEntryDraft, nextCategory: String?,
    busy: Boolean, cancel: () -> Unit, apply: () -> Unit
) {
    fun categoryLabel(id: String?) = snapshot.categories.find { it.id == id }?.let(::categoryName).orEmpty()
    fun accountLabel(id: String?) = snapshot.accounts.find { it.id == id }?.name.orEmpty()
    val changes = listOf(
        "金額" to (current.amount to draft.amountMinor?.let(Ledger::inputAmount).orEmpty()),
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
    plan: FavoritePlan?, split: Boolean, busy: Boolean, cancel: () -> Unit, apply: (FavoritePlan) -> Unit
) {
    AlertDialog(onDismissRequest = { if (!busy) cancel() }, title = { Text("套用常用範本？") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(when {
                plan == null -> "這個常用項目已不存在，請重新選擇。"
                split -> "將以「${plan.item.title}」取代目前內容與拆分項目，保留已選日期。"
                else -> "名稱與備註改用「${plan.item.title}」，保留已選日期。"
            })
            if (plan != null) Text(plan.summary(exactMoneyFormatter()),
                Modifier.testTag("favorite-preview"), style = MaterialTheme.typography.bodyMedium, color = Accent)
        }
    }, confirmButton = {
        TextButton(onClick = { if (plan != null) apply(plan) }, enabled = !busy && plan != null,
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
