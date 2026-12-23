package com.qbiexyz.mypocketfinance.core

import com.qbiexyz.mypocketfinance.backup.BackupCrypto
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import java.time.Instant
import java.time.LocalDate
import kotlin.test.*

class RefundsTest {
    private val now = Instant.parse("2026-10-26T00:00:00Z")
    private val expense = Transaction("expense", "2026-09-05", TransactionType.EXPENSE, "消費", 10_000, "card", categoryId = "food")
    private val base = LedgerSnapshot(accounts = listOf(Account("card", "信用卡", AccountKind.CREDIT), Account("cash", "現金", AccountKind.CASH, 50_000)),
        categories = listOf(Category("food", "生活", "餐飲"), Category("ride", "交通", "車資")), transactions = listOf(expense))
    private fun refund(snapshot: LedgerSnapshot = base, original: Transaction = expense) = Refunds.draft(snapshot, original, LocalDate.parse("2026-10-26"))

    @Test fun `card refund lowers debt while cash refund credits different account without income`() {
        val card = refund().copy(id = "refund", amountMinor = 3_000)
        val result = base.copy(transactions = base.transactions + card)
        assertEquals(emptyList(), Ledger.validate(result))
        assertEquals(7_000L, Ledger.balances(result)["card"])
        val cash = result.copy(transactions = listOf(expense, card.copy(toAccountId = "cash")))
        assertEquals(10_000L, Ledger.balances(cash)["card"])
        assertEquals(53_000L, Ledger.balances(cash)["cash"])
        assertEquals(0L, Ledger.monthSummary(cash, "2026-10").incomeMinor)
    }
    @Test fun `cross month refunds reduce current month summary budget comparison trend and category filter`() {
        val result = base.copy(transactions = listOf(expense, refund().copy(amountMinor = 3_000)))
        assertEquals(10_000L, Ledger.monthSummary(result, "2026-09").expenseMinor)
        assertEquals(-3_000L, Ledger.monthSummary(result, "2026-10").expenseMinor)
        assertEquals(3_000L, Ledger.monthSummary(result, "2026-10").refundMinor)
        val budget = MonthlyBudget("budget", "2026-10", "生活", 20_000)
        assertEquals(BudgetProgress(-3_000, 0, 23_000), Planning.budgetProgress(result, budget))
        val filter = TransactionFilter(month = "2026-10", type = TransactionType.EXPENSE, majorCategories = setOf("生活"))
        val rows = LedgerInsights.filter(result, filter)
        assertEquals(1, rows.size)
        assertEquals(-3_000L, LedgerInsights.totals(result, rows, filter).expenseMinor)
        assertEquals(-3_000L, OverviewReports.trend(result, MonthRange(java.time.YearMonth.parse("2026-10"))).single().expenseMinor)
        assertEquals(-3_000L, LedgerInsights.comparison(result, "2026-10", LocalDate.parse("2026-10-26")).current.expenseMinor)
    }
    @Test fun `multiple refunds are capped per original and cannot predate consumption or lose link`() {
        val first = refund().copy(id = "first", amountMinor = 6_000)
        val result = base.copy(transactions = listOf(expense, first))
        assertEquals(4_000L, refund(result).amountMinor)
        for (invalid in listOf(refund().copy(amountMinor = 10_001), first.copy(date = "2026-09-04"), first.copy(refundedTransactionId = "missing"))) {
            assertTrue(Ledger.validate(base.copy(transactions = listOf(expense, invalid))).isNotEmpty())
        }
        assertTrue(Ledger.validate(result.copy(transactions = result.transactions + refund(result).copy(amountMinor = 4_001))).isNotEmpty())
        assertTrue(Ledger.validate(result.copy(transactions = listOf(expense.copy(amountMinor = 5_000), first))).isNotEmpty())
        val full = base.copy(transactions = listOf(expense, refund()))
        assertFailsWith<IllegalArgumentException> { refund(full) }
    }
    @Test fun `split refunds select original items and preserve gross donut totals`() {
        val split = expense.copy(categoryId = null, splits = listOf(TransactionSplit("a", "food", 4_000), TransactionSplit("b", "ride", 6_000)))
        val original = base.copy(transactions = listOf(split))
        val first = refund(original, split).copy(id = "first", amountMinor = 2_000, splits = listOf(TransactionSplit("a", "food", 2_000)))
        val result = original.copy(transactions = listOf(split, first))
        assertEquals(emptyList(), Ledger.validate(result))
        assertEquals(listOf(2_000L, 6_000L), Refunds.remaining(result, split).map { it.amountMinor })
        assertEquals(0L, Planning.budgetProgress(result, MonthlyBudget("ride", "2026-10", "交通", 100)).spentMinor)
        assertEquals(-2_000L, Planning.budgetProgress(result, MonthlyBudget("food", "2026-10", "生活", 100)).spentMinor)
        val summary = Ledger.periodSummary(result, MonthRange(java.time.YearMonth.parse("2026-09"), java.time.YearMonth.parse("2026-10")))
        assertEquals(8_000L, summary.expenseMinor)
        assertEquals(10_000L, OverviewReports.slices(result, summary).sumOf { it.amountMinor })
        val bad = first.copy(splits = listOf(TransactionSplit("b", "food", 2_000)))
        assertTrue(Ledger.validate(original.copy(transactions = listOf(split, bad))).isNotEmpty())
    }
    @Test fun `delete expense groups active and previously deleted refunds and restores from any member`() {
        val first = refund().copy(id = "first", amountMinor = 3_000)
        val second = refund().copy(id = "second", amountMinor = 2_000)
        val result = base.copy(transactions = listOf(expense, first, second))
        val oneDeleted = Trash.delete(result, first.id, now.minusSeconds(60))
        assertEquals(2, oneDeleted.transactions.size)
        val grouped = Trash.delete(oneDeleted, expense.id, now)
        assertTrue(grouped.transactions.isEmpty())
        assertEquals(setOf(expense.id), grouped.trash.map { it.groupId }.toSet())
        assertEquals(emptyList(), Ledger.validate(grouped))
        val restored = Trash.restore(grouped, first.id, now.plusSeconds(1))
        assertEquals(oneDeleted.transactions.toSet(), restored.transactions.toSet())
        assertEquals(Ledger.balances(oneDeleted), Ledger.balances(restored))
        assertEquals(first, restored.trash.single().transaction)
        assertEquals(now.minusSeconds(60).toString(), restored.trash.single().deletedAt)
        val earlierExpiry = Trash.pruneExpired(grouped, now.minusSeconds(60).plusSeconds(30L * 86400))
        assertEquals(2, earlierExpiry.trash.size)
        assertEquals(emptyList(), Ledger.validate(earlierExpiry))
        assertTrue(Trash.pruneExpired(grouped, now.plusSeconds(30L * 86400)).trash.isEmpty())
    }
    @Test fun `restoring standalone refund rechecks limits after newer refund and import rejects dangling active refund`() {
        val first = refund().copy(id = "first", amountMinor = 8_000)
        val deleted = Trash.delete(base.copy(transactions = listOf(expense, first)), first.id, now)
        val updated = deleted.copy(transactions = listOf(expense, refund().copy(id = "new", amountMinor = 5_000)))
        assertEquals(emptyList(), Ledger.validate(updated))
        assertFailsWith<IllegalArgumentException> { Trash.restore(updated, first.id, now.plusSeconds(1)) }
        assertTrue(Ledger.validate(base.copy(transactions = listOf(first))).isNotEmpty())
    }
    @Test fun `new encrypted backup roundtrips refunds groups and schema four upgrades preserve financial rows`() {
        val result = base.copy(transactions = listOf(expense, refund()))
        val deleted = Trash.delete(result, expense.id, now)
        val encrypted = BackupCrypto.encrypt(LedgerJson.format.encodeToString(deleted).toByteArray(), "testpass".toCharArray())
        val restored = LedgerJson.format.decodeFromString<LedgerSnapshot>(BackupCrypto.decrypt(encrypted, "testpass".toCharArray()).decodeToString())
        assertEquals(emptyList(), SnapshotChecks.compare(deleted, restored))
        val old = base.copy(schemaVersion = 4)
        assertEquals(emptyList(), SnapshotChecks.compare(old, old.currentFormat()))
        assertEquals(old.transactions, old.currentFormat().transactions)
        assertTrue(Ledger.validate(result.copy(schemaVersion = 4)).isNotEmpty())
    }
    @Test fun `refund plus income cannot overflow a monthly net even when account balances fit`() {
        val largeExpense = expense.copy(amountMinor = Long.MAX_VALUE)
        val source = base.copy(accounts = base.accounts + Account("bank", "銀行", AccountKind.BANK), transactions = listOf(largeExpense))
        val income = Transaction("income", "2026-10-26", TransactionType.INCOME, "收入", Long.MAX_VALUE, toAccountId = "bank")
        val result = source.copy(transactions = listOf(largeExpense, refund(source, largeExpense), income))
        assertTrue(Ledger.validate(result).any { it.contains("加總超出") })
    }
}
