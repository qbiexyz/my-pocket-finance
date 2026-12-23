package com.qbiexyz.mypocketfinance.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SplitTransactionsTest {
    private val categories = listOf(Category("food", "生活", "餐飲"), Category("drink", "生活", "飲料"), Category("bus", "交通", "公車"))
    private val base = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH, 100_000), Account("bank", "銀行", AccountKind.BANK, 100_000), Account("card", "信用卡", AccountKind.CREDIT)),
        categories = categories
    )
    private val tx = Transaction("split", "2026-10-15", TransactionType.EXPENSE, "商場消費", 50_000, "cash",
        createdAt = "2026-10-15T01:00:00Z", updatedAt = "2026-10-15T02:00:00Z",
        splits = listOf(TransactionSplit("meal", "food", 20_000, "便當"), TransactionSplit("coffee", "drink", 10_000, "拿鐵"), TransactionSplit("ride", "bus", 20_000, "回程")))

    @Test fun `cash bank and credit split expense posts parent once and apportions category totals`() {
        listOf("cash", "bank", "card").forEach { account ->
            val snapshot = base.copy(transactions = listOf(tx.copy(fromAccountId = account)))
            assertEquals(emptyList(), Ledger.validate(snapshot))
            assertEquals(50_000L, Ledger.balances(snapshot).getValue(account))
            assertEquals(MonthSummary(0, 50_000, mapOf("food" to 20_000L, "drink" to 10_000L, "bus" to 20_000L)), Ledger.monthSummary(snapshot, "2026-10"))
            assertEquals(TransactionTotals(1, 0, 50_000, 0, 0, -50_000), LedgerInsights.totals(snapshot.transactions))
            assertEquals(50_000L, LedgerInsights.sixMonths(snapshot, "2026-10").last().expenseMinor)
        }
    }

    @Test fun `major and category filters intersect on the same portion and retain original parent`() {
        val snapshot = base.copy(transactions = listOf(tx))
        val cases = listOf(
            TransactionFilter(majorCategories = setOf("生活")) to 30_000L,
            TransactionFilter(categoryIds = setOf("food")) to 20_000L,
            TransactionFilter(majorCategories = setOf("生活"), categoryIds = setOf("drink", "bus")) to 10_000L
        )
        cases.forEach { (filter, expected) ->
            val selected = LedgerInsights.filter(snapshot, filter)
            assertEquals(listOf(tx), selected)
            assertEquals(TransactionTotals(1, 0, expected, 0, 0, -expected), LedgerInsights.totals(snapshot, selected, filter))
        }
        val conflict = TransactionFilter(majorCategories = setOf("生活"), categoryIds = setOf("bus"))
        assertEquals(emptyList(), LedgerInsights.filter(snapshot, conflict))
        assertEquals(0L, SplitTransactions.categoryAmount(tx, categories, conflict.majorCategories, conflict.categoryIds))
        assertEquals(50_000L, SplitTransactions.categoryAmount(tx, categories))
    }

    @Test fun `search finds part titles categories and formatted amount without trimming matching parent`() {
        val snapshot = base.copy(transactions = listOf(tx))
        listOf("拿鐵", "飲料", "生活 · 飲料", "100.00", "公車").forEach { query ->
            val filter = TransactionFilter(month = "2026-10", accountIds = setOf("cash"), query = query)
            val selected = LedgerInsights.filter(snapshot, filter)
            assertEquals(listOf(tx), selected, query)
            assertEquals(50_000L, LedgerInsights.totals(snapshot, selected, filter).expenseMinor)
        }
        val filtered = TransactionFilter(categoryIds = setOf("food"), query = "拿鐵")
        assertEquals(20_000L, LedgerInsights.totals(snapshot, LedgerInsights.filter(snapshot, filtered), filtered).expenseMinor)
        assertEquals(emptyList(), LedgerInsights.filter(snapshot, TransactionFilter(query = "未分類")))
    }

    @Test fun `budget totals use each portion major and overall parent exactly once`() {
        val snapshot = base.copy(transactions = listOf(tx, tx.copy(id = "card", fromAccountId = "card")))
        val overall = MonthlyBudget("all", "2026-10", limitMinor = 200_000)
        assertEquals(BudgetProgress(100_000, 0, 100_000), Planning.budgetProgress(snapshot, overall))
        assertEquals(BudgetProgress(60_000, 0, 140_000), Planning.budgetProgress(snapshot, overall.copy(major = "生活")))
        assertEquals(BudgetProgress(40_000, 0, 160_000), Planning.budgetProgress(snapshot, overall.copy(major = "交通")))
    }

    @Test fun `regular expense gets virtual whole portion and other transaction types get none`() {
        val regular = tx.copy(categoryId = "food", splits = emptyList())
        assertEquals(listOf(TransactionSplit("whole", "food", 50_000, tx.title)), SplitTransactions.portions(regular))
        assertEquals(50_000L, SplitTransactions.categoryAmount(regular, categories, setOf("生活")))
        TransactionType.entries.filterNot { it == TransactionType.EXPENSE || it == TransactionType.REFUND }.forEach { type ->
            assertEquals(emptyList(), SplitTransactions.portions(tx.copy(type = type)))
            assertEquals(0L, SplitTransactions.categoryAmount(tx.copy(type = type), categories))
        }
    }

    @Test fun `invalid split shapes references signs and mixed whole category are rejected`() {
        val invalid = listOf(
            tx.copy(amountMinor = 50_001), tx.copy(categoryId = "food"), tx.copy(splits = tx.splits.take(1)),
            tx.copy(splits = tx.splits.map { it.copy(id = "same") }),
            tx.copy(splits = tx.splits.map { it.copy(id = " ") }),
            tx.copy(splits = tx.splits.map { it.copy(categoryId = "missing") }),
            tx.copy(splits = tx.splits.map { it.copy(amountMinor = 0) }),
            tx.copy(splits = listOf(TransactionSplit("a", "food", -1), TransactionSplit("b", "bus", 50_001))),
            tx.copy(splits = (1..101).map { TransactionSplit("p$it", "food", 1) }, amountMinor = 101),
            tx.copy(type = TransactionType.INCOME, fromAccountId = null, toAccountId = "cash"),
            tx.copy(type = TransactionType.TRANSFER, toAccountId = "bank"),
            tx.copy(type = TransactionType.REPAYMENT, toAccountId = "card")
        )
        invalid.forEach { candidate ->
            val snapshot = base.copy(transactions = listOf(candidate))
            assertTrue(Ledger.validate(snapshot).isNotEmpty(), candidate.toString())
            assertFailsWith<IllegalArgumentException> { Ledger.balances(snapshot) }
        }
        val archived = base.copy(accounts = base.accounts.map { it.copy(archived = true) }, categories = categories.map { it.copy(archived = true) }, transactions = listOf(tx))
        assertEquals(emptyList(), Ledger.validate(archived))
    }

    @Test fun `split exact arithmetic rejects overflow and permits maximum representable total`() {
        val maximum = tx.copy(amountMinor = Long.MAX_VALUE, splits = listOf(TransactionSplit("a", "food", Long.MAX_VALUE - 1), TransactionSplit("b", "bus", 1)))
        val snapshot = base.copy(transactions = listOf(maximum))
        assertEquals(emptyList(), Ledger.validate(snapshot))
        assertEquals(Long.MAX_VALUE, Ledger.monthSummary(snapshot, "2026-10").expenseMinor)
        assertEquals(Long.MAX_VALUE - 1, SplitTransactions.categoryAmount(maximum, categories, categoryIds = setOf("food")))
        val overflow = maximum.copy(splits = listOf(TransactionSplit("a", "food", Long.MAX_VALUE), TransactionSplit("b", "food", 1)))
        assertTrue(Ledger.validate(base.copy(transactions = listOf(overflow))).any { "拆分合計" in it })
        assertFailsWith<IllegalArgumentException> { SplitTransactions.categoryAmount(overflow, categories, categoryIds = setOf("food")) }
        assertFailsWith<IllegalArgumentException> { LedgerInsights.totals(listOf(maximum, maximum.copy(id = "second"))) }
    }

    @Test fun `split edits invalidate reconciliation and readback compares every part`() {
        val snapshot = base.copy(transactions = listOf(tx))
        val changed = snapshot.copy(transactions = listOf(tx.copy(splits = tx.splits.map { if (it.id == "meal") it.copy(title = "晚餐") else it })))
        assertNotEquals(Planning.fingerprint(snapshot, "cash"), Planning.fingerprint(changed, "cash"))
        assertTrue(SnapshotChecks.compare(snapshot, changed).any { "欄位不一致" in it })
    }
}
