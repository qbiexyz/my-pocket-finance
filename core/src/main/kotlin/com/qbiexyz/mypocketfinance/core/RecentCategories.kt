package com.qbiexyz.mypocketfinance.core

import java.time.Instant
import java.util.Locale

/** Derived from saved expenses only; drafts, trash and archived categories never become shortcuts. */
object RecentCategories {
    fun forEntry(snapshot: LedgerSnapshot, title: String = ""): List<Category> {
        val active = snapshot.categories.filterNot { it.archived }.associateBy { it.id }
        fun name(value: String) = value.trim().lowercase(Locale.ROOT)
        val matchingName = name(title)
        fun savedAt(tx: Transaction): Instant = runCatching { Instant.parse(tx.updatedAt) }.getOrNull()
            ?: runCatching { Instant.parse(tx.createdAt) }.getOrDefault(Instant.EPOCH)
        val saved = snapshot.transactions.asSequence().filter { it.type == TransactionType.EXPENSE }
            .sortedWith(compareByDescending<Transaction> { savedAt(it) }.thenByDescending { it.date }.thenBy { it.id })
            .flatMap { tx ->
                if (tx.splits.isEmpty()) listOfNotNull(tx.categoryId?.let { it to (name(tx.title) == matchingName) }).asSequence()
                else tx.splits.asSequence().map { it.categoryId to (name(tx.title) == matchingName || name(it.title) == matchingName) }
            }.toList()
        val sameName = if (matchingName.isEmpty()) emptyList() else saved.filter { it.second }
        return (sameName.asSequence() + saved.asSequence()).map { it.first }
            .distinct().mapNotNull(active::get).take(3).toList()
    }
}
