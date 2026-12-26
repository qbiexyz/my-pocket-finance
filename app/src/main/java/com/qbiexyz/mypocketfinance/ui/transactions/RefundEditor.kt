@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.time.Instant
import java.time.ZoneOffset
import java.time.LocalDate

@Composable
internal fun RefundEditor(snapshot: LedgerSnapshot, initial: Transaction, editing: Boolean, busy: Boolean, feedback: String?, onClose: () -> Unit, onSave: (Transaction) -> Unit, onDelete: () -> Unit) {
    val expense = snapshot.transactions.find { it.id == initial.refundedTransactionId }
    val displayParts = expense?.splits.orEmpty()
    val initialParts = displayParts.map { part -> initial.splits.find { it.id == part.id }?.let { Ledger.inputAmount(it.amountMinor) } ?: "0" }
    val remaining = expense?.let { Refunds.remaining(snapshot, it, initial.id) }.orEmpty()
    var amount by rememberSaveable { mutableStateOf(Ledger.inputAmount(initial.amountMinor)) }
    var parts by rememberSaveable { mutableStateOf(initialParts) }
    var title by rememberSaveable { mutableStateOf(initial.title) }
    var date by rememberSaveable { mutableStateOf(initial.date) }
    var account by rememberSaveable { mutableStateOf(initial.toAccountId) }
    var note by rememberSaveable { mutableStateOf(initial.note) }
    var error by remember { mutableStateOf<String?>(null) }
    var errorField by remember { mutableStateOf<String?>(null) }
    var closeConfirm by rememberSaveable { mutableStateOf(false) }
    var dateOpen by rememberSaveable { mutableStateOf(false) }
    var calculator by rememberSaveable { mutableStateOf(false) }
    var previewOriginal by rememberSaveable { mutableStateOf(false) }
    val dirty = !editing || amount != Ledger.inputAmount(initial.amountMinor) || parts != initialParts || title != initial.title || date != initial.date || account != initial.toAccountId || note != initial.note
    val requestClose = { if (!busy) { if (dirty) closeConfirm = true else onClose() } }
    fun partAmount(index: Int): Long {
        val value = if (parts[index].isBlank()) 0 else Ledger.parseAmount(parts[index])
        require(value >= 0) { "退款金額不可為負數" }
        val available = remaining.find { it.id == displayParts[index].id }?.amountMinor ?: 0L
        require(value <= available) { "此項退款不可超過剩餘可退金額 ${exactMoney(available)}" }
        return value
    }
    fun refundAmount(): Long {
        val minor = if (initial.splits.isEmpty()) Ledger.parseAmount(amount)
            else displayParts.indices.fold(0L) { sum, index -> Math.addExact(sum, partAmount(index)) }
        require(minor > 0) { "退款金額必須大於 0" }
        require(minor <= remaining.sumOf { it.amountMinor }) { "退款不可超過剩餘可退金額" }
        return minor
    }
    fun checkField(field: String) {
        when {
            field.startsWith("part-") -> partAmount(field.removePrefix("part-").toInt())
            field == "amount" -> refundAmount()
            field == "title" -> require(title.isNotBlank()) { "請輸入項目名稱" }
            field == "account" -> require(snapshot.accounts.any { it.id == account }) { "請選擇退款帳戶" }
            field == "date" -> {
                val parsed = runCatching { LocalDate.parse(date) }.getOrNull()
                require(parsed != null && parsed.year in 1..9999) { "請選擇有效日期" }
                require(expense != null && date >= expense.date) { "退款日期不可早於原消費" }
            }
        }
    }
    LaunchedEffect(errorField, amount, parts, title, account, date, remaining) {
        errorField?.let { field -> if (runCatching { checkField(field) }.isSuccess) { error = null; errorField = null } }
    }
    fun save(dismissInput: () -> Unit) {
        dismissInput()
        error = null; errorField = null
        var field: String? = null
        runCatching {
            require(expense != null) { "找不到原消費，請重新開啟退款。" }
            val splitParts = if (initial.splits.isEmpty()) emptyList() else displayParts.mapIndexedNotNull { index, part ->
                field = "part-$index"
                part.copy(amountMinor = partAmount(index)).takeIf { it.amountMinor > 0 }
            }
            field = "amount"; val minor = refundAmount()
            field = "title"; checkField("title")
            field = "account"; checkField("account")
            field = "date"; checkField("date")
            val tx = initial.copy(date = date, title = title.trim(), amountMinor = minor, toAccountId = account, note = note.trim(), splits = splitParts, updatedAt = Instant.now().toString())
            field = null
            val errors = Ledger.validate(snapshot.copy(transactions = snapshot.transactions.filterNot { it.id == tx.id } + tx))
            require(errors.isEmpty()) { errors.first() }
            onSave(tx)
        }.onFailure { errorField = field; error = it.message ?: "請檢查退款內容" }
    }
    EditorSheet(if (editing) "編輯退款" else "新增退款", requestClose, closeEnabled = !busy, footer = {
        val dismissInput = inputDismissAction()
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FieldErrorText(if (errorField == null) error ?: feedback else feedback, "refund-general-error")
            Button(onClick = { save(dismissInput) }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("save-refund")) { Text("儲存退款") }
        }
    }) {
        val dismissInput = inputDismissAction()
        TextButton(onClick = { dismissInput(); previewOriginal = true }, enabled = expense != null && !busy,
            contentPadding = PaddingValues(0.dp), modifier = Modifier.testTag("refund-view-original")) {
            Text("原消費：${expense?.title.orEmpty()} · ${expense?.date.orEmpty()} ›")
        }
        Text("退款沖減實際退款月份的支出與預算。", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (initial.splits.isEmpty()) {
            OutlinedTextField(amount, { amount = it }, Modifier.fillMaxWidth().testTag("refund-amount"), label = { Text("退款金額") }, prefix = { Text("NT$ ") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), enabled = !busy,
                trailingIcon = { TextButton(onClick = { dismissInput(); calculator = true }, enabled = !busy) { Text("計算") } },
                supportingText = { Text("可退 ${exactMoney(remaining.sumOf { it.amountMinor })}") })
            FieldErrorText(error.takeIf { errorField == "amount" }, "refund-error")
        } else {
            Text("指定退款項目；不退款的項目填 0。", color = Muted, style = MaterialTheme.typography.bodySmall)
            displayParts.forEachIndexed { index, part ->
                val category = snapshot.categories.find { it.id == part.categoryId }
                OutlinedTextField(parts[index], { value -> parts = parts.toMutableList().also { it[index] = value } }, Modifier.fillMaxWidth().testTag("refund-part-${part.id}"),
                    label = { Text(categoryName(category)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), enabled = !busy,
                    supportingText = { Text("${part.title.ifBlank { "子項" }} · 可退 ${exactMoney(remaining.find { it.id == part.id }?.amountMinor ?: 0)}") })
                FieldErrorText(error.takeIf { errorField == "part-$index" }, "refund-error")
            }
            val total = runCatching { parts.fold(0L) { sum, value -> Math.addExact(sum, if (value.isBlank()) 0 else Ledger.parseAmount(value)) } }.getOrNull()
            Text("退款合計 ${total?.let(::money) ?: "—"}", color = Paper, modifier = Modifier.testTag("refund-total"))
            FieldErrorText(error.takeIf { errorField == "amount" }, "refund-error")
        }
        OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth().testTag("refund-title"), label = { Text("項目名稱") }, enabled = !busy)
        FieldErrorText(error.takeIf { errorField == "title" }, "refund-error")
        val options = LedgerInsights.preferredAccounts(snapshot.accounts.filter { !it.archived || it.id == initial.toAccountId || it.id == expense?.fromAccountId })
        AccountField("退款帳戶", options.find { it.id == account }, options, !busy) { account = it.id }
        FieldErrorText(error.takeIf { errorField == "account" }, "refund-error")
        OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("備註（選填）") }, enabled = !busy)
        TextButton(onClick = { dismissInput(); dateOpen = true }, enabled = !busy, modifier = Modifier.testTag("refund-date")) { Text("退款日期 $date") }
        FieldErrorText(error.takeIf { errorField == "date" }, "refund-error")
        if (editing) TextButton(onClick = { dismissInput(); onDelete() }, enabled = !busy) { Text("刪除退款", color = Coral) }
    }
    if (previewOriginal && expense != null) TransactionPreviewSheet(snapshot, listOf(expense)) { previewOriginal = false }
    if (calculator) AmountCalculatorSheet(amount, { calculator = false }) { amount = it; calculator = false }
    if (closeConfirm) AlertDialog(onDismissRequest = { closeConfirm = false }, title = { Text("尚未儲存") }, text = { Text("離開會放棄本次退款編輯。") },
        confirmButton = { TextButton(onClick = { closeConfirm = false }) { Text("繼續編輯") } }, dismissButton = { TextButton(onClick = onClose) { Text("放棄離開", color = Coral) } })
    if (dateOpen) {
        val picker = rememberDatePickerState(initialSelectedDateMillis = LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(onDismissRequest = { dateOpen = false }, confirmButton = { TextButton(onClick = { picker.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString() }; dateOpen = false }) { Text("確認") } }, dismissButton = { TextButton(onClick = { dateOpen = false }) { Text("取消") } }) { DatePicker(picker) }
    }
}
