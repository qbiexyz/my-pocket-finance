package com.qbiexyz.mypocketfinance.core

import java.time.Instant
import java.util.Locale

/** Derived from saved expenses only; drafts, trash and archived categories never become shortcuts. */
object RecentCategories {
    private const val LIMIT = 3
    private fun name(value: String) = value.trim().lowercase(Locale.ROOT)
    private data class Saved(val transaction: Transaction, val instant: Instant)

    /** Keystrokes look up at most three matching and three fallback choices. */
    class Index internal constructor(
        private val recent: List<Category>,
        private val titles: Map<String, List<Category>>,
        val paymentAccounts: List<Account>
    ) {
        fun forTitle(title: String): List<Category> {
            val first = titles[name(title)] ?: return recent
            return (first + recent).distinctBy { it.id }.take(LIMIT)
        }
    }

    fun forEntry(snapshot: LedgerSnapshot, title: String = "") = index(snapshot).forTitle(title)

    fun index(snapshot: LedgerSnapshot): Index {
        val active = snapshot.categories.filterNot { it.archived }.associateBy { it.id }
        val accounts = snapshot.accounts.filterNot { it.archived }.associateBy { it.id }
        val recent = mutableListOf<Category>()
        val payments = mutableListOf<Account>()
        val titles = mutableMapOf<String, MutableList<Category>>()
        fun collect(title: String, category: Category) {
            if (title.isEmpty()) return
            val choices = titles.getOrPut(title) { ArrayList(LIMIT) }
            if (choices.size < LIMIT && category !in choices) choices.add(category)
        }
        // Parse each timestamp once, shared by the account and category shortcuts.
        val expenses = snapshot.transactions.asSequence()
            .filter { it.type == TransactionType.EXPENSE }
            .map { tx ->
                val instant = runCatching { Instant.parse(tx.updatedAt) }.getOrNull()
                    ?: runCatching { Instant.parse(tx.createdAt) }.getOrDefault(Instant.EPOCH)
                Saved(tx, instant)
            }
            .sortedWith(compareByDescending<Saved> { it.instant }
                .thenByDescending { it.transaction.date }.thenBy { it.transaction.id })
        for (row in expenses) {
            val tx = row.transaction
            val payment = tx.fromAccountId?.let(accounts::get)
            if (payments.size < LIMIT && payment != null && payment !in payments) payments.add(payment)
            val parent = name(tx.title)
            fun include(id: String?, partTitle: String = "") {
                val category = id?.let(active::get) ?: return
                if (recent.size < LIMIT && category !in recent) recent.add(category)
                collect(parent, category)
                if (partTitle.isNotBlank()) collect(name(partTitle), category)
            }
            if (tx.splits.isEmpty()) include(tx.categoryId)
            else tx.splits.forEach { include(it.categoryId, it.title) }
        }
        return Index(recent, titles, payments)
    }
}
