package com.qbiexyz.mypocketfinance.core

import kotlin.test.Test
import kotlin.test.assertEquals

class VisibleTransactionSearchTest {
    private val lunch = Transaction("l", "2026-10-10", TransactionType.EXPENSE, "午餐店", 8460, "cash", categoryId = "c")
    private val refund = Transaction("r", "2026-10-12", TransactionType.REFUND, "折讓", 2000,
        toAccountId = "cash", categoryId = "c", refundedTransactionId = "l")
    private val split = Transaction("s", "2026-10-13", TransactionType.EXPENSE, "購物", 230000, "cash",
        splits = listOf(TransactionSplit("a", "c", 173650), TransactionSplit("b", "c", 56350)))
    private val snapshot = LedgerSnapshot(transactions = listOf(lunch, refund, split))

    @Test fun roundedAndRawAmountsFindTheSameRowWithoutChangingExactFilters() {
        for (needle in listOf("85", "84.60")) {
            assertEquals(listOf(lunch), LedgerInsights.filter(snapshot, TransactionFilter(query = needle)))
        }
        assertEquals(emptyList(), LedgerInsights.filter(snapshot, TransactionFilter(
            query = "85", amount = TransactionAmount.parse(AmountMode.EQ, "85", ""))))
        assertEquals(listOf(lunch), LedgerInsights.filter(snapshot, TransactionFilter(
            query = "85", amount = TransactionAmount.parse(AmountMode.EQ, "84.60", ""))))
    }

    @Test fun refundMatchesTheOriginalEvenWhenItsOwnNameIsDifferent() {
        val filter = TransactionFilter(query = "午餐店", type = TransactionType.REFUND)
        assertEquals(listOf(refund), LedgerInsights.filter(snapshot, filter))
        assertEquals(emptyList(), LedgerInsights.filter(snapshot.copy(transactions = listOf(refund)), filter))
    }

    @Test fun splitSupportsBothNotationsAndTotalsStillCountTheWholePurchaseOnce() {
        for (needle in listOf("1,737", "1737", "1,736.50", "1736.50")) {
            val filter = TransactionFilter(query = needle)
            val rows = LedgerInsights.filter(snapshot, filter)
            assertEquals(listOf(split), rows)
            assertEquals(230000L, LedgerInsights.totals(snapshot, rows, filter).expenseMinor)
        }
    }
}
