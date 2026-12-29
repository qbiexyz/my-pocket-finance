package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.core.*
import java.math.BigInteger
import java.time.LocalDate
import java.time.YearMonth

@Composable
internal fun CardStatementSheet(
    snapshot: LedgerSnapshot, cardId: String, busy: Boolean, feedback: String?, onClose: () -> Unit,
    onSaveSetup: (CardBillingSetup) -> Unit, onSaveBill: (CardBill, CardBill?) -> Unit,
    onConfirm: (CardBill, CardPaymentReview) -> Unit, requestedMonth: String? = null,
    onStatementItem: ((Transaction, CardBill) -> Unit)? = null,
    onForecast: (() -> Unit)? = null,
    foreignItems: @Composable (CardBill) -> Unit = {}
) {
    val card = snapshot.accounts.find { it.id == cardId } ?: return
    val today = rememberLedgerToday()
    val setup = snapshot.planning.cardSetup?.takeIf { it.cardId == cardId }
    val bills = snapshot.planning.cardBills.filter { it.cardId == cardId }
    var editingSetup by rememberSaveable(cardId) { mutableStateOf(false) }
    var submittedSetup by remember { mutableStateOf<CardBillingSetup?>(null) }
    LaunchedEffect(setup, submittedSetup) {
        if (submittedSetup != null && setup == submittedSetup) { editingSetup = false; submittedSetup = null }
    }
    EditorSheet("${card.name}帳單", onClose) {
        if (editingSetup || setup == null && bills.isEmpty()) {
            CardSetupForm(snapshot, card, busy, feedback, onSave = { value -> submittedSetup = value; onSaveSetup(value) })
            if (setup != null || bills.isNotEmpty()) TextButton(onClick = { editingSetup = false }) { Text("返回帳單") }
        } else {
            val monthNow = YearMonth.from(today)
            val lastClosed = if (setup != null && today.dayOfMonth < minOf(setup.closeDay, monthNow.lengthOfMonth())) monthNow.minusMonths(1) else monthNow
            val initial = bills.firstOrNull { it.month == requestedMonth }?.month ?:
                bills.filterNot { it.confirmed }.minByOrNull { it.dueDate }?.month ?:
                if (setup == null) bills.maxOf { it.month } else lastClosed.toString()
            var monthText by rememberSaveable(cardId, requestedMonth) { mutableStateOf(initial) }
            val month = YearMonth.parse(monthText)
            MonthSelector(month, { monthText = it.toString() }, "bill-")
            val stored = bills.find { it.month == monthText }
            val focused = monthText == requestedMonth && stored != null
            if (!card.archived || focused) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (focused) ForecastSelection("資金預估所選帳單", "bill-focus-$cardId-$monthText",
                    Modifier.weight(1f).wrapContentWidth(Alignment.Start))
                if (!card.archived) TextButton(onClick = { editingSetup = true }, modifier = Modifier.testTag("bill-settings")) { Text("扣繳設定") }
            }
            val template = stored ?: setup?.let { CardStatements.template(it, month) }
            if (template == null) Text("本月沒有已儲存的帳單。", color = Muted)
            else key(cardId, monthText) {
                StatementForm(snapshot, template, stored, busy, feedback, today, onSaveBill, onConfirm, onStatementItem, onForecast, foreignItems)
            }
        }
    }
}

@Composable
private fun CardSetupForm(snapshot: LedgerSnapshot, card: Account, busy: Boolean, feedback: String?, onSave: (CardBillingSetup) -> Unit) {
    val dismissInput = inputDismissAction()
    val active = snapshot.planning.cardSetup
    val own = active?.takeIf { it.cardId == card.id }
    val banks = snapshot.accounts.filter { it.kind == AccountKind.BANK && !it.archived }
    var bankId by rememberSaveable(card.id) { mutableStateOf(own?.bankId ?: banks.singleOrNull()?.id) }
    var closing by rememberSaveable(card.id) { mutableStateOf(own?.closeDay?.toString().orEmpty()) }
    var debit by rememberSaveable(card.id) { mutableStateOf(own?.debitDay?.toString().orEmpty()) }
    var fee by rememberSaveable(card.id) { mutableStateOf(Ledger.formatAmount((own?.foreignFeeBps ?: 150).toLong())) }
    var error by remember { mutableStateOf<String?>(null) }
    Text("全額自動扣繳", style = MaterialTheme.typography.titleMedium)
    if (active != null && own == null) Text("儲存後以這張卡作為扣繳卡，先前帳單仍可查閱。", color = Muted)
    AccountField("扣款帳戶", banks.find { it.id == bankId }, banks, !busy) { bankId = it.id; error = null }
    PlanningTextField(closing, { closing = it; error = null }, "每月結帳日（1–31）", "bill-close-day", busy, amount = true)
    PlanningTextField(debit, { debit = it; error = null }, "每月扣款日（1–31）", "bill-debit-day", busy, amount = true)
    PlanningTextField(fee, { fee = it; error = null }, "國外交易手續費（%）", "bill-foreign-fee", busy, amount = true)
    Text("短月取月底；各期可依銀行明細改日期。", style = MaterialTheme.typography.bodySmall, color = Muted)
    PlanningErrors(error, feedback)
    Button(onClick = {
        val closeDay = closing.toIntOrNull()
        val debitDay = debit.toIntOrNull()
        val selected = banks.find { it.id == bankId }
        val rate = runCatching { Ledger.parseAmount(fee) }.getOrNull()
        if (selected == null) error = "請選擇扣款銀行。"
        else if (closeDay == null || closeDay !in 1..31 || debitDay == null || debitDay !in 1..31) error = "每月日期請填 1 至 31。"
        else if (rate == null || rate !in 0L..1000L) error = "國外交易手續費請填 0 至 10%，最多兩位小數。"
        else {
            dismissInput()
            onSave(CardBillingSetup(card.id, selected.id, closeDay, debitDay, rate.toInt()))
        }
    }, enabled = !busy && !card.archived, modifier = Modifier.fillMaxWidth().testTag("bill-save-settings")) { Text("儲存扣繳設定") }
}

@Composable
private fun StatementForm(snapshot: LedgerSnapshot, template: CardBill, stored: CardBill?, busy: Boolean, feedback: String?,
    today: LocalDate, onSave: (CardBill, CardBill?) -> Unit, onConfirm: (CardBill, CardPaymentReview) -> Unit,
    onStatementItem: ((Transaction, CardBill) -> Unit)?,
    onForecast: (() -> Unit)?,
    foreignItems: @Composable (CardBill) -> Unit) {
    val dismissInput = inputDismissAction()
    val hide = LocalAmountsHidden.current
    fun display(value: BigInteger) = if (hide) "••••" else money(value)
    fun outstanding(value: BigInteger) = if (hide) "NT$ ••••" else TwdDisplay.shortfall(value)
    var amount by rememberSaveable(stored?.actualMinor) { mutableStateOf(stored?.let { Ledger.inputAmount(it.actualMinor) }.orEmpty()) }
    var start by rememberSaveable(template.startDate) { mutableStateOf(template.startDate) }
    var close by rememberSaveable(template.closeDate) { mutableStateOf(template.closeDate) }
    var due by rememberSaveable(template.dueDate) { mutableStateOf(template.dueDate) }
    var error by remember { mutableStateOf<String?>(null) }
    val actual = runCatching { Ledger.parseAmount(amount) }.getOrNull()?.takeIf { it >= 0 }
    val draft = template.copy(startDate = start, closeDate = close, dueDate = due, actualMinor = actual ?: 0)
    // An incomplete date must never feed a string comparison or appear to be a new statement.
    val periodValid = remember(start, close, template.month) {
        runCatching {
            val first = LocalDate.parse(start)
            val last = LocalDate.parse(close)
            first.year in 1..9999 && first < last && YearMonth.from(last).toString() == template.month
        }.getOrDefault(false)
    }
    val bankName = snapshot.accounts.find { it.id == template.bankId }?.name ?: "扣款銀行"
    if (periodValid) {
        val estimate = remember(snapshot.transactions, start, close, template.cardId, template.month) {
            CardStatements.estimate(snapshot, draft)
        }
        val included = remember(snapshot.transactions, start, close, template.cardId, template.month) {
            snapshot.transactions.filter { CardStatements.includes(it, draft) }
        }
        val unconfirmed = included.count { it.foreignCard?.confirmed == false }
        StatementEstimate(start, close, display(estimate), unconfirmed, actual?.toBigInteger()?.minus(estimate))
        if (included.isNotEmpty()) StatementItems(included, draft, busy, onStatementItem)
        foreignItems(draft)
    } else {
        Text("請核對帳期開始與本月結帳日，再查看估算與明細。", color = Coral)
    }
    if (stored?.confirmed == true) {
        Text("已確認 · 帳單應繳 NT$ ${display(stored.actualMinor.toBigInteger())}", color = Paper)
        Text("扣款帳戶 $bankName · $due", color = Muted)
        if (!CardStatements.paymentsIntact(snapshot, stored)) Text("已連結的繳卡費交易有異動，請到交易頁或垃圾桶核對。", color = Coral)
        return
    }
    PlanningTextField(amount, { amount = it; error = null }, "銀行帳單實際應繳（台幣）", "bill-actual", busy, amount = true)
    ExpandableDetails("帳期與扣款日 · $due", "bill-dates") {
        PlanningTextField(start, { start = it; error = null }, "帳期開始（yyyy-MM-dd）", "bill-start", busy)
        PlanningTextField(close, { close = it; error = null }, "本次結帳日（當日列入下期）", "bill-close", busy)
        PlanningTextField(due, { due = it; error = null }, "實際扣款日（yyyy-MM-dd）", "bill-due", busy)
    }
    PlanningErrors(error, feedback)
    if (stored == null || actual == null || draft != stored) {
        Button(onClick = {
            if (actual == null) error = "請輸入零或正數的銀行應繳金額。"
            else {
                dismissInput()
                onSave(draft, stored)
            }
        }, enabled = !busy && periodValid, modifier = Modifier.fillMaxWidth().testTag("bill-save")) { Text("儲存帳單") }
        return
    }
    val candidates = remember(snapshot.transactions, snapshot.planning.cardBills, stored, today) { CardStatements.manualPayments(snapshot, stored, today) }
    val projection = remember(snapshot, stored, today) { CardStatements.projections(snapshot, today).first { it.bill == stored } }
    val suggested = projection.matched.filter { it.date <= today.toString() }
    val scheduled = projection.matched.filter { it.date > today.toString() }
    var selected by rememberSaveable(stored, candidates, suggested) {
        mutableStateOf(suggested.map { it.id })
    }
    if (projection.matched.isNotEmpty()) PlanningCard("bill-match") {
        Text("本期帳單 NT$ ${display(actual.toBigInteger())}")
        if (suggested.isNotEmpty()) Text("可能已繳 NT$ ${display(suggested.sumOf { it.amountMinor.toBigInteger() })}（待核對）", color = Caution)
        if (scheduled.isNotEmpty()) Text("另有預登繳款 NT$ ${display(scheduled.sumOf { it.amountMinor.toBigInteger() })}，入帳後才能核銷。", color = Muted)
        if (selected.toSet() == suggested.mapTo(hashSetOf()) { it.id })
            Text("依目前配對，預計尚需 ${outstanding(projection.remainingMinor.toBigInteger())}")
        else Text("已調整勾選，請核對下方本次扣款。", color = Muted)
        Text("請確認勾選的繳款屬於本期。取消勾選會增加本次登錄金額。", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
    if (candidates.isNotEmpty()) {
        Text("本期已記的繳卡費", style = MaterialTheme.typography.titleMedium)
        for (tx in candidates) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = tx.id in selected, role = Role.Checkbox) {
                selected = if (it) selected + tx.id else selected - tx.id
            }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(tx.id in selected, null)
                val from = snapshot.accounts.firstOrNull { it.id == tx.fromAccountId }?.name.orEmpty()
                Text("${tx.date} · $from · ${tx.title}　${display(tx.amountMinor.toBigInteger())}")
            }
        }
    }
    val review = CardPaymentReview(candidates, selected)
    val remaining = review.remaining(actual)
    val bankBalance = remember(snapshot, today, stored.bankId) { Ledger.balancesAsOf(snapshot, today).getValue(stored.bankId) }
    var confirming by remember(stored) { mutableStateOf<CardPaymentReview?>(null) }
    if (remaining.signum() >= 0) PlanningCard {
        val afterDebit = bankBalance.toBigInteger() - remaining
        Text("$bankName · " + (if (scheduled.isEmpty()) "尚待扣款" else "未核銷（含預登）") + " ${outstanding(remaining)}")
        Text("僅扣本期未繳款，預估餘額 NT$ ${display(afterDebit)}", color = Muted)
        if (remaining.signum() > 0 && afterDebit.signum() < 0) Text("尚差 ${outstanding(afterDebit)}", color = Coral)
        if (onForecast != null && remaining.signum() > 0 && selected.toSet() == suggested.mapTo(hashSetOf()) { it.id }) {
            if (due > today.plusDays(7).toString())
                Text("本期扣款日在預估範圍外。", color = Muted, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { dismissInput(); onForecast() }, enabled = !busy,
                modifier = Modifier.testTag("bill-forecast")) { Text("查看未來 7 天全部收付") }
        }
    } else Text("勾選的繳款超過本期應繳。", color = Coral)
    val allowed = close <= today.toString() && remaining.signum() >= 0 && (remaining.signum() == 0 || due <= today.toString())
    Button({ confirming = review }, enabled = !busy && allowed, modifier = Modifier.fillMaxWidth().testTag("bill-confirm")) {
        Text(if (remaining == BigInteger.ZERO) "確認本期已結清" else "確認銀行已扣款")
    }
    if (!allowed && remaining.signum() > 0) Text("請於銀行實際扣款後確認。", color = Muted, style = MaterialTheme.typography.bodySmall)
    confirming?.let { frozen ->
        val debit = frozen.remaining(actual)
        AlertDialog(onDismissRequest = { confirming = null }, title = { Text("確認本期繳卡費") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (debit.signum() > 0 && frozen.candidates.any { it.date >= stored.closeDate && it.id !in frozen.selectedIds })
                        Text("有可能屬於本期的繳款未勾選，請確認沒有重複扣款。", color = Caution)
                    if (frozen.selectedIds.isNotEmpty()) Text("核銷已記繳款 ${frozen.selectedIds.size} 筆，合計 NT$ ${display(actual.toBigInteger() - debit)}。")
                    Text(if (debit == BigInteger.ZERO) "以本期已核對金額結清。" else "將從 $bankName 登錄 ${outstanding(debit)} 的繳卡費。")
                }
            },
            confirmButton = { TextButton({ confirming = null; onConfirm(stored, frozen) }, enabled = !busy, modifier = Modifier.testTag("bill-confirm-final")) { Text("確認") } },
            dismissButton = { TextButton({ confirming = null }) { Text("取消") } })
    }
}

@Composable
private fun StatementItems(
    included: List<Transaction>, bill: CardBill, busy: Boolean, onItem: ((Transaction, CardBill) -> Unit)?
) {
    val hidden = LocalAmountsHidden.current
    val format = moneyFormatter()
    ExpandableDetails("本期構成 · ${included.size} 筆", "bill-items") {
        val sorted = remember(included) { included.asReversed().sortedByDescending { it.date } }
        var limit by rememberSaveable(bill.cardId, bill.month) { mutableIntStateOf(20) }
        val (charges, refunds) = remember(included) {
            val (returns, purchases) = included.partition { it.type == TransactionType.REFUND }
            purchases.sumOf { it.amountMinor.toBigInteger() } to returns.sumOf { it.amountMinor.toBigInteger() }
        }
        Column(Modifier.fillMaxWidth()) {
            if (!hidden) Text("刷卡 ${money(charges)} · 退款 ${money(refunds)}",
                style = MaterialTheme.typography.bodySmall, color = Muted)
            sorted.take(limit).forEach { tx ->
                val refund = tx.type == TransactionType.REFUND
                TextButton(onClick = { onItem?.invoke(tx, bill) }, enabled = !busy && onItem != null,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("bill-item-${tx.id}")) {
                    Column(Modifier.weight(1f)) {
                        Text(tx.title)
                        val kind = when {
                            refund -> "退款"
                            tx.foreignCard?.confirmed == false -> "外幣待核對"
                            tx.foreignCard != null -> "外幣刷卡"
                            else -> "刷卡"
                        }
                        Text("${tx.date} · $kind", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(format(tx.amountMinor), color = if (refund) Mint else Paper)
                }
            }
            if (limit < sorted.size) TextButton(onClick = { limit += 20 }) { Text("顯示更多明細") }
        }
    }
}

@Composable
private fun StatementEstimate(start: String, close: String, estimate: String, unconfirmed: Int,
    difference: BigInteger?) {
    PlanningCard {
        val end = LocalDate.parse(close).minusDays(1)
        Text("$start 至 $end · 依刷卡日估算", color = Muted)
        Text("帳本估算 NT$ $estimate", style = MaterialTheme.typography.titleMedium)
        if (unconfirmed > 0) Text("含 $unconfirmed 筆尚待核對的外幣台幣估算。", color = Muted, style = MaterialTheme.typography.bodySmall)
        if (difference != null) {
            Text(if (difference == BigInteger.ZERO) "帳本估算與應繳總額相符" else "差額（帳單 − 估算）${if (LocalAmountsHidden.current) "NT$ ••••" else TwdDisplay.difference(difference)}",
                color = if (difference == BigInteger.ZERO) Mint else Coral)
            if (difference != BigInteger.ZERO) Text("可核對跨期請款、退款、國外手續費或漏記款項。", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}
