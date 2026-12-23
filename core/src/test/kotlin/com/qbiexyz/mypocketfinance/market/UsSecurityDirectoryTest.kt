package com.qbiexyz.mypocketfinance.market

import com.qbiexyz.mypocketfinance.core.InvestmentEvent
import com.qbiexyz.mypocketfinance.core.InvestmentKind
import com.qbiexyz.mypocketfinance.core.UsTradeDetails
import java.io.IOException
import kotlin.test.*

class UsSecurityDirectoryTest {
    @Test fun fullDirectoryKeepsTheBestFiveByMatchOwnershipAndTickerOrder() {
        val listed = (12_999 downTo 0).associate { i ->
            val symbol = "F" + i.toString().padStart(5, '0')
            symbol to "Index Fund $i"
        }.toMutableMap()
        listed["F"] = "Ford Motor Company"
        listed["ZZZ"] = "F"
        val owned = InvestmentEvent("1", "2026-01-02", InvestmentKind.BUY, "F12999", "My favourite fund", us = UsTradeDetails())
        val directory = UsSecurityDirectory(listed, listOf(owned))
        assertEquals(listOf("F", "ZZZ", "F12999", "F00000", "F00001"), directory.matches("f").map { it.symbol })
        assertEquals(listOf("F12999", "F00000", "F00001", "F00002", "F00003"), directory.matches("fund").map { it.symbol })
        assertEquals("My favourite fund", directory.matches("index fund 12999").single().name)
    }

    @Test fun personalNamesOverrideListedNamesAndRetainPublicSearchTerms() {
        val old = InvestmentEvent("1", "2026-01-01", InvestmentKind.BUY, "NVDA", "舊名稱", us = UsTradeDetails())
        val index = UsSecurityDirectory(mapOf("NVDA" to "NVIDIA Corporation Common Stock", "BRK.B" to "Berkshire Hathaway Class B"),
            listOf(old, old.copy(name = "我的輝達"), old.copy(name = ""), old.copy(name = "異市場", us = null)))
        assertEquals("我的輝達", index.exact(" nvda ")?.name)
        for (input in listOf("輝達", "nvidia", "Corporation Common", "我的輝達")) {
            assertEquals("NVDA", index.matches(input).first().symbol)
        }
        assertEquals("BRK.B", index.matches("berkshire").single().symbol)
        assertEquals("NVDA", UsSecurityDirectory(emptyMap(), emptyList()).matches("輝達").single().symbol)
        assertNull(index.exact("UNKNOWN"))
        assertTrue(index.matches(" ").isEmpty())
    }

    @Test fun onlyCompleteNasdaqListIncludesSearchableNonTestSymbols() {
        val report = "Symbol|Security Name|Test Issue\r\nF|Ford Motor Company|N\r\nBRK.B|Berkshire Class B|N\r\nXYZ|XYZ ETF|N\r\n" +
            "ZTEST|Test stock|Y\r\nNO/PE|Unsupported|N\r\nFile Creation Time: 1201202621:34||\r\n"
        assertEquals(mapOf("F" to "Ford Motor Company", "BRK.B" to "Berkshire Class B", "XYZ" to "XYZ ETF"), UsSecurityDirectory.parse(report))
        assertFailsWith<IOException> { UsSecurityDirectory.parse(report.substringBefore("File Creation Time:")) }
        assertFailsWith<IOException> { UsSecurityDirectory.parse(report.replace("Security Name", "unrelated")) }
    }
}
