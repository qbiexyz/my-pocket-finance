package com.qbiexyz.mypocketfinance.market

import java.io.IOException
import java.time.LocalDate
import kotlin.test.*

class TaiwanSettlementCalendarTest {
    private fun estimate(trade: String) =
        TaiwanSettlementCalendar.estimate(LocalDate.parse(trade), TaiwanSettlementCalendar::bundled)?.toString()

    @Test fun countsSettlementDaysAcrossWeekendsHolidaysAndYearBoundaries() {
        assertEquals("2026-11-26", estimate("2026-11-24"))
        assertEquals("2026-12-01", estimate("2026-11-27"))
        assertEquals("2026-12-28", estimate("2026-12-23"))
        assertEquals("2027-01-04", estimate("2026-12-30"))
    }

    @Test fun lunarNewYearSettlementOnlyDatesCountButCannotServeAsTradeDates() {
        assertEquals("2025-01-24", estimate("2025-01-22"))
        assertEquals("2026-02-13", estimate("2026-02-11"))
        assertEquals("2027-02-03", estimate("2027-02-01"))
        assertNull(estimate("2026-02-12"))
        assertNull(estimate("2026-02-18"))
        assertNull(estimate("2026-11-28"))
    }

    @Test fun emergencyClosuresDelaySettlementAndUnknownYearsRemainUnconfirmed() {
        assertEquals("2026-07-13", estimate("2026-07-08"))
        assertEquals("2026-10-27", estimate("2026-10-21"))
        assertNull(estimate("2026-10-23"))
        assertNull(estimate("2027-12-30"))
        assertNull(estimate("2098-11-11"))
    }

    private val annual = """{"stat":"ok","queryYear":2026,"title":"115 年市場開休市日期","total":8,
        "fields":["日期","名稱","說明"],"data":[["2026-01-01","中華民國開國紀念日",""],
        ["2026-01-02","國曆新年開始交易日",""],["2026-02-11","農曆春節前最後交易日",""],
        ["2026-02-12","市場無交易，僅辦理結算交割作業",""],["2026-02-13","市場無交易，僅辦理結算交割作業",""],
        ["2026-02-16","農曆除夕及春節",""],["2026-02-23","農曆春節後開始交易日",""],["2026-10-26","臺灣光復暨金門古寧頭大捷紀念日",""]]}"""
    private val news = """{"stat":"ok","totalCount":3,"fields":["標題","日期"],"data":[
        ["臺灣證券交易所集中交易市場115年10月23日休市一天","115/10/22"],
        ["臺灣證券交易所集中交易市場114年10月21日休市一天","114/10/20"],
        ["因美國市場休市，部分 ETF 實物申購順延","115/10/22"]]}"""

    @Test fun parsesOfficialYearAndEffectiveDateInMarketWideNews() {
        val result = TaiwanSettlementCalendar.parse(2026, annual, news)
        assertEquals(setOf("2026-02-12","2026-02-13"), result.settlementOnly)
        assertTrue("2026-10-23" in result.closed)
        assertFalse("2026-10-22" in result.closed)
        assertTrue(result.closed.none { it.startsWith("2025") })
    }

    @Test fun rejectsWrongYearPartialReportsDuplicateRowsAndUnrecognizedClosureDates() {
        for (bad in listOf(annual.replace("2026,", "2027,"), annual.replace("115 年","116 年"),
            annual.replace("total\":8","total\":9"), annual.replace("2026-02-13","2026-02-12"))) {
            assertFailsWith<IOException> { TaiwanSettlementCalendar.parse(2026, bad, news) }
        }
        for (bad in listOf(news.replace("Count\":3","Count\":5"),
            news.replace("115年10月23日休市一天","臨時休市，恢復日期未定"))) {
            assertFailsWith<IOException> { TaiwanSettlementCalendar.parse(2026, annual, bad) }
        }
    }
}
