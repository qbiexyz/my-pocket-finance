package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.ai.*
import com.qbiexyz.mypocketfinance.core.*
import kotlinx.serialization.json.*

@Composable
internal fun AiSettingsSheet(state: AiUiState, onClose: () -> Unit, onSave: (String, String) -> Unit, onTest: () -> Unit, onDelete: () -> Unit) {
    // Deliberately not rememberSaveable: secrets never enter Android's saved state.
    var key by remember { mutableStateOf("") }
    var model by remember(state.model) { mutableStateOf(state.model) }
    var delete by remember { mutableStateOf(false) }
    LaunchedEffect(state.message) { if (state.message == "AI 設定已儲存。") key = "" }
    EditorSheet("AI 設定", onClose) {
        Text("OpenAI · 僅在你主動使用時連線", style = MaterialTheme.typography.titleMedium)
        Text("Key 加密保存在此手機，不包含於備份。更換手機需重新設定。", color = Muted)
        OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth().testTag("ai-key"),
            label = { Text(if (state.configured) "新 API key（留空保留）" else "API key") },
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true, enabled = !state.busy)
        OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth().testTag("ai-model"), label = { Text("模型") }, singleLine = true, enabled = !state.busy)
        Text("傳送必要彙總、本次輸入及帳戶分類名稱；不傳整份帳本、歷史備註或圖片。API 依用量計費，資料預設不供模型訓練，仍可能依服務政策保留紀錄。", color = Muted, style = MaterialTheme.typography.bodySmall)
        state.message?.let { Text(it, Modifier.testTag("ai-message")) }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Button(onClick = { onSave(key, model) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth().testTag("ai-save")) { Text("儲存設定") }
        OutlinedButton(onClick = onTest, enabled = state.configured && !state.busy, modifier = Modifier.fillMaxWidth().testTag("ai-test")) { Text("測試已儲存設定（少量 API 用量）") }
        if (state.configured) TextButton(onClick = { delete = true }, enabled = !state.busy, modifier = Modifier.testTag("ai-delete")) { Text("移除 API key", color = Coral) }
    }
    if (delete) AlertDialog(onDismissRequest = { delete = false }, title = { Text("移除 API key？") },
        text = { Text("只移除此手機的連線設定；帳本不受影響。") },
        confirmButton = { TextButton(onClick = { delete = false; key = ""; onDelete() }) { Text("移除") } },
        dismissButton = { TextButton(onClick = { delete = false }) { Text("取消") } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiAssistantSheet(snapshot: LedgerSnapshot, period: MonthRange, state: AiUiState, onClose: () -> Unit,
    onSettings: () -> Unit, onAnalyze: () -> Unit, onAsk: (String) -> Unit, onTransaction: (Transaction) -> Unit,
    onFilter: ((AiQuery) -> Unit)? = null, onAdvisorAsk: ((String, AdvisorIntent?) -> Unit)? = null,
    onAdvisorInvestment: ((String) -> Unit)? = null, initialAdvisor: Boolean = false) {
    var queryMode by rememberSaveable { mutableStateOf(false) }
    var advisorMode by rememberSaveable { mutableStateOf(initialAdvisor) }
    var question by rememberSaveable { mutableStateOf("") }
    var showRows by rememberSaveable { mutableStateOf(false) }
    val hidden = LocalAmountsHidden.current
    val format = moneyFormatter()
    EditorSheet("AI 助手", onClose, actions = { MoneyVisibilityButton("ai-money-visibility") }) {
        val dismissInput = inputDismissAction()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!advisorMode && !queryMode, { advisorMode = false; queryMode = false }, label = { Text("收支解讀") }, modifier = Modifier.testTag("ai-summary-mode"))
            FilterChip(!advisorMode && queryMode, { advisorMode = false; queryMode = true }, label = { Text("問帳本") }, modifier = Modifier.testTag("ai-query-mode"))
            FilterChip(advisorMode, { advisorMode = true }, label = { Text("財務助理") }, modifier = Modifier.testTag("ai-advisor-mode"))
        }
        if (advisorMode) {
            FinancialAdvisorPanel(snapshot, state, onSettings, onAdvisorAsk, onTransaction, onAdvisorInvestment)
            return@EditorSheet
        }
        val dates = period.postedWindow(rememberLedgerToday())
        Text(when {
            dates == null -> "所選期間尚未開始，請先選擇已入帳的月份。"
            queryMode -> "預設查詢 ${dates.start} ～ ${dates.end}"
            else -> "解讀已入帳收支 ${dates.start} ～ ${dates.end}"
        }, color = Muted, modifier = Modifier.testTag("ai-posted-dates"))
        if (!state.configured) {
            Text("先設定你的 OpenAI API key，再使用 AI 功能。", color = Muted)
            Button(onClick = onSettings, Modifier.testTag("ai-open-settings")) { Text("AI 設定") }
        } else {
            if (queryMode) OutlinedTextField(question, { if (it.length <= 500) question = it }, Modifier.fillMaxWidth().testTag("ai-question"),
                label = { Text("例如：上個月飲料花多少？") }, minLines = 2, maxLines = 4, enabled = !state.busy)
            Text(if (queryMode) "傳送這次問題與帳戶分類名稱；交易查詢及加總在手機完成。" else "傳送所選期間的收支與分類彙總；不傳逐筆交易。", color = Muted, style = MaterialTheme.typography.bodySmall)
            Button(onClick = { dismissInput(); showRows = false; if (queryMode) onAsk(question) else onAnalyze() },
                enabled = dates != null && !state.busy && (!queryMode || question.isNotBlank()), modifier = Modifier.fillMaxWidth().testTag("ai-send")) {
                Text(if (state.busy) "處理中…" else if (queryMode) "查詢帳本" else "解讀這個期間")
            }
        }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.message?.let { Text(it, Modifier.testTag("ai-message"), color = Muted) }
        if (state.analysis != null && !queryMode) {
            if (hidden) Text("已隱藏 AI 解讀與金額", color = Muted)
            else {
                val summary = state.summary!!
                val totals = summary["totals"]!!.jsonObject
                val analyzed = summary.getValue("period").jsonObject
                if (dates?.end?.toString() != analyzed.text("endDate")) {
                    Text("上次解讀截至 ${analyzed.text("endDate")}，可重新解讀更新。", color = Caution)
                }
                Text("本機計算 · ${summary["transactionCount"]} 筆", style = MaterialTheme.typography.titleMedium)
                Text("收入 ${totals.twd("income")} · 淨支出 ${totals.twd("netExpense")} · 結餘 ${totals.twd("balance")}")
                state.analysis.points.forEach { point ->
                    HorizontalDivider(); Text(point.text)
                    Text("依據：" + point.sources.joinToString("、") { sourceLabel(it) }, color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                ExpandableDetails("查看本機彙總來源", "ai-sources") { SummaryEvidence(summary) }
                Text("AI 解讀供參考，以本機帳本數字為準。", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        state.query?.takeIf { queryMode }?.let { result ->
            val q = result.query
            Text("${q.startDate}～${q.endDate}", style = MaterialTheme.typography.titleMedium)
            Text("${if (q.type == "ALL") "全部類型" else typeLabel(TransactionType.valueOf(q.type))} · ${result.totals.count} 筆", Modifier.testTag("ai-result-count"))
            q.amountFilter()?.let { Text("整筆金額 · " + it.label(exactMoneyFormatter()), color = Muted) }
            if (q.accountIds.isNotEmpty()) Text(snapshot.accounts.filter { it.id in q.accountIds }.joinToString("、") { it.name }, color = Muted)
            if (q.categoryIds.isNotEmpty()) Text(snapshot.categories.filter { it.id in q.categoryIds }.joinToString("、") { "${it.major}／${it.minor}" }, color = Muted)
            Text(when (q.type) {
                "INCOME" -> "收入 ${format(result.totals.incomeMinor)}"
                "EXPENSE" -> "淨支出 ${format(result.totals.expenseMinor)}（原支出 ${format(result.totals.grossExpenseMinor)} · 退款 ${format(result.totals.refundMinor)}）"
                "REFUND" -> "退款 ${format(result.totals.refundMinor)}"
                "TRANSFER" -> "轉帳 ${format(result.totals.transferMinor)}"
                "REPAYMENT" -> "繳卡費 ${format(result.totals.repaymentMinor)}"
                else -> "收入 ${format(result.totals.incomeMinor)} · 淨支出 ${format(result.totals.expenseMinor)}\n轉帳 ${format(result.totals.transferMinor)} · 繳卡費 ${format(result.totals.repaymentMinor)}"
            }, Modifier.testTag("ai-result-total"))
            if (q.categoryIds.isNotEmpty()) Text("拆分只加總符合分類的項目；退款沖減退款當期。", color = Muted, style = MaterialTheme.typography.bodySmall)
            if (onFilter != null) OutlinedButton(onClick = { onFilter(q) }, modifier = Modifier.testTag("ai-apply-filters")) { Text("套用到交易篩選") }
            if (result.transactions.isNotEmpty()) TextButton(onClick = { showRows = !showRows }, Modifier.testTag("ai-show-transactions")) { Text(if (showRows) "收合交易" else "查看對應交易") }
            if (showRows) {
                val categories = q.categoryIds.toSet()
                result.transactions.take(100).forEach { tx ->
                    val split = categories.isNotEmpty() && tx.splits.isNotEmpty()
                    val matched = if (split) SplitTransactions.categoryAmount(tx, snapshot.categories, emptySet(), categories) else tx.amountMinor
                    TextButton(onClick = { onTransaction(tx) }, modifier = Modifier.fillMaxWidth().testTag("ai-transaction-${tx.id}")) {
                        Column(Modifier.fillMaxWidth()) {
                            Text("${tx.date} · ${typeLabel(tx.type)} · ${tx.title}", color = Muted, style = MaterialTheme.typography.bodySmall)
                            Text(if (split) "本次分類 ${format(matched)} · 整筆 ${format(tx.amountMinor)}"
                                 else format(matched))
                        }
                    }
                }
                if (result.transactions.size > 100) Text("顯示前 100 筆，總額包含全部結果；可縮小期間。", color = Muted)
            }
        }
    }
}

private fun sourceLabel(key: String): String = when (key) {
    "totals" -> "收支加總"; "categories" -> "分類彙總"; "comparison" -> "上期比較"; "transactionCount" -> "交易筆數"; "period" -> "分析期間"; else -> key
}

@Composable
private fun SummaryEvidence(summary: JsonObject) {
    val period = summary.getValue("period").jsonObject
    Text("${period.text("startDate")}～${period.text("endDate")}", style = MaterialTheme.typography.titleSmall)
    Text("新台幣 · ${summary.text("transactionCount")} 筆有效交易", color = Muted, style = MaterialTheme.typography.bodySmall)
    val totals = summary.getValue("totals").jsonObject
    EvidenceGroup("收支加總") {
        Text("收入：${totals.twd("income")}")
        ExpenseEvidence(totals)
        Text("期間結餘：${totals.twd("balance")}")
    }
    val categories = summary.getValue("categories").jsonArray
    EvidenceGroup("分類淨支出") {
        if (categories.isEmpty()) Text("這個期間沒有支出或退款。", color = Muted)
        categories.forEach { item ->
            val major = item.jsonObject
            Text("${major.text("major")} · ${major.twd("netExpense")}", style = MaterialTheme.typography.titleSmall)
            major.getValue("children").jsonArray.forEach { child ->
                val minor = child.jsonObject
                Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("${minor.text("minor")} · ${minor.twd("netExpense")}")
                    if (minor.text("refund") != "0.00") Text("原支出 ${minor.twd("grossExpense")} · 退款 ${minor.twd("refund")}", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    val comparison = summary["comparison"] as? JsonObject
    EvidenceGroup("上期比較") {
        if (comparison == null) Text("這個期間不作比較。", color = Muted)
        else {
            Text(if (comparison.text("mode") == "sameElapsedDays") "上月同期" else "完整月份", style = MaterialTheme.typography.titleSmall)
            Text("本期 ${comparison.text("currentStartDate")}～${comparison.text("currentEndDate")}\n上期 ${comparison.text("previousStartDate")}～${comparison.text("previousEndDate")}", color = Muted, style = MaterialTheme.typography.bodySmall)
            Text("收入：${comparison.twd("currentIncome")}（上期 ${comparison.twd("previousIncome")}）")
            Text("收入增減：${comparison.twd("incomeChange")}", color = Muted)
            Text("淨支出：${comparison.twd("currentNetExpense")}（上期 ${comparison.twd("previousNetExpense")}）")
            Text("淨支出增減：${comparison.twd("netExpenseChange")}", color = Muted)
            comparison.getValue("categories").jsonArray.forEach { item ->
                val category = item.jsonObject
                Text("${category.text("major")} · ${category.twd("currentNetExpense")}（上期 ${category.twd("previousNetExpense")}，增減 ${category.twd("netExpenseChange")}）", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    Text("退款沖減退款當期支出；轉帳與繳卡費不計入收支。", color = Muted, style = MaterialTheme.typography.bodySmall)
}

private fun JsonObject.twd(key: String) = money(Ledger.parseAmount(text(key)))
private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

@Composable
private fun EvidenceGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        HorizontalDivider(); Text(title, style = MaterialTheme.typography.labelLarge, color = Accent)
        content()
    }
}

@Composable
private fun ExpenseEvidence(totals: JsonObject) {
    Text("原支出：${totals.twd("grossExpense")}")
    Text("退款：${totals.twd("refund")}")
    Text("淨支出：${totals.twd("netExpense")}")
}
