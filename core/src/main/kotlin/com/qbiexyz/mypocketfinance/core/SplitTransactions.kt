package com.qbiexyz.mypocketfinance.core

import java.math.BigInteger

/** Classification affects portions only; account movement always belongs to the parent. */
object SplitTransactions {
    fun portions(tx: Transaction): List<TransactionSplit> = when {
        tx.type !in listOf(TransactionType.EXPENSE, TransactionType.REFUND) -> emptyList()
        tx.splits.isNotEmpty() -> tx.splits
        tx.categoryId != null -> listOf(TransactionSplit("whole", tx.categoryId, tx.amountMinor, tx.title))
        else -> emptyList()
    }

    fun categoryAmount(
        tx: Transaction, categories: List<Category>, majors: Set<String> = emptySet(), categoryIds: Set<String> = emptySet()
    ): Long {
        if (tx.type !in listOf(TransactionType.EXPENSE, TransactionType.REFUND)) return 0L
        if (majors.isEmpty() && categoryIds.isEmpty()) return tx.amountMinor
        val byId = categories.associateBy { it.id }
        val amount = portions(tx).filter {
            (majors.isEmpty() || byId[it.categoryId]?.major in majors) &&
                (categoryIds.isEmpty() || it.categoryId in categoryIds)
        }.fold(BigInteger.ZERO) { total, part -> total + part.amountMinor.toBigInteger() }
        return try { amount.toLongExactCompat() } catch (error: ArithmeticException) {
            throw IllegalArgumentException("分類加總超出可顯示的金額範圍", error)
        }
    }
}
