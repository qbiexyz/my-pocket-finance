package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RecurringDuplicatesTest {
    private val date = "2026-09-01"
    private val rule = RecurringRule("rent", "房租", TransactionType.EXPENSE, 120_000, "bank",
        "home", date, RecurrenceFrequency.MONTHLY)
    private val manual = Transaction("manual", date, rule.type, " 房租 ", rule.amountMinor, "bank", categoryId = "home")
    private val ledger = LedgerSnapshot(
        accounts = listOf(Account("bank", "銀行", AccountKind.BANK), Account("cash", "現金", AccountKind.CASH)),
        categories = listOf(Category("home", "居住", "租金")),
        transactions = listOf(manual), planning = PlanningData(rules = listOf(rule))
    )

    @Test fun matchingUsesEditedDateAndAmountAndOnlyActiveManualRows() {
        val edited = manual.copy(id = "edited", date = "2026-09-02", amountMinor = 100_000)
        val snapshot = ledger.copy(transactions = listOf(manual, edited, manual.copy(id = "other", fromAccountId = "cash")))
        assertEquals(listOf(manual), RecurringDuplicates.matches(snapshot, rule, date))
        assertTrue(RecurringDuplicates.matches(snapshot, rule, edited.date).isEmpty())
        assertTrue(RecurringDuplicates.matches(snapshot, rule, date, edited.amountMinor).isEmpty())
        assertEquals(listOf(edited), RecurringDuplicates.matches(snapshot, rule, edited.date, edited.amountMinor))
        val deleted = ledger.copy(transactions = emptyList(), trash = listOf(DeletedTransaction(manual, "2026-09-05T00:00:00Z")))
        assertTrue(RecurringDuplicates.matches(deleted, rule, date).isEmpty())
    }

    @Test fun incomeMatchesOnlyDestination() {
        val income = rule.copy(type = TransactionType.INCOME, categoryId = null)
        val deposit = manual.copy(id = "deposit", type = income.type, categoryId = null, fromAccountId = null, toAccountId = "bank")
        val snapshot = ledger.copy(transactions = listOf(manual, deposit, deposit.copy(id = "wrong", toAccountId = "cash")))
        assertEquals(listOf(deposit), RecurringDuplicates.matches(snapshot, income, date))
    }

    @Test fun skippingPreservesManualRowAndExplicitConfirmationAddsExactlyOneOtherRow() {
        val today = LocalDate.parse(date)
        val skipped = Planning.skip(ledger, rule.id, date, today)
        assertEquals(ledger.transactions, skipped.transactions)
        assertEquals(OccurrenceStatus.SKIPPED, skipped.planning.occurrences.single().status)
        val confirmed = Planning.confirm(ledger, rule.id, date, rule.amountMinor, date, today)
        assertEquals(2, confirmed.transactions.size)
        assertEquals(listOf(manual), RecurringDuplicates.matches(confirmed, rule, date))
        assertEquals(listOf(manual), ledger.transactions)
    }
}
