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
import java.util.UUID

@Composable
internal fun GoalsPanel(snapshot: LedgerSnapshot, busy: Boolean, feedback: String?, onSave: (SavingsGoal) -> Unit, onAllocate: (String, Long) -> Unit, onDelete: (String) -> Unit) {
    val format = moneyFormatter()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var allocating by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<SavingsGoal?>(null) }
    var deleteSubmitted by remember { mutableStateOf(false) }
    val currentDate = rememberLedgerToday()
    val available = remember(snapshot) { runCatching { Planning.availableToAllocate(snapshot) } }
    LaunchedEffect(snapshot.planning.goals, deleteSubmitted) {
        if (deleteSubmitted && deleting != null && snapshot.planning.goals.none { it.id == deleting?.id }) { deleting = null; deleteSubmitted = false }
    }
    LazyColumn(Modifier.testTag("goals-list"), contentPadding = PaddingValues(20.dp, 12.dp, 20.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column(Modifier.fillMaxWidth().testTag("allocation-summary"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AdaptivePair(first = { slot ->
                    Column(slot) {
                        Text("可分配存款與現金", color = Muted, style = MaterialTheme.typography.labelMedium)
                        available.fold(onSuccess = { value ->
                            AmountText("NT$ ${format(value)}", color = if (value < 0) Coral else Paper)
                        }, onFailure = { Text(it.message ?: "無法計算可分配金額", color = Coral) })
                    }
                }, second = { slot ->
                    Button(onClick = { editing = "new" }, enabled = !busy, modifier = slot.heightIn(min = 48.dp).testTag("add-goal")) {
                        Icon(Icons.Default.Add, null); Text("新增目標")
                    }
                })
                if ((available.getOrNull() ?: 0L) < 0L) Text("目前資金不足以支應既有分配，請歸還部分分配或補足資金。既有目標紀錄仍會保留。", Modifier.testTag("allocation-shortfall"), color = Coral, style = MaterialTheme.typography.bodySmall)
                Text("各目標共用可分配額，不含信用額度。分配不會轉帳。", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (snapshot.planning.goals.isEmpty()) item { EmptyState("為想做的事留一筆錢", "建立目標後，再手動分配已有的資金。", Icons.Default.Savings) }
        items(snapshot.planning.goals, key = { it.id }) { goal ->
            PlanningCard("goal-${goal.id}", compact = true) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(goal.name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    PlanningCardActions("goal-${goal.id}", !busy, { editing = goal.id }, { deleting = goal; deleteSubmitted = false })
                }
                Text("已分配 ${format(goal.allocatedMinor)} / 目標 ${format(goal.targetMinor)}", color = Paper)
                LinearProgressIndicator(progress = { (goal.allocatedMinor.toDouble() / goal.targetMinor).coerceIn(0.0, 1.0).toFloat() }, modifier = Modifier.fillMaxWidth())
                // Validated positive target and non-negative allocation keep subtraction within Long.
                val remaining = (goal.targetMinor - goal.allocatedMinor).coerceAtLeast(0L)
                AdaptivePair(first = { slot ->
                    Column(slot) {
                        Text(if (remaining == 0L) "已達標" else "尚需 ${format(remaining)}", fontWeight = FontWeight.SemiBold,
                            color = if (remaining == 0L) Mint else Paper)
                        goal.targetDate?.let { Text("期限 $it", color = Muted, style = MaterialTheme.typography.bodySmall) }
                    }
                }, second = { slot ->
                    OutlinedButton(onClick = { allocating = goal.id }, enabled = !busy,
                        modifier = slot.heightIn(min = 48.dp).testTag("allocate-goal-${goal.id}")) { Text("分配 / 歸還") }
                })
                if (goal.targetDate != null && remaining > 0) {
                    val suggestion = remember(goal, currentDate) { runCatching { Planning.suggestedMonthly(goal, currentDate) } }
                    suggestion.fold(onSuccess = { Text("每月建議分配 ${format(it)}（含本月）", color = Muted, style = MaterialTheme.typography.bodySmall) },
                        onFailure = { Text(it.message ?: "無法計算每月建議", color = Coral) })
                }
            }
        }
    }
    editing?.let { id -> GoalEditor(snapshot, snapshot.planning.goals.find { it.id == id }, busy, feedback, { editing = null }, onSave) }
    allocating?.let { id -> snapshot.planning.goals.find { it.id == id }?.let { goal -> AllocationEditor(snapshot, goal, busy, feedback, { allocating = null }, onAllocate) } }
    deleting?.let { goal -> PlanningConfirmation("刪除儲蓄目標？", "${goal.name}\n已分配的 NT$ ${format(goal.allocatedMinor)} 會釋回可分配額。不會產生交易或實際轉帳。", busy, feedback, "刪除並釋回分配", "submit-delete-goal", { deleting = null }) { deleteSubmitted = true; onDelete(goal.id) } }
}

@Composable
private fun GoalEditor(snapshot: LedgerSnapshot, original: SavingsGoal?, busy: Boolean, feedback: String?, onClose: () -> Unit, onSave: (SavingsGoal) -> Unit) {
    val id = rememberSaveable { original?.id ?: UUID.randomUUID().toString() }
    var name by rememberSaveable { mutableStateOf(original?.name.orEmpty()) }
    var target by rememberSaveable { mutableStateOf(original?.targetMinor?.let(Ledger::formatAmount).orEmpty()) }
    var date by rememberSaveable { mutableStateOf(original?.targetDate.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var errorField by remember { mutableIntStateOf(0) }
    var attempt by remember { mutableIntStateOf(0) }
    val anchors = remember { List(3) { BringIntoViewRequester() } }
    var pending by remember { mutableStateOf<SavingsGoal?>(null) }
    val dirty = name.trim() != original?.name.orEmpty().trim() || canonicalAmount(target) != original?.targetMinor?.toString().orEmpty() || date.trim() != original?.targetDate.orEmpty()
    val requestClose = rememberFormClose(dirty, busy, onClose)
    RevealPlanningError(error, errorField, attempt, anchors)
    LaunchedEffect(snapshot.planning.goals, pending) { if (pending != null && snapshot.planning.goals.any { it == pending }) onClose() }
    EditorSheet(if (original == null) "新增儲蓄目標" else "編輯儲蓄目標", requestClose, closeEnabled = !busy, footer = {
        FormFooter(busy, error, feedback, "儲存目標", "save-goal", {
            var field = 0
            runCatching {
                require(name.isNotBlank()) { "請輸入目標名稱。" }
                field = 1
                val minor = Ledger.parseAmount(target)
                require(minor > 0) { "目標金額必須大於零。" }
                field = 2
                val selectedDate = date.trim().takeIf { it.isNotEmpty() }
                selectedDate?.let { requireFormDate(it, "目標日期") }
                val goal = SavingsGoal(id, name.trim(), minor, selectedDate, original?.allocatedMinor ?: 0)
                Planning.saveGoal(snapshot, goal)
                if (goal == original) onClose() else { error = null; pending = goal; onSave(goal) }
            }.onFailure { errorField = field; attempt++; error = it.message ?: "無法儲存目標。" }
        })
    }) {
        Box(Modifier.bringIntoViewRequester(anchors[0])) { PlanningTextField(name, { name = it }, "目標名稱", "goal-name", busy) }
        Box(Modifier.bringIntoViewRequester(anchors[1])) { PlanningTextField(target, { target = it }, "目標金額", "goal-target", busy, amount = true) }
        Box(Modifier.bringIntoViewRequester(anchors[2])) { PlanningTextField(date, { date = it }, "目標日期（選填 yyyy-MM-dd）", "goal-date", busy) }
    }
}

@Composable
private fun AllocationEditor(snapshot: LedgerSnapshot, goal: SavingsGoal, busy: Boolean, feedback: String?, onClose: () -> Unit, onAllocate: (String, Long) -> Unit) {
    var returning by rememberSaveable { mutableStateOf(false) }
    var amount by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val anchors = remember { listOf(BringIntoViewRequester()) }
    var expected by remember { mutableStateOf<Long?>(null) }
    val requestClose = rememberFormClose(returning || amount.isNotBlank(), busy, onClose)
    RevealPlanningError(error, 0, attempt, anchors)
    LaunchedEffect(snapshot.planning.goals, expected) { if (expected != null && snapshot.planning.goals.any { it.id == goal.id && it.allocatedMinor == expected }) onClose() }
    EditorSheet("分配與歸還", requestClose, closeEnabled = !busy, footer = {
        FormFooter(busy, error, feedback, if (returning) "確認歸還" else "確認分配", "save-allocation", {
            runCatching {
                val value = Ledger.parseAmount(amount)
                require(value > 0) { "金額必須大於 0。" }
                val delta = if (returning) -value else value
                val updated = Planning.allocate(snapshot, goal.id, delta)
                expected = updated.planning.goals.single { it.id == goal.id }.allocatedMinor
                error = null; onAllocate(goal.id, delta)
            }.onFailure { attempt++; error = it.message ?: "無法調整分配。" }
        })
    }) {
        Text("${goal.name} · 已分配 ${moneyFormatter()(goal.allocatedMinor)}", fontWeight = FontWeight.SemiBold)
        ChoiceField("操作", returning, listOf(false, true), { if (it) "歸還分配" else "增加分配" }, { returning = it }, !busy)
        Box(Modifier.bringIntoViewRequester(anchors[0])) { PlanningTextField(amount, { amount = it }, "金額", "allocation-amount", busy, amount = true) }
        Text("只調整目標的資金標記，不會修改帳戶餘額。", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}
