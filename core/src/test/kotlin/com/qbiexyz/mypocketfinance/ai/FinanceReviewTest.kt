package com.qbiexyz.mypocketfinance.ai

import com.qbiexyz.mypocketfinance.core.*
import java.time.LocalDate
import kotlin.test.*

class FinanceReviewTest {
    private val sunday = LocalDate.of(2026, 12, 27)
    private val monday = sunday.minusDays(6)
    private val ledger = LedgerSnapshot(
        accounts = listOf(Account("bank", "活存", AccountKind.BANK, 500_000),
            Account("cash", "錢包", AccountKind.CASH), Account("card", "信用卡", AccountKind.CREDIT)),
        categories = listOf(Category("food", "飲食", "午餐"), Category("home", "家用", "水費"))
    )
    private fun expense(id: String, date: LocalDate, amount: Long, category: String = "food") =
        Transaction(id, date.toString(), TransactionType.EXPENSE, id, amount, fromAccountId = "bank", categoryId = category)

    @Test fun selectedPeriodClipsCurrentMonthAndComparesEqualCalendarSpans() {
        val november = java.time.YearMonth.of(2026, 11)
        val period = MonthRange(november, november.plusMonths(1))
        val model = ledger.copy(transactions = listOf(
            expense("sep", LocalDate.of(2026, 9, 13), 1200),
            expense("oct", LocalDate.of(2026, 10, 27), 1000),
            expense("later", LocalDate.of(2026, 10, 28), 3000),
            expense("nov", LocalDate.of(2026, 11, 2), 800),
            expense("dec", sunday, 4000).copy(categoryId = null, splits = listOf(
                TransactionSplit("meal", "food", 2000), TransactionSplit("rent", "home", 2000))),
            Transaction("refund", sunday.toString(), TransactionType.REFUND, "退費", 100,
                toAccountId = "bank", categoryId = "food", refundedTransactionId = "nov"),
            expense("future", sunday.plusDays(1), 50000)))
        val report = assertNotNull(FinanceReview.period(model, period, sunday))
        assertEquals(sunday, report.window.end)
        assertEquals(LocalDate.of(2026, 10, 27), report.previous?.end)
        assertEquals(4700L, report.totals.expenseMinor)
        assertEquals(setOf("dec", "nov", "refund"), report.rows.map { it.id }.toSet())
        assertEquals(setOf("sep", "oct"), report.priorRows.map { it.id }.toSet())
        assertEquals("家用", report.categories.first().major)
        assertEquals(500.toBigInteger(), report.categories.single { it.major == "飲食" }.change)
        val historical = assertNotNull(FinanceReview.period(model, MonthRange(november), sunday))
        assertEquals(november.atEndOfMonth(), historical.window.end)
        assertEquals(800L, historical.totals.expenseMinor)
        assertEquals(november.atDay(1).minusDays(1), historical.previous?.end)
        assertEquals(null, FinanceReview.period(model, MonthRange(november.plusMonths(2)), sunday))
    }

    @Test fun missingPriorActivityAndLowerCalendarBoundDoNotImplyZeroSpending() {
        val january = java.time.YearMonth.of(1, 1)
        val model = ledger.copy(transactions = listOf(expense("first", january.atDay(2), 500)))
        val report = assertNotNull(FinanceReview.period(model, MonthRange(january), sunday))
        assertNull(report.previous)
        assertNull(report.categories.single().change)
        assertEquals(500.toBigInteger(), report.categories.single().amount)
    }

    @Test fun oneTransferPreviewKeepsTwoBankMovementsAndDoesNotMergeSeparateTransfers() {
        val date = sunday.plusDays(1)
        val transfer = Transaction("first", date.toString(), TransactionType.TRANSFER, "調度", 3000,
            fromAccountId = "bank", toAccountId = "second")
        val model = ledger.copy(accounts = ledger.accounts + Account("second", "交割", AccountKind.BANK),
            transactions = listOf(transfer, transfer.copy(id = "another")))
        val days = CashForecast.days(model, sunday)
        val preview = FinanceReview.preview(model, days)
        assertEquals(2, preview.size)
        assertTrue(preview.all { it.isTransfer && it.amountMinor == 3000L && it.label == "活存 → 交割" })
        assertEquals(494000.toBigInteger(), days.single { it.date == date && it.accountId == "bank" }.knownBalanceMinor)
        assertEquals(6000.toBigInteger(), days.single { it.date == date && it.accountId == "second" }.knownBalanceMinor)
        val oneSide = model.copy(transactions = listOf(transfer.copy(toAccountId = "cash")))
        val row = FinanceReview.preview(oneSide, CashForecast.days(oneSide, sunday)).single()
        assertFalse(row.isTransfer)
        assertEquals(-3000L, row.amountMinor)
        val reversed = model.copy(accounts = model.accounts.reversed())
        assertEquals(preview, FinanceReview.preview(reversed, CashForecast.days(reversed, sunday)))
    }

    @Test fun overdueSalaryDoesNotRaiseTheBaselineOrReserveAndOnlyCountsOnceAfterPosting() {
        val salary = RecurringRule("salary", "薪資", TransactionType.INCOME, 40000, "bank",
            startDate = sunday.minusDays(1).toString(), frequency = RecurrenceFrequency.MONTHLY)
        val todayPay = salary.copy(id = "bonus", title = "獎金", amountMinor = 10000, startDate = sunday.toString())
        val model = ledger.copy(planning = PlanningData(rules = listOf(salary, todayPay)))
        fun project(s: LedgerSnapshot) = FinancialAdvisor.cash(s, sunday, 0, 520000, null)
        val initial = project(model)
        assertEquals(510000L, initial.projected)
        assertEquals(-10000L, initial.reserveDifference)
        assertEquals(550000.toBigInteger(), initial.projectedIfPaid)
        assertEquals(listOf("salary"), initial.overdueIncome.map { it.rule.id })
        val posted = project(model.copy(transactions = listOf(Transaction("posted", salary.startDate,
            TransactionType.INCOME, salary.title, salary.amountMinor, toAccountId = "bank"))))
        assertEquals(550000L, posted.projected)
        assertTrue(posted.overdueIncome.isEmpty())
    }

    @Test fun dailyAndWeeklyReportsUseNetExpensesButRankOriginalPurchasesOnly() {
        val rows = listOf(expense("a", sunday, 1300), expense("b", sunday, 500), expense("c", monday, 700),
            expense("d", monday, 1200), expense("future", sunday.plusDays(1), 50_000),
            Transaction("refund", sunday.toString(), TransactionType.REFUND, "退款", 1100,
                toAccountId = "bank", categoryId = "food", refundedTransactionId = "a"),
            Transaction("paid", sunday.toString(), TransactionType.REPAYMENT, "卡費", 20_000, fromAccountId = "bank", toAccountId = "card"),
            Transaction("income", sunday.toString(), TransactionType.INCOME, "收入", 4000, toAccountId = "bank"),
            Transaction("transfer", sunday.toString(), TransactionType.TRANSFER, "轉帳", 3000, fromAccountId = "bank", toAccountId = "cash"))
        val snapshot = ledger.copy(transactions = rows)
        val day = FinancialAdvisor.day(snapshot, sunday)
        assertEquals(6, day.recordCount)
        assertEquals("a", day.largestExpense?.id)
        assertEquals(700L, day.totals.expenseMinor)
        assertEquals(3300L, day.totals.netMinor)
        val week = FinancialAdvisor.week(snapshot, sunday)
        assertEquals(2600L, week.current.totals.expenseMinor)
        assertEquals(listOf("a", "d", "c"), week.topExpenses.map { it.id })
        assertEquals(6, week.current.transactions.size)
    }

    @Test fun pinnedMondayRereadsSundayCorrectionsAndNeverBorrowsNextWeeksRows() {
        val snapshot = ledger.copy(transactions = listOf(expense("a", monday, 100), expense("b", sunday, 200),
            expense("c", sunday.plusDays(1), 450)))
        assertEquals(100L, FinancialAdvisor.week(snapshot, sunday.minusDays(1), monday).current.totals.expenseMinor)
        assertEquals(300L, FinancialAdvisor.week(snapshot, sunday, monday).current.totals.expenseMinor)
        val edited = snapshot.copy(transactions = snapshot.transactions + expense("late", sunday, 400))
        val pinned = FinancialAdvisor.week(edited, sunday.plusDays(9), monday)
        assertEquals(monday, pinned.current.start)
        assertEquals(sunday, pinned.current.end)
        assertEquals(700L, pinned.current.totals.expenseMinor)
        assertEquals(450L, FinancialAdvisor.week(edited, sunday.plusDays(1)).current.totals.expenseMinor)
        assertFailsWith<IllegalArgumentException> { FinancialAdvisor.week(snapshot, sunday, sunday) }
        assertFailsWith<IllegalArgumentException> { FinancialAdvisor.week(snapshot, sunday, monday.plusWeeks(1)) }
    }

    @Test fun sparseHistoryDoesNotTurnAMissingWeekOrJustATransferIntoSavings() {
        val previous = (2L..4L).map { expense("wk$it", monday.minusWeeks(it), 1500) }
        val rows = previous + expense("this", monday, 1000) +
            Transaction("transfer", monday.minusWeeks(1).toString(), TransactionType.TRANSFER, "轉帳",
                3000, fromAccountId = "bank", toAccountId = "cash")
        val week = FinancialAdvisor.week(ledger.copy(transactions = rows), sunday)
        assertFalse(week.baselineAvailable)
        assertNull(week.largestIncrease)
        assertNull(week.largestDecrease)
    }

    @Test fun comparesBothDirectionsUsingExactFourWeekAverageBeforeRounding() {
        val past = (1L..4L).map { expense("wk$it", monday.minusWeeks(it), if (it <= 2) 1050 else 1049) }
        val week = FinancialAdvisor.week(ledger.copy(transactions = past + expense("rent", monday, 2000, "home")), monday)
        assertTrue(week.baselineAvailable)
        assertEquals("家用", week.largestIncrease?.major)
        assertEquals("飲食", week.largestDecrease?.major)
        assertEquals(4198.toBigInteger(), week.previousTotal)
        assertEquals(3802.toBigInteger(), week.changeNumerator)
        assertEquals("10", TwdDisplay.average(week.previousTotal, 4))
    }

    @Test fun largeRefundCanExceedLongWhenComparedWithFourWeeksOfSpending() {
        val previous = (1L..4L).map { expense("wk$it", monday.minusWeeks(it), Long.MAX_VALUE) }
        val refund = Transaction("refund", monday.toString(), TransactionType.REFUND, "退款", Long.MAX_VALUE,
            toAccountId = "bank", categoryId = "food", refundedTransactionId = "wk1")
        val week = FinancialAdvisor.week(ledger.copy(transactions = previous + refund), monday)
        val delta = Long.MAX_VALUE.toBigInteger() * (-8).toBigInteger()
        assertEquals(delta, week.changeNumerator)
        assertEquals(delta, week.largestDecrease?.changeNumerator)
    }

    @Test fun monthlyFocusRetainsTheOneOffCategoryAndUsesSameElapsedDaysForOtherExpenses() {
        val previous = (1L..3L).flatMap { n ->
            listOf(expense("a$n", sunday.minusMonths(n).withDayOfMonth(1), 300, "home"),
                expense("b$n", sunday.minusMonths(n), 600), expense("later$n", sunday.minusMonths(n).plusDays(1), 1200))
        }
        val split = Transaction("split", sunday.toString(), TransactionType.EXPENSE, "採買", 6000, fromAccountId = "bank",
            splits = listOf(TransactionSplit("h", "home", 5500), TransactionSplit("f", "food", 500)))
        val current = listOf(split, expense("future", sunday.plusDays(1), 15000))
        assertNull(FinanceReview.month(ledger, sunday))
        assertNull(FinanceReview.month(ledger.copy(transactions = current), sunday)?.priorOtherTotal)
        val month = assertNotNull(FinanceReview.month(ledger.copy(transactions = previous + current), sunday))
        assertEquals("家用", month.category)
        assertEquals(5500L, month.amount)
        assertEquals(6000L, month.total)
        assertEquals(900.toBigInteger(), month.priorCategoryTotal)
        assertEquals(1800.toBigInteger(), month.priorOtherTotal)
    }

    @Test fun investmentWeekSeparatesTradeDatesFromCashAndExcludesOldRealizedGains() {
        val snapshot = ledger.copy(investments = listOf(
            InvestmentEvent("buy", "2026-12-10", InvestmentKind.BUY, "0050", shares = 3, priceMinor = 1000, bankAccountId = "bank"),
            InvestmentEvent("old", "2026-12-18", InvestmentKind.SELL, "0050", shares = 1, priceMinor = 1100,
                bankAccountId = "bank", settlementDate = "2026-12-22"),
            InvestmentEvent("div", "2026-12-23", InvestmentKind.DIVIDEND, "0050", amountMinor = 60, bankAccountId = "bank"),
            InvestmentEvent("new", "2026-12-24", InvestmentKind.SELL, "0050", shares = 2, priceMinor = 1200,
                feeMinor = 20, bankAccountId = "bank", settlementDate = "2026-12-28"),
            InvestmentEvent("pending", "2026-12-24", InvestmentKind.BUY, "VOO", shares = 1, priceMinor = 60000,
                bankAccountId = "bank", us = UsTradeDetails())))
        val week = assertNotNull(FinanceReview.investments(snapshot, monday, sunday))
        assertEquals(1, week.buys)
        assertEquals(1, week.sells)
        assertEquals(380.toBigInteger(), week.realized)
        assertEquals(60.toBigInteger(), week.dividends)
        assertEquals(1100.toBigInteger(), week.settlements)
        assertEquals(1, week.unknownSettlements)
        assertEquals(setOf("old", "div", "new", "pending"), week.events.map { it.id }.toSet())
        val next = assertNotNull(FinanceReview.investments(snapshot, monday.plusWeeks(1), sunday.plusWeeks(1)))
        assertEquals(0, next.sells)
        assertEquals(2380.toBigInteger(), next.settlements)
        assertNull(FinanceReview.investments(snapshot, monday.plusWeeks(2), sunday.plusWeeks(2)))
    }

    @Test fun unknownCostNeverAppearsAsZeroRealizedGain() {
        val buy = InvestmentEvent("buy", "2026-12-18", InvestmentKind.BUY, "VOO", shares = 1, priceMinor = 50000,
            bankAccountId = "bank", us = UsTradeDetails())
        val sale = buy.copy(id = "sale", date = monday.toString(), kind = InvestmentKind.SELL, priceMinor = 55000,
            settlementDate = monday.plusDays(1).toString(), us = UsTradeDetails(settledTwdMinor = 1_700_000))
        val week = assertNotNull(FinanceReview.investments(ledger.copy(investments = listOf(buy, sale)), monday, sunday))
        assertNull(week.realized)
        assertEquals(1_700_000.toBigInteger(), week.settlements)
    }
}
