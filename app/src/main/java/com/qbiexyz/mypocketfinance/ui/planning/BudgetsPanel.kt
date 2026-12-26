@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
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
import java.time.YearMonth
import java.util.UUID

@Composable
internal fun BudgetsPanel(snapshot: LedgerSnapshot, busy: Boolean, feedback: String?, onSave: (MonthlyBudget) -> Unit, onDelete: (String) -> Unit, onCopy: (String) -> Unit, onTransactions: (MonthlyBudget) -> Unit) {
    val format = moneyFormatter()
    val asOf = rememberLedgerToday()
    val projection = remember(snapshot) { PlanningProjection(snapshot) }
    var monthText by rememberSaveable { mutableStateOf(YearMonth.from(asOf).toString()) }
    val month = YearMonth.parse(monthText)
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<MonthlyBudget?>(null) }
    var deleteSubmitted by remember { mutableStateOf(false) }
    var copying by remember { mutableStateOf(false) }
    var copyExpected by remember { mutableStateOf<List<MonthlyBudget>?>(null) }
    val majorOrder = snapshot.categories.map { it.major }.distinct()
    val budgets = snapshot.planning.budgets.filter { it.month == monthText }.sortedWith(compareBy<MonthlyBudget> { it.major != null }.thenBy { majorOrder.indexOf(it.major).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE })
    val candidates = snapshot.planning.budgets.filter { it.month == month.minusMonths(1).toString() && budgets.none { current -> current.major == it.major } }
    LaunchedEffect(snapshot.planning.budgets, deleteSubmitted, copyExpected) {
        if (deleteSubmitted && deleting != null && snapshot.planning.budgets.none { it.id == deleting?.id }) { deleting = null; deleteSubmitted = false }
        copyExpected?.let { expected ->
            if (expected.all { item -> snapshot.planning.budgets.any { it.month == monthText && it.major == item.major && it.limitMinor == item.limitMinor } }) { copying = false; copyExpected = null }
        }
    }
    LazyColumn(Modifier.testTag("budgets-list"), contentPadding = PaddingValues(20.dp, 12.dp, 20.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { MonthSelector(month) { monthText = it.toString() } }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { editing = "new" }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp).testTag("add-budget")) {
                    Icon(Icons.Default.Add, null); Text("新增預算")
                }
                if (candidates.isNotEmpty()) TextButton(onClick = { copying = true; copyExpected = null }, enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("copy-budgets")) { Text("複製上月預算") }
            }
        }
        if (budgets.isEmpty()) item { EmptyState("這個月還沒有預算", "可設定總預算，也可為大分類各設上限。", Icons.Default.PieChartOutline) }
        items(budgets, key = { it.id }) { budget ->
            val result = remember(projection, budget, asOf) { runCatching { projection.budget(budget, asOf) } }
            PlanningCard("budget-${budget.id}", compact = true) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(budget.major ?: "總預算", fontWeight = FontWeight.SemiBold)
                        Text("上限 NT$ ${format(budget.limitMinor)}", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    PlanningCardActions("budget-${budget.id}", !busy, { editing = budget.id }, { deleting = budget; deleteSubmitted = false })
                }
                result.fold(onSuccess = { breakdown ->
                    val progress = breakdown.posted
                    val full = breakdown.withScheduled
                    val estimated = full.spentMinor.toBigInteger() + full.plannedMinor.toBigInteger()
                    val projectedRemaining = budget.limitMinor.toBigInteger() - estimated
                    PlanningProgress(progress.spentMinor, budget.limitMinor,
                        if (progress.remainingMinor < 0) Coral else Accent, estimated)
                    TextButton(onClick = { onTransactions(budget) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("budget-transactions-${budget.id}"), contentPadding = PaddingValues(0.dp)) {
                        AdaptivePair(Modifier.weight(1f),
                            first = { Text("已支出 ${format(progress.spentMinor)}", it, color = Paper) },
                            second = { Text("剩餘 ${format(progress.remainingMinor)}", it, color = if (LocalAmountsHidden.current) Paper else balanceColor(progress.remainingMinor), fontWeight = FontWeight.SemiBold) })
                        Icon(Icons.Default.ChevronRight, "查看預算支出交易", tint = Muted)
                    }
                    if (full.spentMinor != progress.spentMinor)
                        Text("含預登 ${format(full.spentMinor)} · 剩餘 ${format(full.remainingMinor)}", color = Muted, style = MaterialTheme.typography.bodySmall)
                    if (progress.plannedMinor != 0L) {
                        val hidden = LocalAmountsHidden.current
                        val label = if (full.spentMinor == progress.spentMinor) "預計剩餘" else "含預登與固定支出後預計剩餘"
                        Text("預計支出 ${format(progress.plannedMinor)}（尚未入帳）", color = Muted, style = MaterialTheme.typography.bodySmall)
                        Text("$label ${if (hidden) "••••" else money(projectedRemaining)}",
                            Modifier.testTag("budget-projected-${budget.id}"),
                            color = if (hidden) Muted else if (projectedRemaining.signum() < 0) Coral else Accent,
                            fontWeight = FontWeight.SemiBold)
                    }
                    if (month == YearMonth.from(asOf)) {
                        val days = month.lengthOfMonth() - asOf.dayOfMonth + 1
                        val daily = if (LocalAmountsHidden.current) "••••"
                            else TwdDisplay.average(projectedRemaining.max(java.math.BigInteger.ZERO), days)
                        Text("含今天剩 $days 天 · 每日參考 NT$ $daily", Modifier.testTag("budget-daily-${budget.id}"),
                            color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    if (breakdown.possibleManualMinor.signum() > 0) Text("固定支出已有相符交易，未重複預計。請到固定收支核對。", color = Muted, style = MaterialTheme.typography.bodySmall)
                }, onFailure = { Text(it.message ?: "無法計算預算", color = Coral) })

            }
        }
        item { ExpandableDetails("預算計算方式", "budget-rules") {
            Text("實色是截至今天的支出，淡色是預登及待付固定支出帶來的預計增量。預計剩餘排除已有相符交易的固定支出，未入帳款項不改變目前剩餘額。每日參考將本月預計剩餘平均分到今天至月底，超支時顯示 0 元。退款沖減退款當月，轉帳與繳卡費不計入。每月獨立計算。", color = Muted, style = MaterialTheme.typography.bodySmall)
        } }
    }
    editing?.let { id -> BudgetEditor(snapshot, monthText, snapshot.planning.budgets.find { it.id == id }, busy, feedback, { editing = null }, onSave) }
    deleting?.let { budget -> PlanningConfirmation("刪除預算？", "${budget.month} · ${budget.major ?: "總預算"}\n只移除這項上限，交易紀錄不會改變。", busy, feedback, "刪除預算", "submit-delete-budget", { deleting = null }) { deleteSubmitted = true; onDelete(budget.id) } }
    if (copying) PlanningConfirmation("複製上月預算？", "新增 ${candidates.size} 項上限到 $monthText；當月已有的總額與大分類上限會保留，不會複製已支出或剩餘額。", busy, feedback, "確認複製", "submit-copy-budgets", { copying = false }) { copyExpected = candidates; onCopy(monthText) }
}

@Composable
private fun BudgetEditor(snapshot: LedgerSnapshot, month: String, original: MonthlyBudget?, busy: Boolean, feedback: String?, onClose: () -> Unit, onSave: (MonthlyBudget) -> Unit) {
    val id = rememberSaveable { original?.id ?: UUID.randomUUID().toString() }
    var isTotal by rememberSaveable { mutableStateOf(original?.major == null) }
    var major by rememberSaveable { mutableStateOf(original?.major) }
    var amount by rememberSaveable { mutableStateOf(original?.limitMinor?.let(Ledger::inputAmount).orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var errorField by remember { mutableIntStateOf(0) }
    var attempt by remember { mutableIntStateOf(0) }
    val anchors = remember { List(2) { BringIntoViewRequester() } }
    var pending by remember { mutableStateOf<MonthlyBudget?>(null) }
    val dirty = isTotal != (original?.major == null) || (!isTotal && major != original?.major) || canonicalAmount(amount) != original?.limitMinor?.toString().orEmpty()
    val requestClose = rememberFormClose(dirty, busy, onClose)
    RevealPlanningError(error, errorField, attempt, anchors)
    LaunchedEffect(snapshot.planning.budgets, pending) { if (pending != null && snapshot.planning.budgets.any { it == pending }) onClose() }
    EditorSheet(if (original == null) "新增預算" else "編輯預算", requestClose, closeEnabled = !busy, footer = {
        FormFooter(busy, error, feedback, "儲存預算", "save-budget", {
            var field = 0
            runCatching {
                val selectedMajor = if (isTotal) null else requireNotNull(major) { "請選擇大分類。" }
                require(snapshot.planning.budgets.none { it.id != id && it.month == month && it.major == selectedMajor }) { "這個月份已設定此預算範圍，請編輯原有上限。" }
                field = 1
                val limit = Ledger.parseAmount(amount)
                require(limit > 0) { "每月上限必須大於零。" }
                val item = MonthlyBudget(id, month, selectedMajor, limit)
                Planning.saveBudget(snapshot, item)
                if (item == original) onClose() else { error = null; pending = item; onSave(item) }
            }.onFailure { errorField = field; attempt++; error = it.message ?: "無法儲存預算。" }
        })
    }) {
        Text(month, color = Muted)
        Column(Modifier.bringIntoViewRequester(anchors[0]), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ChoiceField("預算範圍", isTotal, listOf(true, false), { if (it) "總預算" else "大分類" }, { isTotal = it }, !busy)
            if (!isTotal) {
                val majors = (snapshot.categories.map { it.major } + listOfNotNull(original?.major)).distinct()
                ChoiceField("大分類", major, majors, { it }, { major = it }, !busy)
            }
        }
        Box(Modifier.bringIntoViewRequester(anchors[1])) { PlanningTextField(amount, { amount = it }, "每月上限", "budget-limit", busy, amount = true) }
    }
}
