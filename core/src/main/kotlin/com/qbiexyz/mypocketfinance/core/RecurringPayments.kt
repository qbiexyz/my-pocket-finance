package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import kotlin.math.abs

/** A review captures exactly what was shown. Recheck it against the live ledger before linking. */
data class RecurringMatch(val transaction: Transaction, val refundedMinor: Long) {
    val netMinor: Long get() = transaction.amountMinor - refundedMinor

    fun differsFrom(link: RecurringLink): Boolean =
        transaction.date != link.date || transaction.amountMinor != link.amountMinor ||
            transaction.type != link.type || transaction.paymentAccount != link.accountId

    internal fun link() = RecurringLink(
        transaction.date, requireNotNull(transaction.paymentAccount), transaction.type, transaction.amountMinor
    )
}

private val Transaction.paymentAccount get() = when (type) {
    TransactionType.EXPENSE -> fromAccountId
    TransactionType.INCOME -> toAccountId
    else -> null
}

/** Indexed per ledger revision. Nearby transactions are suggestions only, never deductions. */
class RecurringPayments(private val snapshot: LedgerSnapshot, today: LocalDate) {
    companion object {
        const val WINDOW_DAYS = 3
    }

    private val through = today.toString()
    private val active by lazy { snapshot.transactions.associateBy { it.id } }
    private val refunds by lazy {
        snapshot.transactions.asSequence()
            .filter { it.refundedTransactionId != null && it.date <= through }
            .groupingBy { requireNotNull(it.refundedTransactionId) }
            .fold(0L) { sum, tx -> Math.addExact(sum, tx.amountMinor) }
    }
    private data class Key(val account: String, val type: TransactionType, val date: String)
    private val available by lazy {
        val used = snapshot.planning.occurrences.mapNotNullTo(hashSetOf()) { it.transactionId }
        snapshot.transactions.asSequence().filter {
            it.date <= through && it.paymentAccount != null && it.id !in used &&
                it.amountMinor > (refunds[it.id] ?: 0L)
        }.groupBy { Key(requireNotNull(it.paymentAccount), it.type, it.date) }
    }

    private fun review(tx: Transaction) = RecurringMatch(tx, refunds[tx.id] ?: 0L)

    fun payment(occurrence: RecurringOccurrence): RecurringMatch? =
        occurrence.transactionId?.let { active[it] }?.let(::review)

    /** Same account and direction, including cross-month payments. The user selects a whole transaction. */
    fun candidates(item: DueOccurrence): List<RecurringMatch> {
        val (rule, dueDate) = item
        if (!rule.active || dueDate > through) return emptyList()
        val due = LocalDate.parse(dueDate)
        return (-WINDOW_DAYS..WINDOW_DAYS).flatMap { offset ->
            val date = due.plusDays(offset.toLong()).toString()
            available[Key(rule.accountId, rule.type, date)].orEmpty()
        }.map(::review).sortedWith(
            compareByDescending<RecurringMatch> { it.transaction.title.trim() == rule.title.trim() }
                .thenBy { abs(it.netMinor - rule.amountMinor) }
                .thenBy { abs(LocalDate.parse(it.transaction.date).toEpochDay() - due.toEpochDay()) }
                .thenBy { it.transaction.id }
        )
    }
}
