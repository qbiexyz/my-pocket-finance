package com.qbiexyz.mypocketfinance.core

import kotlinx.serialization.Serializable
import java.math.BigInteger
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID

@Serializable data class CardBillingSetup(val cardId: String, val bankId: String, val closeDay: Int, val debitDay: Int, val foreignFeeBps: Int = 150)

@Serializable data class CardBill(
    val cardId: String, val month: String, val bankId: String, val startDate: String, val closeDate: String,
    val dueDate: String, val actualMinor: Long, val confirmed: Boolean = false, val repaymentIds: List<String> = emptyList()
)

data class CardPaymentReview(val candidates: List<Transaction>, val selectedIds: List<String>) {
    fun remaining(actual: Long) = actual.toBigInteger() - candidates.filter { it.id in selectedIds }.sumOf { it.amountMinor.toBigInteger() }
}

/** Suggestions reserve whole transactions for at most one statement, without changing the ledger. */
data class BillProjection(val bill: CardBill, val matched: List<Transaction>, val remainingMinor: Long) {
    val matchedMinor: Long get() = bill.actualMinor - remainingMinor
}

object CardStatements {
    fun template(setup: CardBillingSetup, month: YearMonth): CardBill {
        require(setup.closeDay in 1..31 && setup.debitDay in 1..31) { "每月日期請填 1 至 31。" }
        fun day(m: YearMonth, d: Int) = m.atDay(minOf(d, m.lengthOfMonth()))
        val close = day(month, setup.closeDay)
        val debitMonth = if (day(month, setup.debitDay) > close) month else month.plusMonths(1)
        return CardBill(setup.cardId, month.toString(), setup.bankId,
            day(month.minusMonths(1), setup.closeDay).toString(), close.toString(),
            day(debitMonth, setup.debitDay).toString(), 0)
    }

    internal fun validate(snapshot: LedgerSnapshot): List<String> = buildList {
        val setup = snapshot.planning.cardSetup
        val kinds = snapshot.accounts.associate { it.id to it.kind }
        if (setup != null && (kinds[setup.cardId] != AccountKind.CREDIT || kinds[setup.bankId] != AccountKind.BANK ||
                setup.closeDay !in 1..31 || setup.debitDay !in 1..31 || setup.foreignFeeBps !in 0..1000)) add("信用卡帳單設定的帳戶、日期或外幣手續費率無效。")
        val keys = mutableSetOf<Pair<String, String>>()
        val payments = mutableSetOf<String>()
        for (bill in snapshot.planning.cardBills) {
            if (!keys.add(bill.cardId to bill.month)) add("同一張信用卡每期只能有一份帳單。")
            if (kinds[bill.cardId] != AccountKind.CREDIT || kinds[bill.bankId] != AccountKind.BANK) add("帳單指定的信用卡或銀行無效。")
            if (!Investments.validDate(bill.startDate) || !Investments.validDate(bill.closeDate) || !Investments.validDate(bill.dueDate) ||
                bill.month != bill.closeDate.take(7) || bill.startDate >= bill.closeDate || bill.dueDate < bill.closeDate) add("請核對帳單期間與扣款日。")
            if (bill.actualMinor < 0 || (!bill.confirmed && bill.repaymentIds.isNotEmpty()) ||
                (bill.confirmed && (bill.actualMinor == 0L) != bill.repaymentIds.isEmpty())) add("帳單應繳金額或繳款紀錄無效。")
            if (bill.repaymentIds.any { it.isBlank() || !payments.add(it) }) add("同一筆繳卡費不能重複核銷。")
        }
        for (bills in snapshot.planning.cardBills.groupBy { it.cardId }.values) {
            if (bills.sortedBy { it.startDate }.zipWithNext().any { (a, b) -> a.closeDate > b.startDate }) add("同一張卡的帳單期間不可重疊。")
        }
    }

    private fun checked(s: LedgerSnapshot) = s.also { Ledger.validate(it).firstOrNull()?.let { problem -> throw IllegalArgumentException(problem) } }
    private fun replace(s: LedgerSnapshot, bill: CardBill) = s.currentFormat().copy(planning = s.planning.copy(
        cardBills = s.planning.cardBills.filterNot { it.cardId == bill.cardId && it.month == bill.month } + bill))

    fun saveSetup(s: LedgerSnapshot, setup: CardBillingSetup): LedgerSnapshot {
        require(s.accounts.any { it.id == setup.cardId && !it.archived } && s.accounts.any { it.id == setup.bankId && !it.archived }) { "請選擇使用中的信用卡與扣款銀行。" }
        return checked(s.currentFormat().copy(planning = s.planning.copy(cardSetup = setup)))
    }

    fun saveBill(s: LedgerSnapshot, bill: CardBill, expected: CardBill?): LedgerSnapshot {
        val current = s.planning.cardBills.find { it.cardId == bill.cardId && it.month == bill.month }
        if (bill == current && !bill.confirmed) return s
        require(current == expected) { "帳單已變更，請重新核對。" }
        require(!bill.confirmed && current?.confirmed != true && bill.repaymentIds.isEmpty()) { "已確認的帳單不能覆寫。" }
        require(current != null || s.planning.cardSetup?.cardId == bill.cardId) { "請先設定這張卡的全額扣繳。" }
        return checked(replace(s, bill))
    }

    /** Statement activity excludes repayments. A refund on the same card reduces its statement. */
    fun includes(tx: Transaction, bill: CardBill): Boolean {
        val matches = tx.type == TransactionType.EXPENSE && tx.fromAccountId == bill.cardId ||
            tx.type == TransactionType.REFUND && tx.toAccountId == bill.cardId
        return matches && (tx.foreignCard?.statementMonth?.let { it == bill.month } ?: (tx.date >= bill.startDate && tx.date < bill.closeDate))
    }

    fun estimate(s: LedgerSnapshot, bill: CardBill): BigInteger = s.transactions.fold(BigInteger.ZERO) { sum, tx ->
        if (!includes(tx, bill)) sum
        else if (tx.type == TransactionType.EXPENSE) sum + tx.amountMinor.toBigInteger() else sum - tx.amountMinor.toBigInteger()
    }

    fun manualPayments(s: LedgerSnapshot, bill: CardBill, today: LocalDate): List<Transaction> {
        val used = s.planning.cardBills.flatMapTo(hashSetOf()) { it.repaymentIds }
        val end = minOf(today, LocalDate.parse(bill.dueDate).plusMonths(1)).toString()
        return s.transactions.filter { tx -> tx.type == TransactionType.REPAYMENT && tx.toAccountId == bill.cardId &&
            tx.date in bill.startDate..end && tx.id !in used }.sortedWith(transactionChronology.reversed())
    }

    fun projections(s: LedgerSnapshot, today: LocalDate): List<BillProjection> {
        val bills = s.planning.cardBills
        if (bills.isEmpty()) return emptyList()
        val assigned = bills.flatMapTo(hashSetOf()) { it.repaymentIds }
        val payments = s.transactions.filter { it.type == TransactionType.REPAYMENT && it.id !in assigned }
            .sortedWith(transactionChronology).groupBy { it.toAccountId }
        return bills.filterNot { it.confirmed }.sortedWith(compareBy<CardBill> { it.dueDate }.thenBy { it.month }).map { bill ->
            var remaining = bill.actualMinor
            val matched = mutableListOf<Transaction>()
            val due = LocalDate.parse(bill.dueDate)
            val through = maxOf(due, minOf(today, due.plusMonths(1))).toString()
            val available = payments[bill.cardId].orEmpty().filter { it.id !in assigned && it.date in bill.closeDate..through }
            // A full debit from the configured bank on the due date is stronger than an earlier partial.
            // Otherwise an unrelated partial could leave a fictitious remainder after a complete payment.
            val exactDebit = available.firstOrNull {
                it.date == bill.dueDate && it.fromAccountId == bill.bankId && it.amountMinor == bill.actualMinor
            }
            for (tx in if (exactDebit == null) available else listOf(exactDebit)) {
                if (remaining == 0L) break
                // Never split a payment between statements. The confirmation form can only link whole rows.
                if (tx.amountMinor > remaining || !assigned.add(tx.id)) continue
                matched += tx
                remaining -= tx.amountMinor
            }
            BillProjection(bill, matched, remaining)
        }
    }

    private fun repaymentId(bill: CardBill): String =
        UUID.nameUUIDFromBytes("card-statement:${bill.cardId}:${bill.month}".toByteArray(Charsets.UTF_8)).toString()

    /** One atomic mutation links any manual payments and books only the still-unpaid amount. */
    fun confirm(s: LedgerSnapshot, bill: CardBill, review: CardPaymentReview,
                today: LocalDate = LocalDate.now(ZoneId.of("Asia/Taipei"))): LedgerSnapshot {
        val current = requireNotNull(s.planning.cardBills.find { it.cardId == bill.cardId && it.month == bill.month }) { "請先儲存銀行帳單。" }
        if (current.confirmed) return s
        require(current == bill) { "帳單已變更，請重新核對。" }
        require(bill.closeDate <= today.toString()) { "請等本期結帳後再確認。" }
        val candidates = manualPayments(s, bill, today)
        require(candidates == review.candidates) { "繳款紀錄已變更，請重新核對後再確認。" }
        val manualIds = review.selectedIds
        val chosen = candidates.filter { it.id in manualIds }
        require(chosen.size == manualIds.size && chosen.size == manualIds.distinct().size) { "已選繳款已變更或已用於別期帳單。" }
        val remaining = review.remaining(bill.actualMinor)
        require(remaining.signum() >= 0) { "已選繳款超過本期應繳。" }
        val linked = chosen.map { it.id }.toMutableList()
        var result = s
        if (remaining.signum() > 0) {
            require(bill.dueDate <= today.toString()) { "請等實際扣款後再確認，或修正實際扣款日。" }
            val amount = remaining.toLongExactCompat()
            require(candidates.none { it.id !in manualIds && it.amountMinor == amount && it.fromAccountId == bill.bankId && it.date == bill.dueDate }) {
                "扣款日已有相同繳款，請勾選該筆以免重複記帳。"
            }
            val id = repaymentId(bill)
            require(s.transactions.none { it.id == id } && s.trash.none { it.transaction.id == id }) { "已有此帳單的扣款紀錄，請先核對交易或垃圾桶。" }
            val tx = Transaction(id, bill.dueDate, TransactionType.REPAYMENT, "${bill.month} 信用卡全額扣繳", amount, bill.bankId, bill.cardId)
            result = result.copy(transactions = result.transactions + tx)
            linked += id
        }
        return checked(replace(result, bill.copy(confirmed = true, repaymentIds = linked)))
    }

    fun paymentsIntact(s: LedgerSnapshot, bill: CardBill): Boolean {
        val autoId = repaymentId(bill)
        val linked = s.transactions.filter { it.id in bill.repaymentIds && it.type == TransactionType.REPAYMENT && it.toAccountId == bill.cardId &&
            (it.id != autoId || it.fromAccountId == bill.bankId && it.date == bill.dueDate) }
        return linked.size == bill.repaymentIds.size && linked.sumOf { it.amountMinor.toBigInteger() } == bill.actualMinor.toBigInteger()
    }
}
