package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private data class ReconciliationBaseline(val fingerprint: String, val balance: Long) : java.io.Serializable
private data class PendingReconciliation(val baseline: ReconciliationBaseline, val actual: Long, val previousIds: Set<String>)

@Composable
internal fun ReconciliationSheet(
    snapshot: LedgerSnapshot, accountId: String, busy: Boolean, feedback: String?,
    onClose: () -> Unit, onSave: (String, Long, String) -> Unit, onTransactions: (String) -> Unit
) {
    val account = snapshot.accounts.find { it.id == accountId }
    val today = rememberLedgerToday()
    val current = remember(snapshot, accountId, today) {
        runCatching { ReconciliationBaseline(Planning.fingerprint(snapshot, accountId, today), Ledger.balancesAsOf(snapshot, today).getValue(accountId)) }
    }
    // Keep the compared ledger frozen while the user checks their bank or wallet.
    // Refresh is explicit: a new snapshot must never silently change the comparison target.
    var baseline by rememberSaveable(accountId) { mutableStateOf(current.getOrNull()) }
    var actual by rememberSaveable(accountId) { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<PendingReconciliation?>(null) }
    val actualMinor = runCatching { Ledger.parseAmount(actual) }.getOrNull()
    val stale = baseline != null && current.getOrNull() != baseline
    val records = remember(snapshot.planning.reconciliations, accountId) {
        snapshot.planning.reconciliations.filter { it.accountId == accountId }.sortedByDescending { Instant.parse(it.checkedAt) }.take(10)
    }
    LaunchedEffect(snapshot.planning.reconciliations, pending) {
        pending?.let { submitted ->
            if (snapshot.planning.reconciliations.any {
                    it.id !in submitted.previousIds && it.accountId == accountId && it.fingerprint == submitted.baseline.fingerprint &&
                        it.ledgerBalanceMinor == submitted.baseline.balance && it.actualBalanceMinor == submitted.actual
                }) onClose()
        }
    }
    EditorSheet("帳戶對帳", { if (!busy) onClose() }) {
        val format = moneyFormatter()
        val dismissInput = inputDismissAction()
        Text(account?.name ?: "找不到帳戶", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        PlanningCard("reconciliation-baseline") {
            Text(if (account?.kind == AccountKind.CREDIT) "帳本未繳總額" else "帳本餘額", color = Muted)
            Text(baseline?.balance?.let { "NT$ ${format(it)}" } ?: "無法取得", color = Paper, style = MaterialTheme.typography.headlineSmall)
            if (account?.kind == AccountKind.CREDIT) {
                Text("請比對信用卡目前未繳總額，含尚未出帳交易；不是本期帳單應繳金額。溢繳請輸入負數。", color = Muted, style = MaterialTheme.typography.bodySmall)
            } else Text("請比對銀行目前餘額或實際現金。", color = Muted, style = MaterialTheme.typography.bodySmall)
            if (stale) {
                Text("核對期間帳本已變更，請更新基準後重新比對。", Modifier.testTag("reconciliation-stale"), color = Coral)
                current.getOrNull()?.let { Text("最新帳本金額 NT$ ${format(it.balance)}", color = Muted) }
            }
            OutlinedButton(onClick = { dismissInput(); baseline = current.getOrNull(); pending = null; error = null }, enabled = !busy && current.isSuccess, modifier = Modifier.testTag("refresh-reconciliation")) { Text("更新核對基準") }
        }
        records.firstOrNull()?.let { last ->
            ExpandableDetails("上次核對後的異動", "reconciliation-changes") {
                val changes = remember(snapshot, last, today) { ReconciliationChanges.since(snapshot, last, today) }
                ReconciliationMovementList(last, changes, account?.kind == AccountKind.CREDIT)
            }
        }
        PlanningTextField(actual, { actual = it }, if (account?.kind == AccountKind.CREDIT) "實際未繳總額" else "實際餘額", "reconciliation-actual", busy, amount = true, signed = true)
        if (actualMinor != null && baseline != null) {
            val difference = actualMinor.toBigInteger() - requireNotNull(baseline).balance.toBigInteger()
            PlanningCard("reconciliation-difference") {
                Text(if (difference == BigInteger.ZERO) "金額相符" else "金額有差異", color = if (difference == BigInteger.ZERO) Mint else Coral, fontWeight = FontWeight.SemiBold)
                Text("差額（實際 − 帳本）${if (LocalAmountsHidden.current) "NT$ ••••" else TwdDisplay.difference(difference)}", color = if (difference == BigInteger.ZERO) Mint else Coral)
            }
        }
        Text("儲存核對結果只新增對帳紀錄，不會調整期初餘額，也不會產生調整交易。金額有差異時可先查看交易紀錄。", color = Muted, style = MaterialTheme.typography.bodySmall)
        current.exceptionOrNull()?.let { Text(it.message ?: "無法讀取帳本餘額", color = Coral) }
        PlanningErrors(error, feedback)
        Button(enabled = !busy && baseline != null && !stale, modifier = Modifier.fillMaxWidth().testTag("save-reconciliation"), onClick = {
            dismissInput()
            runCatching {
                val frozen = requireNotNull(baseline) { "無法取得核對基準。" }
                val value = Ledger.parseAmount(actual)
                require(current.getOrNull() == frozen && Planning.fingerprint(snapshot, accountId) == frozen.fingerprint) {
                    "帳本已變更，請更新核對基準。"
                }
                error = null
                pending = PendingReconciliation(frozen, value, snapshot.planning.reconciliations.map { it.id }.toSet())
                onSave(accountId, value, frozen.fingerprint)
            }.onFailure { error = it.message ?: "無法儲存對帳紀錄。" }
        }) { Text(if (actualMinor != null && actualMinor != baseline?.balance) "儲存有差異的核對結果" else "儲存核對結果") }
        OutlinedButton(onClick = { dismissInput(); onTransactions(accountId) }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("reconciliation-transactions")) { Text("查看這個帳戶的交易") }
        HorizontalDivider()
        Text("最近對帳紀錄", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (records.isEmpty()) Text("尚無對帳紀錄。", color = Muted)
        records.forEach { record ->
            val isCurrent = runCatching { Planning.isCurrent(snapshot, record) }.getOrDefault(false)
            val matched = record.actualBalanceMinor == record.ledgerBalanceMinor
            PlanningCard("reconciliation-record-${record.id}") {
                val checkedAt = runCatching { Instant.parse(record.checkedAt).atZone(ZoneId.of("Asia/Taipei")).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) + "（台北）" }.getOrDefault(record.checkedAt)
                Text(checkedAt, color = Muted, style = MaterialTheme.typography.bodySmall)
                Text(if (matched) "當時金額相符" else "當時金額有差異", fontWeight = FontWeight.Medium, color = if (matched) Mint else Coral)
                Text("帳本 ${format(record.ledgerBalanceMinor)} · 實際 ${format(record.actualBalanceMinor)}", style = MaterialTheme.typography.bodySmall)
                if (!matched && !LocalAmountsHidden.current) {
                    val gap = record.actualBalanceMinor.toBigInteger() - record.ledgerBalanceMinor.toBigInteger()
                    Text("差額 " + TwdDisplay.difference(gap), style = MaterialTheme.typography.bodySmall, color = Coral)
                }
                Text(if (isCurrent) "核對基準仍有效" else "帳本已變動，需重新核對", color = if (isCurrent) Muted else Coral, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ReconciliationMovementList(last: Reconciliation, changes: List<MovementChange>, credit: Boolean) {
    val hidden = LocalAmountsHidden.current
    fun amount(row: CheckedMovement) = if (hidden) "••••" else (if (row.amountMinor >= 50) "+" else "") + money(row.amountMinor)
    var limit by rememberSaveable(last.id) { mutableIntStateOf(12) }
    val checkedAt = Instant.parse(last.checkedAt).atZone(ZoneId.of("Asia/Taipei")).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("上次核對 $checkedAt", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (last.movements == null) Text("舊版核對只有總額，僅列出可由時間辨識的交易與交割。", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (changes.isEmpty()) Text(if (last.movements == null) "目前沒有可辨識的款項異動。" else "金額、日期與項目均無異動。", color = Muted)
        if (changes.isNotEmpty() && credit) Text("正數增加未繳額，負數減少未繳額。", color = Muted, style = MaterialTheme.typography.bodySmall)
        for (change in changes.take(limit)) {
            val row = change.entry
            Column(Modifier.fillMaxWidth().testTag("reconciliation-change-${row.key}")) {
                Text(listOf(change.kind.label, row.date, row.kind.label).filter(String::isNotEmpty).joinToString(" · "), color = Muted, style = MaterialTheme.typography.labelMedium)
                Text(listOf(row.title, amount(row)).filter(String::isNotEmpty).joinToString("　"), color = Paper)
                if (change.kind == MovementChangeKind.CHANGED) {
                    val old = requireNotNull(change.before)
                    val differences = buildList {
                        if (old.date != row.date) add(old.date)
                        if (old.kind != row.kind) add(old.kind.label)
                        if (old.title != row.title && old.title.isNotBlank()) add(old.title)
                        if (old.amountMinor != row.amountMinor) add(amount(old))
                    }
                    if (differences.isNotEmpty()) Text("原為 ${differences.joinToString(" · ")}", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            HorizontalDivider()
        }
        if (changes.size > limit) TextButton(onClick = { limit += 12 }, modifier = Modifier.fillMaxWidth()) { Text("查看更多（剩餘 ${changes.size - limit} 筆）") }
    }
}
