package com.qbiexyz.mypocketfinance.core

import com.qbiexyz.mypocketfinance.backup.LedgerZip
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.*

class RecurringPaymentsTest {
    private val date = LocalDate.of(2026, 10, 31)
    private val today = date.plusDays(2)
    private val month = YearMonth.from(date)
    private val rule = RecurringRule("rent", "租金", TransactionType.EXPENSE, 80_000L, "bank", "rent",
        date.toString(), RecurrenceFrequency.MONTHLY)
    private val due = DueOccurrence(rule, rule.startDate)
    private val tx = Transaction("manual", "2026-11-01", TransactionType.EXPENSE, "手動租金", 82_000L,
        fromAccountId = "bank", categoryId = "rent", note = "保留手動紀錄", source = mapOf("origin" to "entry"))
    private val budget = MonthlyBudget("budget", month.toString(), "居住", 100_000L)
    private val base = LedgerSnapshot(
        accounts = listOf(Account("bank", "合成銀行", AccountKind.BANK, 100_000L), Account("cash", "合成現金", AccountKind.CASH)),
        categories = listOf(Category("rent", "居住", "租金")), transactions = listOf(tx),
        planning = PlanningData(rules = listOf(rule), budgets = listOf(budget)))
    private val review = RecurringPayments(base, today).candidates(due).single()
    private val linked = Planning.link(base, due, review, today)

    @Test fun nearbyCandidatesAreRankedButNeverLinkedAutomatically() {
        val exact = tx.copy(id = "exact", title = rule.title, amountMinor = rule.amountMinor, date = rule.startDate)
        val early = tx.copy(id = "early", date = date.minusDays(3).toString())
        val future = tx.copy(id = "future", date = date.plusDays(3).toString())
        val income = tx.copy(id = "income", type = TransactionType.INCOME, fromAccountId = null, toAccountId = "bank", categoryId = null)
        val snapshot = base.copy(transactions = listOf(early, future, income, tx, exact,
            tx.copy(id = "old", date = date.minusDays(4).toString()), tx.copy(id = "cash", fromAccountId = "cash")))
        val choices = RecurringPayments(snapshot, today).candidates(due)
        assertEquals(listOf(exact, tx, early), choices.map { it.transaction })
        assertTrue(future in RecurringPayments(snapshot, today.plusDays(1)).candidates(due).map { it.transaction })
        assertTrue(RecurringPayments(snapshot, date.minusDays(1)).candidates(due).isEmpty())
        assertTrue(snapshot.planning.occurrences.isEmpty())
        assertEquals(listOf(due), Planning.pending(snapshot, today))
        listOf(early.copy(date = date.minusDays(4).toString()), future, income, tx.copy(fromAccountId = "cash")).forEach {
            val rejected = base.copy(transactions = listOf(it))
            assertFailsWith<IllegalArgumentException> { Planning.link(rejected, due, RecurringMatch(it, 0), today) }
        }
    }

    @Test fun linkIsMetadataOnlyAndUsesDueMonthForFixedAndPostedMonthForActual() {
        val item = linked.planning.occurrences.single()
        assertEquals(OccurrenceStatus.LINKED, item.status)
        assertEquals(tx.id, item.transactionId)
        assertEquals(base, linked.copy(planning = base.planning))
        assertEquals(Ledger.balancesAsOf(base, today), Ledger.balancesAsOf(linked, today))
        val view = PlanningProjection(linked)
        assertEquals(tx.amountMinor.toBigInteger(), view.fixedExpenses(month, today).paidMinor)
        assertEquals(0.toBigInteger(), view.fixedExpenses(month.plusMonths(1), today).paidMinor)
        assertEquals(BudgetProgress(0, 0, budget.limitMinor), view.budget(budget, today).posted)
        assertEquals(tx.amountMinor, view.budget(budget.copy(month = "2026-11"), today).posted.spentMinor)
        assertEquals(1, CashForecast.days(base, today, days = 0).single().overdue.count)
        val bank = CashForecast.days(linked, today, days = 0).single()
        assertEquals(0, bank.overdue.count)
        assertEquals(18_000.toBigInteger(), bank.knownBalanceMinor)
        assertTrue(Planning.pending(linked, today).isEmpty())
        assertEquals(base, Planning.unlink(linked, item))
        assertFailsWith<IllegalArgumentException> { Planning.unlink(base, item) }
        assertFailsWith<IllegalArgumentException> { Planning.undoSkip(linked, rule.id, rule.startDate) }
        assertFailsWith<IllegalArgumentException> { Planning.confirm(linked, rule.id, rule.startDate, rule.amountMinor, rule.startDate, today) }
    }

    @Test fun staleConfirmationsAndDoubleUseFailClosed() {
        val other = rule.copy(id = "other")
        val shared = Planning.saveRule(linked, other)
        val second = due.copy(rule = other)
        assertTrue(RecurringPayments(shared, today).candidates(second).isEmpty())
        assertFailsWith<IllegalArgumentException> { Planning.link(shared, second, review, today) }
        assertFailsWith<IllegalArgumentException> { Planning.link(linked, due, review, today) }
        assertFailsWith<IllegalArgumentException> { Planning.link(Planning.saveRule(base, rule.copy(amountMinor = 1L)), due, review, today) }
        assertFailsWith<IllegalArgumentException> { Planning.link(base.copy(transactions = listOf(tx.copy(amountMinor = 1L))), due, review, today) }
        assertFailsWith<IllegalArgumentException> { Planning.link(Trash.delete(base, tx.id), due, review, today) }
        val skipped = Planning.skip(shared, other.id, other.startDate, today).planning.occurrences.last()
        val duplicate = linked.planning.occurrences.single().copy(id = skipped.id, ruleId = other.id)
        val invalid = shared.copy(planning = shared.planning.copy(occurrences = shared.planning.occurrences + duplicate))
        assertTrue(Ledger.validate(invalid).any { "同一筆交易" in it })
        assertFailsWith<IllegalArgumentException> { Planning.unlink(linked, skipped) }
        assertFailsWith<IllegalArgumentException> { Planning.unlink(linked, duplicate) }
    }

    @Test fun deletionRestoreAndChangesCannotCauseAutomaticReposting() {
        val occurrence = linked.planning.occurrences.single()
        val removed = Trash.delete(linked, tx.id)
        assertNull(RecurringPayments(removed, today).payment(occurrence))
        assertEquals(0.toBigInteger(), PlanningProjection(removed).fixedExpenses(month, today).paidMinor)
        assertTrue(Planning.pending(removed, today).isEmpty())
        assertEquals(linked, Trash.restore(removed, tx.id))
        val changed = linked.copy(transactions = listOf(tx.copy(amountMinor = 88_000L)))
        assertTrue(RecurringPayments(changed, today).payment(occurrence)!!.differsFrom(occurrence.link!!))
        assertEquals(88_000.toBigInteger(), PlanningProjection(changed).fixedExpenses(month, today).paidMinor)
        val paused = Planning.saveRule(changed, rule.copy(active = false))
        val unlinked = Planning.unlink(paused, occurrence)
        assertFalse(unlinked.planning.rules.single().active)
        assertEquals(changed.transactions, unlinked.transactions)
        assertTrue(Planning.pending(unlinked, today).isEmpty())
        assertEquals(listOf(due), Planning.pending(Planning.saveRule(unlinked, rule), today))
    }

    @Test fun partialAndFullRefundsUseNetPostedValuesWithoutCreatingANewDueItem() {
        val refund = Refunds.draft(base, tx, today)
        val partial = base.copy(transactions = listOf(tx, refund.copy(amountMinor = 2_000L)))
        assertFailsWith<IllegalArgumentException> { Planning.link(partial, due, review, today) }
        val adjusted = RecurringPayments(partial, today).candidates(due).single()
        assertEquals(80_000L, adjusted.netMinor)
        val paid = Planning.link(partial, due, adjusted, today)
        assertEquals(82_000.toBigInteger(), PlanningProjection(paid).fixedExpenses(month, today.minusDays(1)).paidMinor)
        assertEquals(80_000.toBigInteger(), PlanningProjection(paid).fixedExpenses(month, today).paidMinor)
        val refunded = paid.copy(transactions = listOf(tx, refund))
        assertTrue(Planning.pending(refunded, today).isEmpty())
        assertEquals(0.toBigInteger(), PlanningProjection(refunded).fixedExpenses(month, today).paidMinor)
        val unlinked = Planning.unlink(refunded, refunded.planning.occurrences.single())
        assertTrue(RecurringPayments(unlinked, today).candidates(due).isEmpty())
    }

    @Test fun fullyRefundedExactMatchStopsOffsettingOnlyWhenRefundPosts() {
        val exact = tx.copy(date = rule.startDate, title = rule.title, amountMinor = rule.amountMinor)
        val beforeRefund = base.copy(transactions = listOf(exact))
        val refunded = beforeRefund.copy(transactions = listOf(exact, Refunds.draft(beforeRefund, exact, today)))
        val projection = PlanningProjection(refunded)
        assertEquals(rule.amountMinor.toBigInteger(), projection.fixedExpenses(month, date).possibleManualMinor)
        assertEquals(rule.amountMinor.toBigInteger(), projection.fixedExpenses(month, today).pendingMinor)
        assertEquals(rule.amountMinor, projection.budget(budget, today).posted.plannedMinor)
        assertEquals(0, CashForecast.days(refunded, today.minusDays(1), days = 0).single().overdue.count)
        assertEquals(1, CashForecast.days(refunded, today, days = 0).single().overdue.count)
    }

    @Test fun incomeLinksAreNotFixedExpensesAndLegacySkipsAreNotWaivers() {
        val salary = rule.copy(type = TransactionType.INCOME, categoryId = null)
        val deposit = tx.copy(type = TransactionType.INCOME, fromAccountId = null, toAccountId = "bank", categoryId = null)
        val before = Planning.saveRule(base.copy(transactions = listOf(deposit)), salary)
        val installment = due.copy(rule = salary)
        val chosen = RecurringPayments(before, today).candidates(installment).single()
        val paid = Planning.link(before, installment, chosen, today)
        assertEquals(before.transactions, paid.transactions)
        assertEquals(0.toBigInteger(), PlanningProjection(paid).fixedExpenses(month, today).totalMinor)
        val waived = Planning.skip(before, rule.id, due.dueDate, today)
        assertEquals(TransactionType.INCOME, waived.planning.occurrences.single().exemptType)
        val oldSkip = waived.planning.occurrences.single().copy(exemptType = null)
        val legacy = waived.copy(schemaVersion = 10, planning = waived.planning.copy(occurrences = listOf(oldSkip)))
        val upgraded = LedgerZip.decode(LedgerZip.encode(legacy)).currentFormat()
        assertEquals(oldSkip, upgraded.planning.occurrences.single())
        assertEquals(before, Planning.undoSkip(upgraded, salary.id, due.dueDate))
        assertEquals(linked, LedgerZip.decode(LedgerZip.encode(linked)))
        assertTrue(Ledger.validate(linked.copy(schemaVersion = 10)).isNotEmpty())
        assertFailsWith<IllegalArgumentException> { linked.copy(schemaVersion = 10).currentFormat() }
    }
}
