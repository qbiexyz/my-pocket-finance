package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.*

class PlanningProjectionTest {
    private val day = LocalDate.of(2026, 12, 14)
    private val month = YearMonth.from(day)
    private val rule = RecurringRule("rent", "租金", TransactionType.EXPENSE, 2_000, "bank", "rent",
        "2026-12-15", RecurrenceFrequency.MONTHLY)
    private val budget = MonthlyBudget("budget", month.toString(), "住", 10_000)
    private val posted = Transaction("paid", "2026-12-13", TransactionType.EXPENSE, "水電", 1_000, "bank", categoryId = "rent")
    private val scheduled = posted.copy(id = "future", title = rule.title, amountMinor = rule.amountMinor, date = rule.startDate)
    private val ledger = LedgerSnapshot(accounts = listOf(Account("bank", "活存", AccountKind.BANK, 50_000)),
        categories = listOf(Category("rent", "住", "租金")), transactions = listOf(posted, scheduled),
        planning = PlanningData(rules = listOf(rule, rule.copy(id = "second")), budgets = listOf(budget)))

    @Test fun scheduledManualTransactionOffsetsJustOneRuleAndIsNotAlreadySpent() {
        val projection = PlanningProjection(ledger)
        val current = projection.budget(budget, day)
        assertEquals(BudgetProgress(1_000, 2_000, 9_000), current.posted)
        assertEquals(BudgetProgress(3_000, 2_000, 7_000), current.withScheduled)
        assertEquals(2_000.toBigInteger(), current.possibleManualMinor)
        assertEquals(current.withScheduled, projection.budget(budget, day.plusDays(1)).posted)
        val fixed = projection.fixedExpenses(month, day)
        assertEquals(4_000.toBigInteger(), fixed.totalMinor)
        assertEquals(2_000.toBigInteger(), fixed.pendingMinor)
        assertEquals(2_000.toBigInteger(), fixed.possibleManualMinor)
        assertEquals(0.toBigInteger(), fixed.paidMinor)
        assertEquals(4_000.toBigInteger(), projection.fixedExpenses(month.plusMonths(1), day).pendingMinor)
    }

    @Test fun actualConfirmedAmountSurvivesPauseButSkippedAndDeletedPaymentsDoNotCount() {
        val due = rule.copy(startDate = day.toString())
        val original = ledger.copy(transactions = emptyList(), planning = PlanningData(rules = listOf(due)))
        val confirmed = Planning.confirm(original, due.id, due.startDate, 1_835L, due.startDate, day)
        val paused = Planning.saveRule(confirmed, due.copy(active = false))
        assertEquals(1_835.toBigInteger(), PlanningProjection(paused).fixedExpenses(month, day).paidMinor)
        assertEquals(0.toBigInteger(), PlanningProjection(paused).fixedExpenses(month.plusMonths(1), day).totalMinor)
        val removed = Trash.delete(confirmed, confirmed.transactions.single().id)
        assertEquals(0.toBigInteger(), PlanningProjection(removed).fixedExpenses(month, day).totalMinor)
        val skipped = Planning.skip(original, due.id, due.startDate, day)
        assertEquals(0.toBigInteger(), PlanningProjection(skipped).fixedExpenses(month, day).totalMinor)
    }
}
