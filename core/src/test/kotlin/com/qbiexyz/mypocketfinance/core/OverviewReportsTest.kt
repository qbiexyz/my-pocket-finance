package com.qbiexyz.mypocketfinance.core

import java.time.YearMonth
import kotlin.test.*

class OverviewReportsTest {
    private val january = YearMonth.of(2026, 1)
    private val period = MonthRange(january, january.plusMonths(1))
    private val snapshot = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH), Account("bank", "銀行", AccountKind.BANK), Account("card", "信用卡", AccountKind.CREDIT)),
        categories = listOf(Category("meal", "飲食", "餐飲"), Category("drink", "飲食", "飲料"), Category("ride", "交通", "車資")),
        transactions = listOf(
            Transaction("before", "2025-12-31", TransactionType.EXPENSE, "區間外", 100, "cash", categoryId = "meal"),
            Transaction("income", "2026-01-01", TransactionType.INCOME, "收入", 100_000, toAccountId = "bank"),
            Transaction("split", "2026-01-31", TransactionType.EXPENSE, "拆分刷卡", 30_000, "card", splits = listOf(TransactionSplit("a", "meal", 20_000), TransactionSplit("b", "ride", 10_000))),
            Transaction("drink", "2026-02-28", TransactionType.EXPENSE, "飲料", 5_000, "cash", categoryId = "drink"),
            Transaction("transfer", "2026-02-01", TransactionType.TRANSFER, "轉帳", 3_000, "bank", "cash"),
            Transaction("repay", "2026-02-01", TransactionType.REPAYMENT, "繳卡費", 10_000, "bank", "card"),
            Transaction("after", "2026-03-01", TransactionType.EXPENSE, "區間外", 1_000, "cash", categoryId = "meal")
        )
    )

    @Test fun refundPortionsStayWithTheRightCategoryAndPostingMonth() {
        val refund = Transaction("return", "2026-02-01", TransactionType.REFUND, "部分退款", 7_000,
            toAccountId = "card", refundedTransactionId = "split", splits = listOf(TransactionSplit("a", "meal", 5_000), TransactionSplit("b", "ride", 2_000)))
        val data = snapshot.copy(transactions = snapshot.transactions + refund + refund.copy(id = "later", date = "2026-03-01"))
        assertEquals(mapOf("meal" to 5_000L, "ride" to 2_000L), OverviewReports.refundsByCategory(data, period))
        assertTrue(OverviewReports.refundsByCategory(data, MonthRange(january)).isEmpty())
    }

    @Test fun switchingPeriodsReusesTheLedgerAndExcludesFuturePostings() {
        val index = OverviewIndex(snapshot, january.atEndOfMonth())
        assertEquals(30_000L, index.summary(period).expenseMinor)
        assertEquals(0L, index.summary(MonthRange(january.plusMonths(1))).expenseMinor)
        assertEquals(OverviewReports.summary(snapshot, period), index.summary(period, includeFuture = true))
    }

    @Test fun inclusiveWholeMonthsKeepSplitPortionsAndExcludeTransfersRepaymentsAndTrash() {
        val withTrash = snapshot.copy(trash = listOf(DeletedTransaction(snapshot.transactions.last().copy(id = "trash", date = "2026-02-01"), "2026-03-02T00:00:00Z")))
        val summary = OverviewReports.summary(withTrash, period)
        assertEquals(100_000L, summary.incomeMinor)
        assertEquals(35_000L, summary.expenseMinor)
        assertEquals(mapOf("meal" to 20_000L, "ride" to 10_000L, "drink" to 5_000L), summary.categoryTotals)
        assertEquals(listOf(ExpenseSlice("飲食", "飲食", 25_000), ExpenseSlice("交通", "交通", 10_000)), OverviewReports.slices(withTrash, summary))
        assertEquals(listOf(ExpenseSlice("meal", "餐飲", 20_000), ExpenseSlice("drink", "飲料", 5_000)), OverviewReports.slices(withTrash, summary, "飲食"))
        assertEquals(summary.expenseMinor, OverviewReports.slices(withTrash, summary).sumOf { it.amountMinor })
    }

    @Test fun drilldownRowsAndTotalsAgreeWithTheChartEvenForOnePartOfASplit() {
        val filter = TransactionFilter(type = TransactionType.EXPENSE, majorCategories = setOf("飲食"), categoryIds = setOf("meal"), period = period)
        val rows = LedgerInsights.filter(snapshot, filter)
        assertEquals(listOf("split"), rows.map { it.id })
        assertEquals(20_000L, LedgerInsights.totals(snapshot, rows, filter).expenseMinor)
    }

    @Test fun crossYearAndLeapDayAreIncludedAndInvalidRangesRejected() {
        val cross = MonthRange(YearMonth.of(2023, 12), YearMonth.of(2024, 2))
        assertTrue(cross.contains("2024-02-29")); assertTrue(cross.contains("2023-12-01"))
        assertFalse(cross.contains("2023-11-30")); assertFalse(cross.contains("2024-03-01"))
        assertFailsWith<IllegalArgumentException> { MonthRange(january.plusMonths(1), january) }
        assertFailsWith<IllegalArgumentException> { MonthRange(YearMonth.of(0, 12)) }
        assertFailsWith<IllegalArgumentException> { MonthRange(YearMonth.of(10000, 1)) }
    }

    @Test fun singleMonthHasExactlyTheExistingSummaryAndDoesNotModifyRecords() {
        assertEquals(Ledger.monthSummary(snapshot, "2026-01"), OverviewReports.summary(snapshot, MonthRange(january)))
        assertEquals(7, snapshot.transactions.size)
        assertEquals(emptyList(), Ledger.validate(snapshot))
    }

    @Test fun trendWindowsAlwaysEndAtCurrentMonthIncludingEmptyCurrentMonths() {
        val current = YearMonth.of(2026, 10)
        val six = TrendWindow.SIX_MONTHS.period(current, period)
        assertEquals(MonthRange(YearMonth.of(2026, 5), current), six)
        val trend = OverviewReports.trend(snapshot, six)
        assertEquals(6, trend.size); assertEquals("2026-10", trend.last().month)
        assertTrue(trend.all { it.incomeMinor == 0L && it.expenseMinor == 0L })
        assertEquals(MonthRange(YearMonth.of(2025, 11), current), TrendWindow.YEAR.period(current, period))
        assertEquals(MonthRange(january, current), TrendWindow.THIS_YEAR.period(current, period))
        assertEquals(period, TrendWindow.CUSTOM.period(current, period))
    }

    @Test fun trendIsChronologicalAndAllItsMonthlyTotalsMatchTheSelectedRange() {
        val trend = OverviewReports.trend(snapshot, MonthRange(january, january.plusMonths(3)))
        assertEquals(listOf("2026-01", "2026-02", "2026-03", "2026-04"), trend.map { it.month })
        assertEquals(MonthlyCashFlow("2026-02", 0, 5_000, -5_000), trend[1])
        assertEquals(MonthlyCashFlow("2026-04", 0, 0, 0), trend.last())
        val summary = OverviewReports.summary(snapshot, period)
        assertEquals(summary.expenseMinor, trend.take(2).sumOf { it.expenseMinor })
        assertEquals(summary.incomeMinor, trend.take(2).sumOf { it.incomeMinor })
    }

    @Test fun earliestAndLatestSupportedMonthsDoNotOverflowCalendar() {
        val first = YearMonth.of(1, 1); val last = YearMonth.of(9999, 12)
        assertEquals(MonthRange(first), TrendWindow.YEAR.period(first, period))
        assertEquals("9999-12", OverviewReports.trend(LedgerSnapshot(), MonthRange(last)).single().month)
    }

    @Test fun multiMonthOverflowFailsRatherThanWrappingMoney() {
        val large = LedgerSnapshot(accounts = listOf(Account("a", "A", AccountKind.BANK), Account("b", "B", AccountKind.BANK)), transactions = listOf(
            Transaction("a", "2026-01-01", TransactionType.INCOME, "A", Long.MAX_VALUE, toAccountId = "a"),
            Transaction("b", "2026-02-01", TransactionType.INCOME, "B", 1, toAccountId = "b")
        ))
        assertEquals(emptyList(), Ledger.validate(large))
        assertFailsWith<ArithmeticException> { OverviewReports.summary(large, period) }
    }

    @Test fun largeInternalTransfersCannotOverflowAZeroIncomeExpenseTrend() {
        val internal = LedgerSnapshot(accounts = listOf(Account("a", "A", AccountKind.BANK, Long.MAX_VALUE), Account("b", "B", AccountKind.BANK)), transactions = listOf(
            Transaction("out", "2026-01-01", TransactionType.TRANSFER, "轉出", Long.MAX_VALUE, "a", "b"),
            Transaction("back", "2026-01-02", TransactionType.TRANSFER, "轉回", Long.MAX_VALUE, "b", "a")
        ))
        assertEquals(emptyList(), Ledger.validate(internal))
        assertEquals(listOf(MonthlyCashFlow("2026-01", 0, 0, 0)), OverviewReports.trend(internal, MonthRange(january)))
    }
}
