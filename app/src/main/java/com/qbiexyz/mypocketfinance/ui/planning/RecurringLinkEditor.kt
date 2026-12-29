package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

internal fun RecurringRule.exemptLabel() = if (type == TransactionType.INCOME) "本期免收" else "本期免付"

@Composable
internal fun RecurringLinkEditor(
    snapshot: LedgerSnapshot, item: DueOccurrence, candidates: List<RecurringMatch>, busy: Boolean,
    feedback: String?, onClose: () -> Unit, onSubmit: (RecurringMatch) -> Unit
) {
    val format = moneyFormatter()
    val hidden = LocalAmountsHidden.current
    val rule = item.rule
    val income = rule.type == TransactionType.INCOME
    val account = snapshot.accounts.find { it.id == rule.accountId }?.name.orEmpty()
    val categoryNames = remember(snapshot.categories) { snapshot.categories.associate { it.id to categoryName(it) } }
    var selected by remember(item) { mutableStateOf<RecurringMatch?>(null) }
    var limit by remember(item) { mutableIntStateOf(10) }
    val current = selected?.takeIf { it in candidates }
    val changed = snapshot.planning.rules.none { it == rule } ||
        snapshot.planning.occurrences.any { it.ruleId == rule.id && it.dueDate == item.dueDate }
    val error = when {
        changed -> "本期已變更，請返回待確認清單。"
        candidates.isEmpty() -> "目前沒有可連結的交易。"
        selected != null && current == null -> "選取的交易已變動，請重新選擇。"
        else -> null
    }
    EditorSheet("核對既有交易", onClose, closeEnabled = !busy, footer = {
        FormFooter(busy, error, feedback, if (income) "連結為已收" else "連結為已付", "submit-link",
            { current?.let(onSubmit) }, saveEnabled = current != null && !changed,
            leading = { TextButton(onClick = onClose, enabled = !busy, modifier = Modifier.testTag("link-later")) { Text("暫不處理") } })
    }) {
        Text(rule.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("${item.dueDate} 到期 · 預計${typeLabel(rule.type)} NT$ ${format(rule.amountMinor)}")
        Text(listOfNotNull(account, categoryNames[rule.categoryId]).joinToString(" · "), color = Muted)
        Text("請選擇一筆已記帳的${typeLabel(rule.type)}。只標記本期，不會再記一筆。", color = Accent)
        Text("同帳戶 · 到期日前後 ${RecurringPayments.WINDOW_DAYS} 天 · 共 ${candidates.size} 筆",
            style = MaterialTheme.typography.labelLarge, color = Muted)
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            candidates.take(limit).forEach { option ->
                val tx = option.transaction
                val checked = current == option
                val days = ChronoUnit.DAYS.between(LocalDate.parse(item.dueDate), LocalDate.parse(tx.date))
                val timing = when {
                    days < 0 -> "提早 ${-days} 天"
                    days > 0 -> "晚 $days 天"
                    else -> "同一天"
                }
                val delta = option.netMinor - rule.amountMinor
                val difference = when {
                    hidden -> "差額 ••••"
                    delta == 0L -> "金額相同"
                    abs(delta) < 100 -> if (delta > 0) "多不到 1 元" else "少不到 1 元"
                    delta > 0 -> "多 ${format(delta)} 元"
                    else -> "少 ${format(-delta)} 元"
                }
                key(tx.id) {
                    Surface(shape = MaterialTheme.shapes.medium, color = if (checked) MaterialTheme.colorScheme.secondaryContainer else Panel) {
                        Row(Modifier.fillMaxWidth().testTag("match-${tx.id}")
                            .selectable(checked, enabled = !busy && !changed, role = Role.RadioButton, onClick = { selected = option })
                            .padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(checked, onClick = null, enabled = !busy && !changed)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(tx.title, fontWeight = FontWeight.SemiBold)
                                val category = if (tx.splits.isNotEmpty()) "拆分交易 · 整筆連結" else categoryNames[tx.categoryId]
                                Text(listOfNotNull(tx.date, category).joinToString(" · "),
                                    color = Muted, style = MaterialTheme.typography.bodySmall)
                                if (tx.note.isNotBlank() && !hidden) Text(tx.note, style = MaterialTheme.typography.bodySmall)
                                if (option.refundedMinor > 0) {
                                    Text("原支出 ${format(tx.amountMinor)} · 已退 ${format(option.refundedMinor)}",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                AmountText("NT$ ${format(option.netMinor)}", style = MaterialTheme.typography.titleMedium)
                                Text("$timing · $difference", Modifier.testTag("difference-${tx.id}"),
                                    color = if (days != 0L || !hidden && delta != 0L) Caution else Muted,
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
        if (limit < candidates.size) OutlinedButton(onClick = { limit += 10 }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("顯示更多交易")
        }
    }
}

@Composable
internal fun RecurringHistoryCard(
    occurrence: RecurringOccurrence, rule: RecurringRule?, match: RecurringMatch?, today: LocalDate,
    busy: Boolean, onTransaction: (Transaction) -> Unit, onUndo: () -> Unit
) {
    val format = moneyFormatter()
    val link = occurrence.link
    val status = when (occurrence.status) {
        OccurrenceStatus.CONFIRMED -> "已確認入帳"
        OccurrenceStatus.LINKED -> "已連結既有交易"
        OccurrenceStatus.SKIPPED -> when (occurrence.exemptType) {
            TransactionType.INCOME -> "本期免收"
            TransactionType.EXPENSE -> "本期免付"
            else -> "已略過"
        }
    }
    PlanningCard("occurrence-${occurrence.id}", compact = true) {
        Text(rule?.title ?: "固定收支", fontWeight = FontWeight.Medium)
        Text("${occurrence.dueDate} · $status", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (match == null && occurrence.transactionId != null) {
            Text("原交易已刪除，本期仍維持已處理。", color = Caution)
        }
        if (match != null) {
            val tx = match.transaction
            Text("${tx.date} · ${tx.title}", style = MaterialTheme.typography.bodyMedium)
            val amountLabel = if (match.refundedMinor > 0) "退款後淨額" else typeLabel(tx.type)
            Text("$amountLabel NT$ ${format(match.netMinor)}")
            if (link != null && match.differsFrom(link)) {
                Text("原交易已變更。連結時為 ${link.date}，NT$ ${format(link.amountMinor)}，請核對。", color = Caution)
            }
            if (match.netMinor == 0L) Text("已全額退款，本期仍維持已處理。", color = Caution)
            else if (match.refundedMinor > 0) Text("已退款 NT$ ${format(match.refundedMinor)}", color = Muted)
            if (tx.date > today.toString()) Text("交易日期尚未到，尚未計入已支付。", color = Caution)
        }
        if (rule?.active == false && occurrence.status != OccurrenceStatus.CONFIRMED) {
            Text("規則已暫停，恢復後才會顯示待確認。", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (match != null || occurrence.status != OccurrenceStatus.CONFIRMED) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (match != null) TextButton(onClick = { onTransaction(match.transaction) }, enabled = !busy,
                    modifier = Modifier.testTag("occurrence-transaction-${occurrence.id}")) { Text("查看交易") }
                if (link != null) TextButton(onClick = onUndo, enabled = !busy,
                    modifier = Modifier.testTag("unlink-${occurrence.ruleId}-${occurrence.dueDate}")) { Text("解除連結") }
                if (occurrence.status == OccurrenceStatus.SKIPPED) TextButton(onClick = onUndo, enabled = !busy,
                    modifier = Modifier.testTag("undo-skip-${occurrence.ruleId}-${occurrence.dueDate}")) { Text("撤回") }
            }
        }
    }
}
