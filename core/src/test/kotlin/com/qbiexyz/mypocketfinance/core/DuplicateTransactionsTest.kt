package com.qbiexyz.mypocketfinance.core

import java.time.Instant
import kotlin.test.*

class DuplicateTransactionsTest {
    private val expense = Transaction("expense", "2026-10-30", TransactionType.EXPENSE, "午餐", 12_000, "cash", categoryId = "food")
    private val base = LedgerSnapshot(accounts = listOf(Account("cash", "現金", AccountKind.CASH), Account("bank", "銀行", AccountKind.BANK)), categories = listOf(Category("food", "飲食", "餐飲")), transactions = listOf(expense))

    @Test fun sameDayAccountAmountAndTrimmedNameMatchRegardlessOfNoteAndCategory() {
        val candidate = expense.copy(id = "new", title = " 午餐 ", categoryId = "other", note = "different")
        assertEquals(listOf(expense), DuplicateTransactions.matches(base, candidate))
        for (different in listOf(candidate.copy(date = "2026-10-29"), candidate.copy(fromAccountId = "bank"), candidate.copy(amountMinor = 12_001), candidate.copy(title = "晚餐"))) {
            assertTrue(DuplicateTransactions.matches(base, different).isEmpty())
        }
        assertTrue(DuplicateTransactions.matches(base, expense).isEmpty())
    }
    @Test fun incomeUsesDestinationWhileNonIncomeExpenseAndTrashAreExcluded() {
        val income = expense.copy(id = "income", type = TransactionType.INCOME, fromAccountId = null, toAccountId = "bank", categoryId = null)
        val ledger = base.copy(transactions = listOf(income))
        assertEquals(listOf(income), DuplicateTransactions.matches(ledger, income.copy(id = "new")))
        assertTrue(DuplicateTransactions.matches(ledger, income.copy(id = "new", toAccountId = "cash")).isEmpty())
        for (type in listOf(TransactionType.TRANSFER, TransactionType.REPAYMENT, TransactionType.REFUND)) {
            val row = income.copy(type = type)
            assertTrue(DuplicateTransactions.matches(ledger.copy(transactions = listOf(row)), row.copy(id = "new")).isEmpty())
        }
        val deleted = Trash.delete(base, expense.id, Instant.parse("2026-10-30T00:00:00Z"))
        assertTrue(DuplicateTransactions.matches(deleted, expense.copy(id = "new")).isEmpty())
    }
    @Test fun splitExpenseMatchesWholeTransactionOnceWithoutMatchingIndividualParts() {
        val split = expense.copy(categoryId = null, splits = listOf(TransactionSplit("a", "food", 6_000), TransactionSplit("b", "food", 6_000)))
        val result = DuplicateTransactions.matches(base.copy(transactions = listOf(split)), expense.copy(id = "new"))
        assertEquals(listOf(split), result)
        assertTrue(DuplicateTransactions.matches(base.copy(transactions = listOf(split)), expense.copy(id = "new", amountMinor = 6_000)).isEmpty())
    }
    @Test fun undoPreservesGroupAndPreviouslyDeletedRefundAndRejectsStaleDeletion() {
        val now = Instant.parse("2026-10-30T00:00:00Z")
        val refund = Transaction("refund", expense.date, TransactionType.REFUND, "退款", 2_000, toAccountId = "cash", categoryId = "food", refundedTransactionId = expense.id)
        val original = base.copy(transactions = listOf(expense, refund, refund.copy(id = "prior")))
        val prior = Trash.delete(original, "prior", now.minusSeconds(60))
        val deleted = Trash.delete(prior, expense.id, now)
        val receipt = deleted.trash.single { it.transaction.id == expense.id }
        val restored = Trash.undo(deleted, receipt, now.plusSeconds(1))
        assertEquals(prior.transactions.toSet(), restored.transactions.toSet())
        assertEquals(prior.trash, restored.trash)
        assertEquals(Ledger.balances(prior), Ledger.balances(restored))
        assertFailsWith<IllegalArgumentException> { Trash.undo(restored, receipt, now.plusSeconds(2)) }
        val deletedAgain = Trash.delete(restored, expense.id, now.plusSeconds(3))
        assertFailsWith<IllegalArgumentException> { Trash.undo(deletedAgain, receipt, now.plusSeconds(4)) }
        assertFailsWith<IllegalArgumentException> { Trash.undo(deleted, receipt, now.plusSeconds(30L * 86400)) }
    }
}
