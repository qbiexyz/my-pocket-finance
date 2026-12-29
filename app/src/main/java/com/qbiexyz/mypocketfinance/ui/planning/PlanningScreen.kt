@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.qbiexyz.mypocketfinance.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.time.LocalDate
import kotlinx.coroutines.delay

@Composable
internal fun PlanningScreen(
    snapshot: LedgerSnapshot, busy: Boolean, feedback: String?,
    onSaveRule: (RecurringRule) -> Unit,
    onConfirm: (String, String, Long, String) -> Unit,
    onSkip: (String, String) -> Unit,
    onSaveBudget: (MonthlyBudget) -> Unit, onDeleteBudget: (String) -> Unit,
    onSaveGoal: (SavingsGoal) -> Unit, onAllocate: (String, Long) -> Unit,
    onDeleteGoal: (String) -> Unit, onRequestNotifications: () -> Unit,
    notificationsEnabled: Boolean, onCopyBudgets: (String) -> Unit,
    onUndoSkip: (String, String) -> Unit = { _, _ -> },
    onBudgetTransactions: (MonthlyBudget) -> Unit = {},
    focusRuleId: String? = null, focusDueDate: String? = null,
    onTransaction: (Transaction) -> Unit = {},
    onLink: (DueOccurrence, RecurringMatch) -> Unit = { _, _ -> },
    onUnlink: (RecurringOccurrence) -> Unit = {},
    onReceipt: (String) -> Unit = {}
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val panelState = rememberSaveableStateHolder()
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) { PageHeading("規劃") { MoneyVisibilityButton("planning-privacy") } }
        TabRow(selectedTabIndex = tab, containerColor = Ink) {
            listOf("固定收支", "預算", "儲蓄目標").forEachIndexed { index, label ->
                Tab(selected = tab == index, onClick = { tab = index }, text = { Text(label) }, selectedContentColor = Accent, unselectedContentColor = Muted, modifier = Modifier.testTag("planning-tab-$index"))
            }
        }
        feedback?.let { Text(it, Modifier.padding(horizontal = 20.dp, vertical = 8.dp).testTag("planning-feedback"), color = Coral, style = MaterialTheme.typography.bodySmall) }
        panelState.SaveableStateProvider(tab) {
            when (tab) {
                0 -> RecurringPanel(snapshot, busy, feedback, onSaveRule, onConfirm, onSkip, onRequestNotifications,
                    notificationsEnabled, onUndoSkip, onTransaction, focusRuleId, focusDueDate,
                    onLink, onUnlink, onReceipt)
                1 -> BudgetsPanel(snapshot, busy, feedback, onSaveBudget, onDeleteBudget, onCopyBudgets, onBudgetTransactions)
                2 -> GoalsPanel(snapshot, busy, feedback, onSaveGoal, onAllocate, onDeleteGoal)
            }
        }
    }
}

@Composable
internal fun RevealPlanningError(error: String?, index: Int, attempt: Int, anchors: List<BringIntoViewRequester>) {
    LaunchedEffect(error, index, attempt) {
        if (error != null) {
            // Step changes and IME dismissal need a layout before locating the invalid field.
            delay(150)
            anchors.getOrNull(index)?.bringIntoView()
        }
    }
}

internal fun requireFormDate(value: String, label: String): LocalDate {
    val normalized = value.trim()
    val parsed = runCatching { LocalDate.parse(normalized) }.getOrNull()
    require(parsed != null && parsed.year in 1..9999 && parsed.toString() == normalized) { "$label 必須是有效的 yyyy-MM-dd。" }
    return parsed
}

@Composable
internal fun PlanningSectionToggle(label: String, expanded: Boolean, tag: String, modifier: Modifier = Modifier, onToggle: () -> Unit) {
    val angle by animateFloatAsState(if (expanded) 180f else 0f, tween(160), label = "展開箭頭")
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag).semantics { stateDescription = if (expanded) "已展開" else "已收合" }.clickable(onClick = onToggle), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Icon(Icons.Default.ExpandMore, null, Modifier.rotate(angle), tint = Muted)
    }
}

/** Only the solid, posted portion is progress. The lighter portion is a projection. */
@Composable
internal fun PlanningProgress(
    postedMinor: Long, limitMinor: Long, postedColor: Color = Accent,
    projectedMinor: java.math.BigInteger = postedMinor.toBigInteger()
) {
    val track = Modifier.fillMaxWidth().height(8.dp)
    // Do not expose a balance ratio through shape or accessibility while amounts are masked.
    if (LocalAmountsHidden.current) {
        Spacer(track)
        return
    }
    fun fraction(value: Number) = (value.toDouble() / limitMinor).coerceIn(0.0, 1.0).toFloat()
    val posted = fraction(postedMinor)
    val solid by animateFloatAsState(posted, tween(180), label = "目前進度")
    val projected by animateFloatAsState(fraction(projectedMinor), tween(180), label = "預計進度")
    val background = MaterialTheme.colorScheme.surfaceVariant
    Canvas(track.clip(RoundedCornerShape(4.dp)).semantics {
        progressBarRangeInfo = ProgressBarRangeInfo(posted, 0f..1f)
    }) {
        drawRect(background)
        drawRect(Accent.copy(alpha = .36f), size = Size(size.width * projected, size.height))
        drawRect(postedColor, size = Size(size.width * solid, size.height))
    }
}

@Composable
internal fun PlanningTextField(value: String, onChange: (String) -> Unit, label: String, tag: String, busy: Boolean, amount: Boolean = false, signed: Boolean = false) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth().testTag(tag), label = { Text(label) }, singleLine = true, enabled = !busy, keyboardOptions = KeyboardOptions(keyboardType = if (amount && !signed) KeyboardType.Decimal else KeyboardType.Text))
}

@Composable
internal fun PlanningErrors(error: String?, feedback: String?) {
    error?.let { Text(it, color = Coral, modifier = Modifier.testTag("planning-form-error")) }
    if (feedback != error) feedback?.let { Text(it, color = Coral, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("planning-form-feedback")) }
}

@Composable
internal fun PlanningCard(tag: String? = null, compact: Boolean = false, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(if (tag == null) modifier.fillMaxWidth() else modifier.fillMaxWidth().testTag(tag), colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = if (compact) 8.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp), content = content)
    }
}

@Composable
internal fun PlanningConfirmation(title: String, description: String, busy: Boolean, feedback: String?, action: String, tag: String, onClose: () -> Unit, onConfirm: () -> Unit) {
    EditorSheet(title, { if (!busy) onClose() }, closeEnabled = !busy, footer = {
        FormFooter(busy, null, feedback, action, tag, onConfirm,
            leading = { OutlinedButton(onClick = onClose, enabled = !busy) { Text("取消") } })
    }) {
        Text(description)
    }
}

internal fun frequencyLabel(value: RecurrenceFrequency) = when (value) {
    RecurrenceFrequency.WEEKLY -> "每週"
    RecurrenceFrequency.MONTHLY -> "每月"
    RecurrenceFrequency.YEARLY -> "每年"
}

@Composable
internal fun PlanningCardActions(tag: String, enabled: Boolean, onEdit: () -> Unit, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.testTag("menu-$tag")) { Icon(Icons.Default.MoreVert, "更多操作", tint = Muted) }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(text = { Text("編輯") }, enabled = enabled, modifier = Modifier.testTag("edit-$tag"), onClick = { open = false; onEdit() })
            DropdownMenuItem(text = { Text("刪除", color = Coral) }, enabled = enabled, modifier = Modifier.testTag("delete-$tag"), onClick = { open = false; onDelete() })
        }
    }
}
