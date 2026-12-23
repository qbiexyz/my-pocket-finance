package com.qbiexyz.mypocketfinance.market

import com.qbiexyz.mypocketfinance.core.InvestmentKind
import java.time.LocalDate
import kotlin.test.*

class UsSettlementCalendarTest {
    @Test fun forecastsCashBySideAndLeavesHolidayWindowsForBrokerConfirmation() {
        fun due(date: String, kind: InvestmentKind) = UsSettlementCalendar.estimate(LocalDate.parse(date), kind)?.toString()
        assertEquals("2026-12-02", due("2026-12-01", InvestmentKind.BUY))
        assertEquals("2026-12-03", due("2026-12-01", InvestmentKind.SELL))
        assertEquals("2026-12-07", due("2026-12-04", InvestmentKind.BUY))
        assertEquals("2026-12-08", due("2026-12-04", InvestmentKind.SELL))
        assertNull(due("2026-11-25", InvestmentKind.BUY))
        assertNull(due("2026-11-10", InvestmentKind.BUY))
        assertNull(due("2026-02-13", InvestmentKind.BUY))
        assertNull(due("2030-12-02", InvestmentKind.BUY))
    }
}
