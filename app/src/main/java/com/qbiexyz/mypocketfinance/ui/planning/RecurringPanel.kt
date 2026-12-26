@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

@Composable
internal fun RecurringPanel(
    snapshot: LedgerSnapshot, busy: Boolean, feedback: String?, onSave: (RecurringRule) -> Unit,
    onConfirm: (String, String, Long, String) -> Unit, onSkip: (String, String) -> Unit,
    onRequestNotifications: () -> Unit, notificationsEnabled: Boolean, onUndoSkip: (String, String) -> Unit,
    onTransaction: (Transaction) -> Unit, focusRuleId: String? = null, focusDueDate: String? = null
) {
    val format = moneyFormatter()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var confirming by remember { mutableStateOf<DueOccurrence?>(null) }
    var skipping by remember { mutableStateOf<DueOccurrence?>(null) }
    var skipSubmitted by remember { mutableStateOf(false) }
    var undoing by remember { mutableStateOf<RecurringOccurrence?>(null) }
    var undoSubmitted by remember { mutableStateOf(false) }
    var skippedOnly by rememberSaveable { mutableStateOf(false) }
    var historyLimit by rememberSaveable { mutableIntStateOf(20) }
    var rulesExpanded by rememberSaveable { mutableStateOf(false) }
    var historyExpanded by rememberSaveable { mutableStateOf(false) }
    val history = snapshot.planning.occurrences.filter { !skippedOnly || it.status == OccurrenceStatus.SKIPPED }.sortedByDescending { it.dueDate }
    val currentDate = rememberLedgerToday()
    val currentMonth = YearMonth.from(currentDate)
    val fixed = remember(snapshot, currentDate) {
        val projection = PlanningProjection(snapshot)
        projection.fixedExpenses(currentMonth, currentDate) to projection.fixedExpenses(currentMonth.plusMonths(1), currentDate)
    }
    // Include next week's occurrences even if an earlier installment of the same rule is overdue.
    // Only the first partition exposes post/skip controls.
    val schedule = remember(snapshot, currentDate) {
        runCatching {
            Planning.pending(snapshot, currentDate.plusDays(7)).partition { it.dueDate <= currentDate.toString() }
        }
    }
    val selected = remember(schedule, snapshot, currentDate, focusRuleId, focusDueDate) {
        if (focusRuleId == null || focusDueDate == null) return@remember null
        val date = runCatching { LocalDate.parse(focusDueDate) }.getOrNull() ?: return@remember null
        if (date > currentDate.plusDays(7)) return@remember null
        val (due, upcoming) = schedule.getOrNull() ?: return@remember null
        (due + upcoming).firstOrNull { it.rule.id == focusRuleId && it.dueDate == focusDueDate }
            // A long overdue list may have pushed the selected date past the display limit.
            ?: if (due.size + upcoming.size == 200) runCatching {
                Planning.pending(snapshot, date, from = date, limit = snapshot.planning.rules.size)
                    .firstOrNull { it.rule.id == focusRuleId }
            }.getOrNull() else null
    }
    val due = schedule.map { (pending, _) ->
        if (selected == null || selected.dueDate > currentDate.toString()) pending
        else (listOf(selected) + (pending - selected)).take(200)
    }
    val upcoming = schedule.getOrNull()?.second.orEmpty().filterNot { it == selected }
    val nextDates = remember(snapshot) { runCatching { Planning.nextOccurrences(snapshot) } }
    LaunchedEffect(snapshot.planning.occurrences, skipping, skipSubmitted) {
        skipping?.let { item ->
            if (skipSubmitted && snapshot.planning.occurrences.any { it.ruleId == item.rule.id && it.dueDate == item.dueDate && it.status == OccurrenceStatus.SKIPPED }) {
                skipping = null; skipSubmitted = false
            }
        }
    }
    LaunchedEffect(snapshot.planning.occurrences, undoing, undoSubmitted) {
        undoing?.let { occurrence ->
            if (undoSubmitted && snapshot.planning.occurrences.none { it.ruleId == occurrence.ruleId && it.dueDate == occurrence.dueDate }) {
                undoing = null; undoSubmitted = false
            }
        }
    }
    LazyColumn(Modifier.testTag("recurring-list"), contentPadding = PaddingValues(20.dp, 20.dp, 20.dp, 100.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (selected != null && selected.dueDate > currentDate.toString()) item(key = "selected-upcoming") {
            PlanningCard(compact = true) {
                ForecastSelection("資金預估所選期次 · 尚未到期", "recurring-focus-${selected.rule.id}-${selected.dueDate}")
                UpcomingRows(listOf(selected), currentDate)
                Text(snapshot.accounts.find { it.id == selected.rule.accountId }?.name.orEmpty(),
                    color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        item { Text("待確認${due.getOrNull()?.size?.let { "（${if (it == 200) "200+" else it}）" }.orEmpty()}", Modifier.testTag("recurring-pending-heading"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
        due.fold(onSuccess = { pending ->
            if (pending.isEmpty()) item { Text("目前沒有到期項目。", color = Muted) }
            items(pending, key = { "due-${it.rule.id}-${it.dueDate}" }) { item ->
                PlanningCard("due-${item.rule.id}-${item.dueDate}") {
                    if (item == selected) ForecastSelection("資金預估所選期次", "recurring-focus-${item.rule.id}-${item.dueDate}")
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(item.rule.title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        val late = item.dueDate < currentDate.toString()
                        Text(if (late) "逾期" else "今天到期", color = if (late) Caution else Accent, style = MaterialTheme.typography.labelLarge)
                    }
                    Text("${item.dueDate} · ${typeLabel(item.rule.type)} NT$ ${format(item.rule.amountMinor)}", color = if (item.rule.type == TransactionType.EXPENSE) Coral else Mint)
                    Text(snapshot.accounts.find { it.id == item.rule.accountId }?.name.orEmpty(), color = Muted, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { confirming = item }, enabled = !busy, modifier = Modifier.testTag("confirm-${item.rule.id}-${item.dueDate}")) { Text("確認入帳") }
                        TextButton(onClick = { skipping = item; skipSubmitted = false }, enabled = !busy, modifier = Modifier.testTag("skip-${item.rule.id}-${item.dueDate}")) { Text("略過這次") }
                    }
                }
            }
            if (pending.size == 200) item { Text("先顯示 200 筆，處理後會繼續顯示後續待確認項目。", color = Muted, style = MaterialTheme.typography.bodySmall) }
        }, onFailure = { item { Text(it.message ?: "無法讀取待確認項目", color = Coral) } })
        if (upcoming.isNotEmpty()) item {
            PlanningCard("recurring-upcoming", compact = true) {
                Text("未來 7 天到期", fontWeight = FontWeight.SemiBold)
                UpcomingRows(upcoming.take(3), currentDate)
                if (upcoming.size > 3) ExpandableDetails("另有 ${upcoming.size - 3} 筆", "more-upcoming") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { UpcomingRows(upcoming.drop(3), currentDate) }
                }
            }
        }
        if (snapshot.planning.rules.any { it.type == TransactionType.EXPENSE }) item {
            val (current, next) = fixed
            val hidden = LocalAmountsHidden.current
            fun show(amount: java.math.BigInteger) = if (hidden) "••••" else money(amount)
            PlanningCard("monthly-fixed-expenses", compact = true) {
                Text("本月固定支出 NT$ ${show(current.totalMinor)}", fontWeight = FontWeight.SemiBold)
                Text("已支付 ${show(current.paidMinor)} · 尚待支付 ${show(current.pendingMinor)}")
                if (current.possibleManualMinor.signum() > 0)
                    Text("另有相符交易 ${show(current.possibleManualMinor)}，待核對", color = Caution, style = MaterialTheme.typography.bodySmall)
                Text("下月預計固定支出 ${show(next.totalMinor)}", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            PlanningCard {
                Text(if (notificationsEnabled) "提醒通知已開啟" else "提醒通知未開啟", fontWeight = FontWeight.SemiBold)
                Text("到期後由你確認才會入帳。Android 省電模式可能延後通知；逾期項目會持續保留在這裡。", color = Muted, style = MaterialTheme.typography.bodySmall)
                if (!notificationsEnabled) OutlinedButton(onClick = onRequestNotifications, enabled = !busy, modifier = Modifier.testTag("enable-planning-notifications")) { Text("開啟提醒通知") }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                PlanningSectionToggle("固定收支規則（${snapshot.planning.rules.size}）", rulesExpanded, "toggle-recurring-rules", Modifier.weight(1f)) { rulesExpanded = !rulesExpanded }
                TextButton(onClick = { editing = "new" }, enabled = !busy, modifier = Modifier.testTag("add-rule")) { Icon(Icons.Default.Add, null); Text("新增") }
            }
        }
        if (snapshot.planning.rules.isEmpty()) item { EmptyState("建立固定收支", "房租、訂閱或薪水，到期再逐筆確認。", Icons.Default.EventRepeat) }
        if (rulesExpanded) items(snapshot.planning.rules, key = { "rule-${it.id}" }) { rule ->
            PlanningCard("rule-${rule.id}") {
                Text(rule.title, fontWeight = FontWeight.SemiBold)
                Text("${frequencyLabel(rule.frequency)} · ${typeLabel(rule.type)} NT$ ${format(rule.amountMinor)}", color = Muted)
                val nextDate = nextDates.getOrNull()?.get(rule.id)
                Text(when {
                    !rule.active -> "已暫停"
                    nextDates.isFailure -> "無法計算下次日期"
                    nextDate == null -> "沒有後續期次"
                    else -> "${if (nextDate <= currentDate.toString()) "待確認" else "下次"} ${LedgerDates.transactionLabel(nextDate, currentDate)}"
                }, Modifier.testTag("rule-next-${rule.id}"), color = if (rule.active && nextDate != null && nextDate <= currentDate.toString()) Coral else Muted, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { editing = rule.id }, enabled = !busy, modifier = Modifier.testTag("edit-rule-${rule.id}")) { Text("編輯") }
                    TextButton(onClick = { onSave(rule.copy(active = !rule.active)) }, enabled = !busy, modifier = Modifier.testTag("toggle-rule-${rule.id}")) { Text(if (rule.active) "暫停" else "恢復") }
                }
            }
        }
        item {
            PlanningSectionToggle("處理紀錄（${snapshot.planning.occurrences.size}）", historyExpanded, "toggle-recurring-history") { historyExpanded = !historyExpanded }
        }
        if (historyExpanded) {
            item {
                Text("略過的期次可撤回為待確認；撤回不會入帳。已確認的期次刪除交易後仍維持已處理。", color = Muted, style = MaterialTheme.typography.bodySmall)
                FilterChip(skippedOnly, { skippedOnly = !skippedOnly; historyLimit = 20 }, label = { Text("只看已略過") }, modifier = Modifier.testTag("history-skipped-only"))
                Text("顯示 ${minOf(historyLimit, history.size)} / ${history.size} 筆", color = Muted, style = MaterialTheme.typography.labelSmall)
            }
            items(history.take(historyLimit), key = { "history-${it.id}" }) { occurrence ->
                PlanningCard("occurrence-${occurrence.id}") {
                    Text(snapshot.planning.rules.find { it.id == occurrence.ruleId }?.title ?: "固定收支", fontWeight = FontWeight.Medium)
                    Text("${occurrence.dueDate} · ${if (occurrence.status == OccurrenceStatus.CONFIRMED) "已確認入帳" else "已略過"}", color = Muted, style = MaterialTheme.typography.bodySmall)
                    if (occurrence.status == OccurrenceStatus.CONFIRMED && snapshot.transactions.none { it.id == occurrence.transactionId }) Text("對應交易已刪除，這次仍維持已處理。", color = Coral, style = MaterialTheme.typography.bodySmall)
                    if (occurrence.status == OccurrenceStatus.CONFIRMED) snapshot.transactions.find { it.id == occurrence.transactionId }?.let { transaction ->
                        TextButton(onClick = { onTransaction(transaction) }, enabled = !busy, modifier = Modifier.testTag("occurrence-transaction-${occurrence.id}")) { Text("查看交易") }
                    }
                    if (occurrence.status == OccurrenceStatus.SKIPPED) {
                        if (snapshot.planning.rules.find { it.id == occurrence.ruleId }?.active == false) Text("規則已暫停；撤回後仍保持暫停，恢復規則才會顯示待確認。", color = Muted, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { undoing = occurrence; undoSubmitted = false }, enabled = !busy, modifier = Modifier.testTag("undo-skip-${occurrence.ruleId}-${occurrence.dueDate}")) { Text("撤回略過") }
                    }
                }
            }
            if (history.size > historyLimit) item {
                OutlinedButton(onClick = { historyLimit += 20 }, modifier = Modifier.fillMaxWidth().testTag("history-show-more")) { Text("顯示更多處理紀錄") }
            }
        }
    }
    editing?.let { id ->
        RuleEditor(snapshot, snapshot.planning.rules.find { it.id == id }, busy, feedback, { editing = null }, onSave)
    }
    confirming?.let { item -> ConfirmRecurringEditor(snapshot, item, busy, feedback, { confirming = null }, onConfirm, onSkip) }
    skipping?.let { item ->
        PlanningConfirmation("略過這次固定收支？", "${item.rule.title} · ${item.dueDate}\n不會產生交易，這次也不會再次提醒。", busy, feedback, "確認略過", "submit-skip", { skipping = null }) {
            skipSubmitted = true; onSkip(item.rule.id, item.dueDate)
        }
    }
    undoing?.let { occurrence ->
        val rule = snapshot.planning.rules.find { it.id == occurrence.ruleId }
        PlanningConfirmation("撤回這次略過？", "${rule?.title ?: "固定收支"} · ${occurrence.dueDate}\n撤回後不會新增交易，也不會變動帳戶餘額。${if (rule?.active == false) "\n此規則仍保持暫停；恢復規則後，才會列入待確認。" else "\n這一期將回到待確認，由你確認後才入帳。"}", busy, feedback, "確認撤回", "submit-undo-skip", { undoing = null; undoSubmitted = false }) {
            undoSubmitted = true; onUndoSkip(occurrence.ruleId, occurrence.dueDate)
        }
    }
}

@Composable
private fun UpcomingRows(items: List<DueOccurrence>, currentDate: java.time.LocalDate) {
    val format = moneyFormatter()
    for ((rule, date) in items) {
        AdaptivePair(equal = true, first = { slot ->
            Text("${LedgerDates.transactionLabel(date, currentDate)} · ${rule.title}", slot, style = MaterialTheme.typography.bodyMedium)
        }, second = { slot ->
            AmountText("${typeLabel(rule.type)} NT$ ${format(rule.amountMinor)}", slot,
                color = if (rule.type == TransactionType.INCOME) Mint else Coral, style = MaterialTheme.typography.bodyMedium)
        })
    }
}

@Composable
private fun RuleEditor(snapshot: LedgerSnapshot, original: RecurringRule?, busy: Boolean, feedback: String?, onClose: () -> Unit, onSave: (RecurringRule) -> Unit) {
    val id = rememberSaveable { original?.id ?: UUID.randomUUID().toString() }
    val initialStart = rememberSaveable { original?.startDate ?: today().toString() }
    var step by rememberSaveable { mutableIntStateOf(0) }
    var title by rememberSaveable { mutableStateOf(original?.title.orEmpty()) }
    var type by rememberSaveable { mutableStateOf(original?.type ?: TransactionType.EXPENSE) }
    var amount by rememberSaveable { mutableStateOf(original?.amountMinor?.let(Ledger::inputAmount).orEmpty()) }
    var accountId by rememberSaveable { mutableStateOf(original?.accountId) }
    var categoryId by rememberSaveable { mutableStateOf(original?.categoryId) }
    var start by rememberSaveable { mutableStateOf(initialStart) }
    var frequency by rememberSaveable { mutableStateOf(original?.frequency ?: RecurrenceFrequency.MONTHLY) }
    var error by remember { mutableStateOf<String?>(null) }
    var errorField by remember { mutableIntStateOf(0) }
    var attempt by remember { mutableIntStateOf(0) }
    val anchors = remember { List(5) { BringIntoViewRequester() } }
    var pending by remember { mutableStateOf<RecurringRule?>(null) }
    val locked = snapshot.planning.occurrences.any { it.ruleId == id }
    val initial = listOf(original?.title.orEmpty().trim(), (original?.type ?: TransactionType.EXPENSE).name, original?.amountMinor?.toString().orEmpty(), original?.accountId.orEmpty(), original?.categoryId.orEmpty(), initialStart, (original?.frequency ?: RecurrenceFrequency.MONTHLY).name)
    val current = listOf(title.trim(), type.name, canonicalAmount(amount), accountId.orEmpty(), if (type == TransactionType.EXPENSE) categoryId.orEmpty() else "", start.trim(), frequency.name)
    val requestClose = rememberFormClose(initial != current, busy, onClose)
    RevealPlanningError(error, errorField, attempt, anchors)
    LaunchedEffect(snapshot.planning.rules, pending) { if (pending != null && snapshot.planning.rules.any { it == pending }) onClose() }
    fun checkField(field: Int) {
        when (field) {
            0 -> require(title.isNotBlank()) { "請輸入名稱。" }
            1 -> require(Ledger.parseAmount(amount) > 0) { "金額必須大於 0。" }
            2 -> require(accountId != null && snapshot.accounts.any { it.id == accountId && (type != TransactionType.INCOME || it.kind != AccountKind.CREDIT) }) { "請選擇帳戶。" }
            3 -> if (type == TransactionType.EXPENSE) require(categoryId != null && snapshot.categories.any { it.id == categoryId }) { "請選擇支出分類。" }
            4 -> requireFormDate(start, "首次日期")
        }
    }
    LaunchedEffect(error, errorField, title, amount, type, accountId, categoryId, start) {
        if (error != null && errorField >= 0 && runCatching { checkField(errorField) }.isSuccess) error = null
    }
    fun advance() {
        var field = 0
        runCatching {
            checkField(0)
            field = 1
            val minor = Ledger.parseAmount(amount)
            checkField(1)
            if (step >= 1) {
                field = 2
                checkField(2)
                if (type == TransactionType.EXPENSE) {
                    field = 3
                    checkField(3)
                }
            }
            if (step < 2) { step++; error = null } else {
                field = 4
                checkField(4)
                val rule = RecurringRule(id, title.trim(), type, minor, requireNotNull(accountId), if (type == TransactionType.EXPENSE) categoryId else null, start.trim(), frequency, original?.active ?: true)
                field = -1
                Planning.saveRule(snapshot, rule)
                if (rule == original) onClose() else { pending = rule; error = null; onSave(rule) }
            }
        }.onFailure {
            errorField = field
            step = when (field) { 0, 1 -> 0; 2, 3 -> 1; else -> 2 }
            attempt++
            error = it.message ?: "無法儲存固定收支。"
        }
    }
    EditorSheet(if (original == null) "新增固定收支" else "編輯固定收支", requestClose, closeEnabled = !busy, footer = {
        val dismissInput = inputDismissAction()
        FormFooter(busy, error.takeIf { errorField < 0 }, feedback, if (step < 2) "下一步" else "儲存規則", if (step == 2) "save-rule" else "rule-next", ::advance,
            leading = { if (step > 0) OutlinedButton(onClick = { dismissInput(); error = null; step-- }, enabled = !busy) { Text("上一步") } })
    }) {
        Text("${step + 1} / 3 · ${listOf("名稱與金額", "帳戶與分類", "提醒日期")[step]}", color = Muted)
        when (step) {
            0 -> {
                Column(Modifier.bringIntoViewRequester(anchors[0])) { PlanningTextField(title, { title = it }, "名稱", "rule-title", busy); FieldErrorText(error.takeIf { errorField == 0 }, "planning-form-error") }
                ChoiceField("收支類型", type, listOf(TransactionType.EXPENSE, TransactionType.INCOME), ::typeLabel, {
                    type = it
                    if (it == TransactionType.INCOME) {
                        categoryId = null
                        if (snapshot.accounts.find { account -> account.id == accountId }?.kind == AccountKind.CREDIT) accountId = null
                    }
                }, !busy)
                Column(Modifier.bringIntoViewRequester(anchors[1])) { PlanningTextField(amount, { amount = it }, "每次金額", "rule-amount", busy, amount = true); FieldErrorText(error.takeIf { errorField == 1 }, "planning-form-error") }
            }
            1 -> {
                val accounts = LedgerInsights.preferredAccounts(snapshot.accounts.filter { (!it.archived || it.id == original?.accountId) && (type != TransactionType.INCOME || it.kind != AccountKind.CREDIT) })
                Column(Modifier.bringIntoViewRequester(anchors[2])) { ChoiceField("固定收支帳戶", accounts.find { it.id == accountId }, accounts, { it.name + if (it.archived) "（已封存）" else "" }, { accountId = it.id }, !busy); FieldErrorText(error.takeIf { errorField == 2 }, "planning-form-error") }
                if (type == TransactionType.EXPENSE) {
                    val categories = snapshot.categories.filter { !it.archived || it.id == original?.categoryId }
                    Column(Modifier.bringIntoViewRequester(anchors[3])) { CategoryField("支出分類", categoryId, categories, !busy) { categoryId = it.id }; FieldErrorText(error.takeIf { errorField == 3 }, "planning-form-error") }
                }
                Text("確認入帳前可再修改金額與交易日期。已封存帳戶或分類需先改成可用項目。", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            2 -> {
                Column(Modifier.bringIntoViewRequester(anchors[4])) { PlanningTextField(start, { start = it }, "首次日期（yyyy-MM-dd）", "rule-start", busy || locked); FieldErrorText(error.takeIf { errorField == 4 }, "planning-form-error") }
                ChoiceField("重複頻率", frequency, RecurrenceFrequency.entries, ::frequencyLabel, { frequency = it }, !busy && !locked)
                Text("每月以首次日期為準；遇到短月份改在月底，之後仍回到原日期。每年 2 月 29 日同樣依當年月底處理。", color = Muted, style = MaterialTheme.typography.bodySmall)
                if (locked) Text("已有處理紀錄，首次日期與頻率不能更改。可暫停此規則後另建新規則。", color = Muted, style = MaterialTheme.typography.bodySmall)
                Text("只建立提醒，確認每一期時才產生交易。", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}


@Composable
private fun ConfirmRecurringEditor(
    snapshot: LedgerSnapshot, item: DueOccurrence, busy: Boolean, feedback: String?,
    onClose: () -> Unit, onConfirm: (String, String, Long, String) -> Unit, onSkip: (String, String) -> Unit
) {
    var amount by rememberSaveable(item.rule.id, item.dueDate) { mutableStateOf(Ledger.inputAmount(item.rule.amountMinor)) }
    var date by rememberSaveable(item.rule.id, item.dueDate) { mutableStateOf(item.dueDate) }
    var error by remember { mutableStateOf<String?>(null) }
    var errorField by remember { mutableIntStateOf(0) }
    var attempt by remember { mutableIntStateOf(0) }
    val anchors = remember { List(2) { BringIntoViewRequester() } }
    var submitted by remember { mutableStateOf<OccurrenceStatus?>(null) }
    var candidates by remember(snapshot.transactions, snapshot.planning, amount, date) { mutableStateOf(emptyList<Transaction>()) }
    var preview by remember(candidates) { mutableStateOf(false) }
    val requestClose = rememberFormClose(canonicalAmount(amount) != item.rule.amountMinor.toString() || date.trim() != item.dueDate, busy, onClose)
    RevealPlanningError(error, errorField, attempt, anchors)
    LaunchedEffect(snapshot.planning.occurrences, submitted) {
        if (submitted != null && snapshot.planning.occurrences.any {
                it.ruleId == item.rule.id && it.dueDate == item.dueDate && it.status == submitted
            }) onClose()
    }
    fun checkField(field: Int) {
        when (field) {
            0 -> require(Ledger.parseAmount(amount) > 0) { "確認金額必須大於零。" }
            1 -> require(requireFormDate(date, "交易日期") <= today()) { "交易日期不可晚於今天。" }
        }
    }
    LaunchedEffect(error, errorField, amount, date) {
        if (error != null && errorField >= 0 && runCatching { checkField(errorField) }.isSuccess) error = null
    }
    fun submit(allowDuplicate: Boolean = false) {
        if (busy) return
        var field = 0
        runCatching {
            val minor = Ledger.parseAmount(amount)
            checkField(0)
            field = 1
            checkField(1)
            field = -1
            val enteredDate = date.trim()
            val matches = RecurringDuplicates.matches(snapshot, item.rule, enteredDate, minor)
            if (matches.isNotEmpty() && (!allowDuplicate || matches != candidates)) {
                candidates = matches
                return
            }
            candidates = emptyList()
            Planning.confirm(snapshot, item.rule.id, item.dueDate, minor, enteredDate, today())
            error = null
            submitted = OccurrenceStatus.CONFIRMED
            onConfirm(item.rule.id, item.dueDate, minor, enteredDate)
        }.onFailure { errorField = field; attempt++; error = it.message ?: "無法確認入帳。" }
    }
    EditorSheet("確認固定收支入帳", requestClose, closeEnabled = !busy, footer = {
        FormFooter(busy, error.takeIf { errorField < 0 }, feedback, "確認並新增交易", "submit-recurring", { submit() })
    }) {
        Text("${item.rule.title} · 原到期日 ${item.dueDate}", fontWeight = FontWeight.SemiBold)
        val account = snapshot.accounts.find { it.id == item.rule.accountId }?.name
        val category = snapshot.categories.find { it.id == item.rule.categoryId }?.let(::categoryName)
        Text(listOfNotNull(typeLabel(item.rule.type), account, category).joinToString(" · "), color = Muted)
        Column(Modifier.bringIntoViewRequester(anchors[0])) { PlanningTextField(amount, { amount = it }, "實際金額", "recurring-amount", busy, amount = true); FieldErrorText(error.takeIf { errorField == 0 }, "planning-form-error") }
        Column(Modifier.bringIntoViewRequester(anchors[1])) { PlanningTextField(date, { date = it }, "交易日期（yyyy-MM-dd）", "recurring-date", busy); FieldErrorText(error.takeIf { errorField == 1 }, "planning-form-error") }
    }
    if (candidates.isNotEmpty()) {
        if (preview) TransactionPreviewSheet(snapshot, candidates) { preview = false }
        else AlertDialog(
            onDismissRequest = { candidates = emptyList() },
            title = { Text("可能已經記過這筆") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("已有 ${candidates.size} 筆同日、同帳戶、同名且同額的${typeLabel(item.rule.type)}。略過本期會保留原交易，可從處理紀錄撤回。")
                    OutlinedButton(onClick = { preview = true }, enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("recurring-duplicate-preview")) { Text("查看既有紀錄") }
                    Button(onClick = {
                        candidates = emptyList()
                        submitted = OccurrenceStatus.SKIPPED
                        onSkip(item.rule.id, item.dueDate)
                    }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("recurring-duplicate-skip")) { Text("已記過，略過本期") }
                }
            },
            confirmButton = {
                TextButton(onClick = { submit(allowDuplicate = true) }, enabled = !busy,
                    modifier = Modifier.testTag("recurring-duplicate-continue")) { Text("仍要新增") }
            },
            dismissButton = { TextButton(onClick = { candidates = emptyList() }) { Text("返回編輯") } }
        )
    }
}
