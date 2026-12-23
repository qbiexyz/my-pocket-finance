package com.qbiexyz.mypocketfinance.core

/** Suggestions only: matching never merges, removes or changes a financial row. */
object DuplicateTransactions {
    internal data class Key(val date: String, val type: TransactionType, val amountMinor: Long, val title: String,
                            val fromAccountId: String?, val toAccountId: String?)
    internal fun key(tx: Transaction) = Key(tx.date, tx.type, tx.amountMinor, tx.title.trim(), tx.fromAccountId, tx.toAccountId)

    fun matches(snapshot: LedgerSnapshot, candidate: Transaction): List<Transaction> {
        if (candidate.type !in listOf(TransactionType.INCOME, TransactionType.EXPENSE)) return emptyList()
        val expected = key(candidate)
        return snapshot.transactions.filter {
            it.id != candidate.id && it.date == candidate.date && key(it) == expected
        }.sortedWith(compareByDescending<Transaction> { it.createdAt }.thenBy { it.id })
    }
}
