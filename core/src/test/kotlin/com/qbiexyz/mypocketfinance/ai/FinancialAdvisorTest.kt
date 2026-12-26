package com.qbiexyz.mypocketfinance.ai

import com.qbiexyz.mypocketfinance.core.*
import java.time.LocalDate
import kotlin.test.*

class FinancialAdvisorTest {
    private val today = LocalDate.of(2026, 11, 25)
    private val meal = Category("meal", "飲食", "午餐")
    private val bus = Category("bus", "交通", "公車")
    private val fixture = LedgerSnapshot(accounts = listOf(Account("bank", "活存", AccountKind.BANK, 100_000),
        Account("cash", "錢包", AccountKind.CASH, 250_000), Account("card", "信用卡", AccountKind.CREDIT, 20_000)),
        categories = listOf(meal, bus))
    private fun expense(id: String, date: String, account: String, amount: Long, category: Category = meal) =
        Transaction(id, date, TransactionType.EXPENSE, "測試項目", amount, fromAccountId = account, categoryId = category.id)

    @Test fun noReserveSurplusWhileUsdSettlementIsUnconfirmed() {
        val us = InvestmentEvent("us", today.toString(), InvestmentKind.BUY, "VOO", shares = 1L, priceMinor = 12_000,
            bankAccountId = "bank", us = UsTradeDetails())
        val pending = FinancialAdvisor.cash(fixture.copy(investments = listOf(us)), today, 0L, 50_000L, null)
        assertEquals(1, pending.unknownSettlements)
        assertEquals(100_000L, pending.projected)
        assertNull(pending.reserveDifference)
    }

    @Test fun cashIncludesOnlyBankMoneyAndNetsScheduledRepaymentAgainstExpectedCardPayment() {
        val ledger = fixture.copy(transactions = listOf(
            expense("past", "2026-11-20", "bank", 1000),
            expense("cash-no-effect", "2026-11-21", "cash", 2000),
            Transaction("repay", "2026-11-26", TransactionType.REPAYMENT, "卡費", 8000, fromAccountId = "bank", toAccountId = "card"),
            Transaction("after", "2026-12-01", TransactionType.INCOME, "下月收入", 500000, toAccountId = "bank")
        ), planning = PlanningData(rules = listOf(
            RecurringRule("income", "薪水", TransactionType.INCOME, 40000, "bank", startDate = "2026-11-28", frequency = RecurrenceFrequency.MONTHLY),
            RecurringRule("bill", "水費", TransactionType.EXPENSE, 4500, "bank", "meal", "2026-11-15", RecurrenceFrequency.MONTHLY),
            RecurringRule("card-bill", "信用卡訂閱", TransactionType.EXPENSE, 900, "card", "meal", "2026-11-02", RecurrenceFrequency.MONTHLY)
        )))
        val result = FinancialAdvisor.cash(ledger, today, 10000, 120000, 12000)
        assertEquals(99000L, result.deposits)
        assertEquals(-8000L, result.bookedChange)
        assertEquals(4000L, result.additionalCardPayments)
        assertEquals(20000L, result.creditOutstanding)
        assertEquals(112500L, result.projected)
        assertEquals(-7500L, result.reserveDifference)
        assertEquals(listOf("bill", "income"), result.recurring.map { it.rule.id })
        assertEquals(listOf("repay"), result.futureTransactions.map { it.id })
        assertEquals(0L, FinancialAdvisor.cash(ledger, today, 0, null, 5000).additionalCardPayments)
        // Missing statement/due date never converts the whole card balance into a known bill.
        assertEquals(0L, FinancialAdvisor.cash(ledger, today, 0, null, null).additionalCardPayments)
    }

    @Test fun confirmedAndSkippedOccurrencesAreNotForecastAgain() {
        val rule = RecurringRule("bill", "月費", TransactionType.EXPENSE, 1000, "bank", "meal", "2026-11-01", RecurrenceFrequency.MONTHLY)
        val ledger = Planning.saveRule(fixture, rule)
        val confirmed = Planning.confirm(ledger, rule.id, rule.startDate, 900L, rule.startDate, today)
        val skipped = Planning.skip(ledger, rule.id, rule.startDate, today)
        assertEquals(99100L, FinancialAdvisor.cash(confirmed, today, 0, null, null).projected)
        assertEquals(100000L, FinancialAdvisor.cash(skipped, today, 0, null, null).projected)
    }

    @Test fun matchesSevenDayForecastForManualEntriesAndUnpaidStatement() {
        val bill = CardBill("card", "2026-11", "bank", "2026-10-20", "2026-11-20", "2026-11-28", 10_000)
        val payment = Transaction("paid", "2026-11-24", TransactionType.REPAYMENT, "卡費", 4000, fromAccountId = "bank", toAccountId = "card")
        val rule = RecurringRule("rent", "測試項目", TransactionType.EXPENSE, 3000, "bank", "meal", "2026-11-26", RecurrenceFrequency.MONTHLY)
        val ledger = fixture.copy(transactions = listOf(payment, expense("manual", rule.startDate, "bank", 3000)),
            planning = PlanningData(rules = listOf(rule), cardBills = listOf(bill)))
        val result = FinancialAdvisor.cash(ledger, today, 0, null, null)
        assertEquals(6000L, result.additionalCardPayments)
        assertTrue(result.recurring.isEmpty())
        assertEquals(87000L, result.projected)
        assertEquals(result.projected.toBigInteger(), CashForecast.days(ledger, today).last().balanceMinor)
    }

    @Test fun bankForecastUsesSettlementDatesWhilePositionsUseTradeDates() {
        val buy = InvestmentEvent("buy", "2026-11-24", InvestmentKind.BUY, "0050", "ETF", shares = 2,
            priceMinor = 1000, feeMinor = 5, bankAccountId = "bank", settlementDate = "2026-11-27")
        val sell = InvestmentEvent("sell", today.toString(), InvestmentKind.SELL, "0050", "ETF", shares = 1,
            priceMinor = 1200, feeMinor = 5, bankAccountId = "bank", settlementDate = "2026-12-01")
        val ledger = fixture.copy(investments = listOf(buy, sell))
        val cash = FinancialAdvisor.cash(ledger, today, 0, null, null)
        assertEquals(100000L, cash.deposits)
        assertEquals(-2005L, cash.bookedChange)
        assertEquals(97995L, cash.projected)
        assertEquals(listOf(buy), cash.futureInvestments)
        assertEquals(1L, FinancialAdvisor.portfolio(ledger, today).positions.single().shares)
    }

    @Test fun weeklyComparesIdenticalWeekdaysAndIncludesNetRefundedSplitPortions() {
        val prior = (1..4).map { n -> expense("old$n", today.minusWeeks(n.toLong()).toString(), "bank", 400) }
        val split = Transaction("split", today.toString(), TransactionType.EXPENSE, "採購", 1000, fromAccountId = "bank",
            splits = listOf(TransactionSplit("p1", meal.id, 900), TransactionSplit("p2", bus.id, 100)))
        val refund = Transaction("r", today.toString(), TransactionType.REFUND, "退貨", 100, toAccountId = "bank",
            refundedTransactionId = split.id, splits = listOf(TransactionSplit("p1", meal.id, 100)))
        val ledger = fixture.copy(transactions = prior + listOf(split, refund, expense("coverage", "2026-10-20", "bank", 10),
            expense("not-comparable", "2026-11-20", "bank", 99999), expense("future", "2026-11-26", "bank", 99999)))
        val week = FinancialAdvisor.week(ledger, today)
        assertTrue(week.baselineAvailable)
        assertEquals("2026-11-23", week.current.start.toString())
        assertEquals(900L, week.current.totals.expenseMinor)
        assertEquals(1600.toBigInteger(), week.previousTotal)
        assertEquals("4", TwdDisplay.average(week.previousTotal, week.history.size))
        assertEquals(MajorChange("飲食", 800, 1600.toBigInteger()), week.largestChange)
        assertEquals(1600.toBigInteger(), week.largestChange?.changeNumerator)
        assertEquals(setOf("split","r"), week.current.transactions.map { it.id }.toSet())
        assertFalse(FinancialAdvisor.week(fixture, today).baselineAvailable)
    }

    @Test fun validateIntentDoesNotAcceptUnsupportedOrNegativeScenarioAmounts() {
        assertFailsWith<IllegalArgumentException> { AdvisorIntent(AdvisorTopic.CASH, "-100").validate() }
        assertFailsWith<IllegalArgumentException> { AdvisorIntent(AdvisorTopic.WEEK, "100").validate() }
        assertFailsWith<IllegalArgumentException> { AdvisorIntent(AdvisorTopic.CLARIFY).validate() }
        assertEquals("0050", AdvisorIntent(AdvisorTopic.POSITION, security = "0050").validate().security)
    }
}
