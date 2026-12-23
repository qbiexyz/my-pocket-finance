package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UndoSkipTest {
    private val today = LocalDate.of(2026, 10, 15)
    private val rule = RecurringRule("rent", "固定帳單", TransactionType.EXPENSE, 500, "cash", "food", "2026-09-01", RecurrenceFrequency.MONTHLY)
    private val base = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH, 10_000)),
        categories = listOf(Category("food", "生活", "餐飲")), planning = PlanningData(rules = listOf(rule))
    )

    @Test fun `undo past skipped occurrence restores pending only and preserves all financial rows`() {
        val skipped = Planning.skip(Planning.skip(base, rule.id, "2026-09-01", today), rule.id, "2026-10-01", today)
        assertTrue(Planning.pending(skipped, today).isEmpty())
        val undone = Planning.undoSkip(skipped, rule.id, "2026-09-01")
        assertEquals(listOf("2026-09-01"), Planning.pending(undone, today).map { it.dueDate })
        assertEquals(listOf("2026-10-01"), undone.planning.occurrences.map { it.dueDate })
        assertEquals(skipped.transactions, undone.transactions)
        assertEquals(skipped.accounts, undone.accounts)
        assertEquals(skipped.trash, undone.trash)
        assertEquals(Ledger.balances(skipped), Ledger.balances(undone))
        assertFailsWith<IllegalArgumentException> { Planning.undoSkip(undone, rule.id, "2026-09-01") }
        val skippedAgain = Planning.skip(undone, rule.id, "2026-09-01", today)
        assertEquals(skipped.planning.occurrences.toSet(), skippedAgain.planning.occurrences.toSet())
        assertEquals(skipped.transactions, skippedAgain.transactions)
    }

    @Test fun `undo paused rule leaves it paused without posting and pending resumes only after activation`() {
        val skipped = Planning.skip(base, rule.id, "2026-09-01", today)
        val paused = Planning.saveRule(skipped, rule.copy(active = false))
        val undone = Planning.undoSkip(paused, rule.id, "2026-09-01")
        assertFalse(undone.planning.rules.single().active)
        assertTrue(Planning.pending(undone, today).isEmpty())
        assertTrue(undone.transactions.isEmpty())
        assertEquals(Ledger.balances(base), Ledger.balances(undone))
        val active = Planning.saveRule(undone, rule)
        assertEquals(listOf("2026-09-01", "2026-10-01"), Planning.pending(active, today).map { it.dueDate })
    }

    @Test fun `confirmed and missing occurrence cannot be undone`() {
        val confirmed = Planning.confirm(base, rule.id, "2026-09-01", 500, "2026-09-01", today)
        assertFailsWith<IllegalArgumentException> { Planning.undoSkip(confirmed, rule.id, "2026-09-01") }
        assertFailsWith<IllegalArgumentException> { Planning.undoSkip(confirmed, rule.id, "2026-10-01") }
        assertFailsWith<IllegalArgumentException> { Planning.undoSkip(confirmed, "missing", "2026-09-01") }
        assertEquals(1, confirmed.transactions.size)
        assertEquals(OccurrenceStatus.CONFIRMED, confirmed.planning.occurrences.single().status)
    }
}
