package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import kotlin.test.*

class LedgerDatesTest {
    @Test fun todayYesterdayAndWeekdaysKeepTheCalendarDate() {
        val today = LocalDate.of(2026, 11, 1)
        assertEquals("今天 · 11/1（日）", LedgerDates.transactionLabel("2026-11-01", today))
        assertEquals("昨天 · 10/31（六）", LedgerDates.transactionLabel("2026-10-31", today))
        assertEquals("10/30（五）", LedgerDates.transactionLabel("2026-10-30", today))
        assertEquals("11/2（一）", LedgerDates.transactionLabel("2026-11-02", today))
    }
    @Test fun midnightYearBoundaryAndLeapDayKeepUnambiguousYears() {
        assertEquals("今天 · 12/31（四）", LedgerDates.transactionLabel("2026-12-31", LocalDate.of(2026, 12, 31)))
        assertEquals("昨天 · 2026/12/31（四）", LedgerDates.transactionLabel("2026-12-31", LocalDate.of(2027, 1, 1)))
        assertEquals("昨天 · 2/29（四）", LedgerDates.transactionLabel("2024-02-29", LocalDate.of(2024, 3, 1)))
        assertEquals("2024/2/29（四）", LedgerDates.transactionLabel("2024-02-29", LocalDate.of(2026, 11, 1)))
    }
}
