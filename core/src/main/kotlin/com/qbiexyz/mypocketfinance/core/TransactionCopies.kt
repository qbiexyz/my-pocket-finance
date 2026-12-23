package com.qbiexyz.mypocketfinance.core

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

object TransactionCopies {
    /** A new draft, never a repository write or a link to imported source metadata. */
    fun draft(transaction: Transaction, date: LocalDate = LocalDate.now()): Transaction {
        require(transaction.type != TransactionType.REFUND) { "退款請從原消費建立" }
        require(date.year in 1..9999)
        val now = Instant.now().toString()
        return transaction.copy(id = UUID.randomUUID().toString(), date = date.toString(), createdAt = now, updatedAt = now,
            source = emptyMap(), foreignCard = transaction.foreignCard?.copy(confirmed = false, statementMonth = null),
            splits = transaction.splits.map { it.copy(id = UUID.randomUUID().toString()) })
    }
}
