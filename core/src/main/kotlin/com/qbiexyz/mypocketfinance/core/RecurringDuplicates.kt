package com.qbiexyz.mypocketfinance.core

/** Suggestions only. The user decides whether a matching manual entry covers this installment. */
object RecurringDuplicates {
    fun matches(
        snapshot: LedgerSnapshot,
        rule: RecurringRule,
        date: String,
        amountMinor: Long = rule.amountMinor
    ): List<Transaction> {
        val candidate = Transaction(
            id = "", date = date, type = rule.type, title = rule.title, amountMinor = amountMinor,
            fromAccountId = rule.accountId.takeIf { rule.type == TransactionType.EXPENSE },
            toAccountId = rule.accountId.takeIf { rule.type == TransactionType.INCOME }
        )
        val matches = DuplicateTransactions.matches(snapshot, candidate)
        if (matches.isEmpty()) return emptyList()
        val processed = snapshot.planning.occurrences.mapNotNullTo(hashSetOf()) { it.transactionId }
        return matches.filterNot { it.id in processed }
    }
}
