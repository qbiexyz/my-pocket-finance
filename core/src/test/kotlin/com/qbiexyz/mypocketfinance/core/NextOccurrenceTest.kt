package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import kotlin.test.*

class NextOccurrenceTest {
    private val rule = RecurringRule("rent", "房租", TransactionType.EXPENSE, 1_000, "cash", "a", "2026-01-31", RecurrenceFrequency.MONTHLY)
    private val base = LedgerSnapshot(accounts = listOf(Account("cash", "現金", AccountKind.CASH)), categories = listOf(Category("a", "生活", "房租")), planning = PlanningData(rules = listOf(rule)))
    @Test fun processedMonthsAreSkippedAndShortMonthReturnsToOriginalAnchor() {
        assertEquals("2026-01-31", Planning.nextOccurrences(base)[rule.id])
        val jan = Planning.skip(base, rule.id, "2026-01-31", LocalDate.of(2026, 3, 31))
        assertEquals("2026-02-28", Planning.nextOccurrences(jan)[rule.id])
        val feb = Planning.confirm(jan, rule.id, "2026-02-28", 1_000, "2026-02-28", LocalDate.of(2026, 3, 31))
        assertEquals("2026-03-31", Planning.nextOccurrences(feb)[rule.id])
        val deleted = feb.copy(transactions = emptyList())
        assertEquals("2026-03-31", Planning.nextOccurrences(deleted)[rule.id])
    }
    @Test fun pauseWeeklyLeapYearsAndLastSupportedDateAreHandled() {
        val rules = listOf(rule.copy(active = false), rule.copy(id = "weekly", startDate = "2026-12-28", frequency = RecurrenceFrequency.WEEKLY), rule.copy(id = "leap", startDate = "2024-02-29", frequency = RecurrenceFrequency.YEARLY), rule.copy(id = "last", startDate = "9999-12-31"))
        val snapshot = base.copy(planning = PlanningData(rules = rules))
        val after = listOf("weekly" to "2026-12-28", "leap" to "2024-02-29", "last" to "9999-12-31")
            .fold(snapshot) { state, (id, date) -> Planning.skip(state, id, date, LocalDate.of(9999, 12, 31)) }
        assertEquals(mapOf("weekly" to "2027-01-04", "leap" to "2025-02-28"), Planning.nextOccurrences(after))
    }
    @Test fun nextDatesAreNotTruncatedByPendingListLimit() {
        val snapshot = base.copy(planning = PlanningData(rules = (1..205).map { rule.copy(id = "r$it") }))
        assertEquals(200, Planning.pending(snapshot, LocalDate.of(2026, 1, 31)).size)
        assertEquals(205, Planning.nextOccurrences(snapshot).size)
        assertEquals("2026-01-31", Planning.nextOccurrences(snapshot)["r205"])
    }
}
