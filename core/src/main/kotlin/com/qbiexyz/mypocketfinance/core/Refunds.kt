package com.qbiexyz.mypocketfinance.core

import java.math.BigInteger
import java.time.LocalDate
import java.util.UUID

/** Refund portions keep the original split IDs so per-item limits survive edits and restores. */
object Refunds {
    fun linked(snapshot: LedgerSnapshot, expenseId: String) = snapshot.transactions.filter { it.refundedTransactionId == expenseId }

    fun remaining(snapshot: LedgerSnapshot, expense: Transaction, excludingId: String? = null): List<TransactionSplit> {
        val refunds = linked(snapshot, expense.id).filterNot { it.id == excludingId }
        return remaining(expense, refunds)
    }

    private fun remaining(expense: Transaction, refunds: List<Transaction>): List<TransactionSplit> {
        val used = mutableMapOf<String, BigInteger>()
        refunds.forEach { refund ->
            SplitTransactions.portions(refund).forEach { part ->
                used[part.id] = (used[part.id] ?: BigInteger.ZERO) + part.amountMinor.toBigInteger()
            }
        }
        return SplitTransactions.portions(expense).map { part ->
            val left = part.amountMinor.toBigInteger() - (used[part.id] ?: BigInteger.ZERO)
            part.copy(amountMinor = left.toLongExactCompat())
        }
    }

    fun draft(snapshot: LedgerSnapshot, expense: Transaction, date: LocalDate): Transaction {
        require(expense.type == TransactionType.EXPENSE) { "僅支出可新增退款" }
        val parts = remaining(snapshot, expense).filter { it.amountMinor > 0 }
        require(parts.isNotEmpty()) { "這筆支出已全額退款" }
        return Transaction(UUID.randomUUID().toString(), date.toString(), TransactionType.REFUND,
            "退款：${expense.title}", parts.fold(0L) { sum, part -> Math.addExact(sum, part.amountMinor) },
            toAccountId = expense.fromAccountId, categoryId = expense.categoryId,
            splits = if (expense.splits.isNotEmpty()) parts else emptyList(), refundedTransactionId = expense.id)
    }

    fun validate(snapshot: LedgerSnapshot): List<String> {
        val errors = mutableListOf<String>()
        val all = snapshot.transactions + snapshot.trash.map { it.transaction }
        val byId = all.associateBy { it.id }
        val activeIds = snapshot.transactions.map { it.id }.toSet()
        val deleted = snapshot.trash.associateBy { it.transaction.id }
        all.forEach { refund ->
            if (refund.type != TransactionType.REFUND) {
                if (refund.refundedTransactionId != null) errors += "僅退款可連結原消費"
                return@forEach
            }
            val expense = byId[refund.refundedTransactionId]
            if (expense == null || expense.type != TransactionType.EXPENSE) {
                errors += "退款 ${refund.id} 找不到原支出"; return@forEach
            }
            if (refund.id in activeIds && expense.id !in activeIds) errors += "退款的原支出已在垃圾桶"
            if (expense.id !in activeIds) {
                val parent = deleted[expense.id]
                val child = deleted[refund.id]
                if (parent?.groupId != expense.id || child?.groupId != expense.id ||
                    child.restoreWithGroup && parent.deletedAt != child.deletedAt ||
                    runCatching { Trash.expiresAt(child) > Trash.expiresAt(parent) }.getOrDefault(true)) errors += "已刪消費與退款必須保留在同一垃圾桶群組"
            }
            if (refund.date < expense.date) errors += "退款日期不可早於原消費"
            val originals = SplitTransactions.portions(expense).associateBy { it.id }
            if (expense.splits.isEmpty() != refund.splits.isEmpty()) errors += "退款分類需對應原消費項目"
            SplitTransactions.portions(refund).forEach { part ->
                val original = originals[part.id]
                if (original == null || original.categoryId != part.categoryId || part.amountMinor > original.amountMinor) errors += "退款項目或金額超出原消費"
            }
        }
        // Index active refunds once. Deleted refunds do not use credit until explicitly restored.
        val activeRefunds = snapshot.transactions.asSequence().filter { it.refundedTransactionId != null }
            .groupBy { it.refundedTransactionId }
        snapshot.transactions.forEach { expense ->
            if (expense.type != TransactionType.EXPENSE) return@forEach
            val refunds = activeRefunds[expense.id] ?: return@forEach
            if (runCatching { remaining(expense, refunds).any { it.amountMinor < 0 } }.getOrDefault(true))
                errors += "累計退款不可超過原消費各項金額"
        }
        snapshot.trash.filter { it.groupId != null }.groupBy { it.groupId }.forEach { (group, entries) ->
            if (entries.none { it.transaction.id == group && it.transaction.type == TransactionType.EXPENSE && it.restoreWithGroup } ||
                entries.any { it.transaction.id != group && it.transaction.refundedTransactionId != group } || entries.filter { it.restoreWithGroup }.map { it.deletedAt }.distinct().size != 1) errors += "垃圾桶退款群組不完整"
        }
        if (snapshot.trash.any { it.groupId == null && !it.restoreWithGroup }) errors += "垃圾桶單筆復原狀態無效"
        return errors
    }
}
