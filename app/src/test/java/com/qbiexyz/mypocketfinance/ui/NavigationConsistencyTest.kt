package com.qbiexyz.mypocketfinance.ui

import com.qbiexyz.mypocketfinance.core.MonthRange
import com.qbiexyz.mypocketfinance.core.TransactionType
import java.time.YearMonth
import kotlin.test.*

class NavigationConsistencyTest {
    private val month = YearMonth.of(2026, 12)

    @Test fun onlyPostedDrillsExcludeFutureTransactions() {
        val total = TransactionRoute(0, "$month", start = "$month", end = "$month")
        assertTrue(total.recordedOnly)
        assertTrue(total.copy(origin = 3, totalsType = TransactionType.EXPENSE).recordedOnly)
        assertFalse(total.copy(query = "早餐").recordedOnly)
        assertFalse(total.copy(origin = 2, account = "cash").recordedOnly)
        assertFalse(total.copy(origin = 3).recordedOnly)
        assertEquals("返回對帳", total.copy(origin = 2, resumeReconciliation = true).backLabel)
    }

    @Test fun selectedRangeAndNotificationKeepDistinctDestinations() {
        val range = MonthRange(month.minusMonths(1), month)
        assertEquals(range, ReviewDestination.selected(range).period)
        assertNull(ReviewDestination.selected(null).period)
        assertNull(ReviewDestination(monday = "2026-12-21").period)
        assertNull(ReviewDestination.selected(range).monday)
    }

    @Test fun roundedComparisonKeepsSignAndNeverCallsASmallChangeZero() {
        assertEquals("收入持平", comparisonText(0, true))
        assertEquals("收入增加 不到 1 元", comparisonText(1, true))
        assertEquals("支出減少 不到 1 元", comparisonText(-99, false))
        assertEquals("支出增加 1 元", comparisonText(100, false))
    }
}
