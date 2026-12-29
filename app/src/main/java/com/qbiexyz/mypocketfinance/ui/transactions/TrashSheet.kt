package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.qbiexyz.mypocketfinance.core.*
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun TrashSheet(
    snapshot: LedgerSnapshot,
    busy: Boolean,
    feedback: String?,
    onClose: () -> Unit,
    onRestore: (String) -> Unit
) {
    var clock by remember { mutableStateOf(Instant.now()) }
    var selected by remember { mutableStateOf<DeletedTransaction?>(null) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) clock = Instant.now()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        while (true) { delay(30_000); clock = Instant.now() }
    }
    LaunchedEffect(snapshot, selected) {
        selected?.let { entry ->
            if (snapshot.trash.none { it.transaction.id == entry.transaction.id } &&
                snapshot.transactions.any { it == entry.transaction }) selected = null
        }
    }
    val entries = snapshot.trash.filter { clock.isBefore(Trash.expiresAt(it)) }
        .sortedByDescending { Instant.parse(it.deletedAt) }
    EditorSheet("垃圾桶", { if (!busy) onClose() }) {
        Text("刪除後保留 30 天，期間不計入餘額、收支或預算。復原會保留原日期、分類與金額。", color = Muted)
        Text("垃圾桶紀錄保留 30 天，還原後不重新起算。App 內備份已加密，手機匯出與 pCloud 的 ZIP 未加密。既有備份不會改寫。", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (selected == null) feedback?.let { Text(it, color = Coral, modifier = Modifier.testTag("trash-feedback")) }
        if (entries.isEmpty()) Text("垃圾桶是空的", modifier = Modifier.testTag("trash-empty"))
        Column(Modifier.fillMaxWidth().testTag("trash-list")) {
            entries.forEach { entry ->
                PlanningCard("trash-${entry.transaction.id}") {
                    TrashTransactionDetails(entry.transaction, snapshot)
                    Text("刪除：${trashTime(entry.deletedAt)}", color = Muted, style = MaterialTheme.typography.bodySmall)
                    Text("到期：${trashTime(Trash.expiresAt(entry).toString())}", color = Muted, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(
                        onClick = { selected = entry }, enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("restore-${entry.transaction.id}")
                    ) { Text(if (entry.groupId != null) "復原整組" else "復原交易") }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
    selected?.let { entry ->
        val stillAvailable = clock.isBefore(Trash.expiresAt(entry)) && snapshot.trash.any { it == entry }
        EditorSheet("確認復原", { if (!busy) selected = null }) {
            TrashTransactionDetails(entry.transaction, snapshot)
            if (entry.groupId != null) Text("這組消費與退款將一起復原，共 ${snapshot.trash.count { it.groupId == entry.groupId && it.restoreWithGroup }} 筆。", color = Accent)
            Text("將回到 ${entry.transaction.date} 的帳本，並重新計算該期收支、帳戶餘額與預算。" +
                if (entry.transaction.splits.isNotEmpty()) "所有拆分子項會一起復原。" else "", color = Muted)
            if (!stillAvailable) Text("這筆紀錄已到期或已變更，無法復原。", color = Coral)
            feedback?.let { Text(it, color = Coral, modifier = Modifier.testTag("restore-feedback")) }
            Button(onClick = { onRestore(entry.transaction.id) }, enabled = !busy && stillAvailable,
                modifier = Modifier.fillMaxWidth().testTag("confirm-restore")) { Text("確認復原") }
            OutlinedButton(onClick = { selected = null }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("取消") }
        }
    }
}

@Composable
private fun TrashTransactionDetails(tx: Transaction, snapshot: LedgerSnapshot) {
    val accounts = snapshot.accounts.associateBy { it.id }
    val categories = snapshot.categories.associateBy { it.id }
    val type = when (tx.type) {
        TransactionType.INCOME -> "收入"
        TransactionType.EXPENSE -> "支出"
        TransactionType.TRANSFER -> "轉帳"
        TransactionType.REPAYMENT -> "繳卡費"
        TransactionType.REFUND -> "退款"
    }
    val account = listOfNotNull(tx.fromAccountId?.let { accounts[it]?.name }, tx.toAccountId?.let { accounts[it]?.name }).joinToString(" → ")
    Text(tx.title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
    Text("${tx.date} · $type · ${moneyFormatter()(tx.amountMinor)}", color = Paper)
    Text(account, color = Muted)
    if (tx.splits.isEmpty()) tx.categoryId?.let { categories[it] }?.let { Text("${it.major} · ${it.minor}", color = Muted) }
    else {
        Text("拆分 ${tx.splits.size} 項", color = Muted, style = MaterialTheme.typography.labelLarge)
        tx.splits.forEach { part ->
            val category = categories[part.categoryId]
            Text("${part.title.ifBlank { "子項" }} · ${category?.major} / ${category?.minor} · ${moneyFormatter()(part.amountMinor)}", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (tx.note.isNotBlank()) Text(tx.note, color = Muted, style = MaterialTheme.typography.bodySmall)
}

private fun trashTime(value: String): String = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    .withZone(ZoneId.of("Asia/Taipei")).format(Instant.parse(value))
