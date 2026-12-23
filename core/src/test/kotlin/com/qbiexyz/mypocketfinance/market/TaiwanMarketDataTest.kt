package com.qbiexyz.mypocketfinance.market

import com.qbiexyz.mypocketfinance.core.CloseMarket
import java.io.IOException
import java.time.LocalDate
import kotlin.test.*

class TaiwanMarketDataTest {
    private val day = LocalDate.parse("2026-11-24")
    // Minimal projections of the official whole-market reports for 115/11/24.
    private val twse = """{"stat":"OK","date":"20261124","tables":[{"title":"價格指數","fields":["收盤指數"]},
        {"title":"115年11月24日 每日收盤行情(全部(不含權證、牛熊證、可展延牛熊證))",
         "fields":["證券代號","收盤價","證券名稱"],"data":[["0050","95.70","元大台灣50"],
          ["009826","9.69","貝萊德世界股票"],["3333","--","暫無收盤價"]]},{}]}"""
    private val tpex = """{"stat":"ok","date":"20261124","tables":[{"title":"上櫃股票每日收盤行情(不含定價)",
        "date":"115/11/24","fields":["代號","名稱","收盤 "],"totalCount":3,
        "data":[["00411A","主動統一前沿科技","8.40"],["6488","環球晶","506.00"],["2222","暫無收盤價","----"]]}]}"""
    private fun data(read: (String) -> String) = TaiwanMarketData(read, TaiwanMarketData.NameDirectory())

    @Test fun listedAndOtcHistoryUseActualDatesAndIntegerMinorUnits() {
        val calls = mutableListOf<String>()
        val api = data { url -> calls += url; if ("www.twse.com.tw" in url) twse else tpex }
        assertEquals(listOf(TaiwanClose("0050","元大台灣50",day,9570,CloseMarket.TWSE),
            TaiwanClose("009826","貝萊德世界股票",day,969,CloseMarket.TWSE)), api.daily(day, CloseMarket.TWSE))
        assertEquals(listOf(TaiwanClose("00411A","主動統一前沿科技",day,840,CloseMarket.TPEX),
            TaiwanClose("6488","環球晶",day,50600,CloseMarket.TPEX)), api.daily(day, CloseMarket.TPEX))
        assertTrue("date=20261124" in calls[0] && "date=2026%2F11%2F24" in calls[1])
        assertTrue(calls.none { "0050" in it || "6488" in it })
    }

    @Test fun genuinelyEmptyReportsAreDistinctFromCorruptStaleOrPartialResponses() {
        assertTrue(data { """{"stat":"很抱歉，沒有符合條件的資料!"}""" }.daily(day, CloseMarket.TWSE).isEmpty())
        assertTrue(data { """{"stat":"ok","date":"20261124","tables":[{"title":"上櫃股票每日收盤行情(不含定價)",
          "date":"115/11/24","fields":["代號","名稱","收盤 "],"totalCount":0,"data":[]}]}""" }.daily(day, CloseMarket.TPEX).isEmpty())
        for (broken in listOf("<html>維護中</html>", """{"stat":"too many requests"}""", twse.replace("20261124","20261123"),
            twse.replace("11月24日","11月23日"), twse.replace("收盤價","昨收價"), twse.replace("95.70","xx"),
            twse.replace("95.70","95.701"), twse.replace("009826","0050"))) {
            assertFailsWith<IOException> { data { broken }.daily(day, CloseMarket.TWSE) }
        }
        for (broken in listOf(tpex.replace("115/11/24","115/11/23"), tpex.replace(":3,",":4,"))) {
            assertFailsWith<IOException> { data { broken }.daily(day, CloseMarket.TPEX) }
        }
    }

    @Test fun directoriesUseWholeMarketResponsesAndAreCachedAfterSuccess() {
        val calls = mutableListOf<String>()
        val api = data { url ->
            calls += url
            if ("openapi.twse.com.tw" in url) """[{"Code":"2330","Name":"台積電","Date":"1151124"}]"""
            else """[{"SecuritiesCompanyCode":"6488","CompanyName":"環球晶","Date":"1151124"}]"""
        }
        assertEquals("元大台灣50", api.lookupName("0050"))
        assertEquals("貝萊德世界股票", api.lookupName("009826"))
        assertNull(api.lookupName("invalid"))
        assertTrue(calls.isEmpty())
        assertEquals("台積電", api.lookupName("2330"))
        assertEquals("環球晶", api.lookupName("6488"))
        assertNull(api.lookupName("0000"))
        assertEquals(2, calls.size)
        assertTrue(calls.none { "6488" in it || "2330" in it })
    }

    @Test fun directoryFailureDoesNotPoisonAnotherExchangeOrPretendTheSymbolIsUnknown() {
        val api = data { url ->
            if ("openapi.twse.com.tw" in url) throw IOException("offline")
            """[{"SecuritiesCompanyCode":"6488","CompanyName":"環球晶"}]"""
        }
        assertEquals("環球晶", api.lookupName("6488"))
        assertFailsWith<IOException> { api.lookupName("2330") }
    }
}
