package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import kotlin.test.*

class UsClosingPricesTest {
    private val monday = LocalDate.parse("2026-11-23")
    private val day = monday.toString()
    private val next = monday.plusDays(1).toString()
    private val bank = Account("bank", "券商", AccountKind.BANK, 5_000_000)
    private val buy = InvestmentEvent("b", day, InvestmentKind.BUY, "BRK.B", shares = 2, priceMinor = 10_000,
        bankAccountId = bank.id, settlementDate = next, us = UsTradeDetails(650_000))
    private val close = UsClose("BRK.B", day, 10_100, "32", day)
    private val history = CloseHistory(next, coverage = listOf(CloseCoverage("BRK.B", day, next)), usPrices = listOf(close))

    @Test fun closesBackfillHeldDaysBeforeActivationAndDoNotIncludeTaiwanPositions() {
        val tw = buy.copy(id = "tw", symbol = "0050", us = null)
        val rows = listOf(buy, tw)
        assertNull(ClosingPrices.validate(history))
        assertNotNull(ClosingPrices.validate(history.copy(usPrices = listOf(close.copy(rateDate = next)))))
        assertNotNull(ClosingPrices.validate(history.copy(coverage = emptyList())))
        assertEquals(listOf(CloseRange("BRK.B", monday, monday.plusDays(1), 7)),
            ClosingPrices.pending(rows, monday.minusYears(2), monday.plusDays(1), emptyList(), 7, true))
        assertEquals(listOf("0050"), ClosingPrices.pending(rows, monday, monday, history.coverage, 8).map { it.symbol })
        val sell = buy.copy(id = "s", date = next, kind = InvestmentKind.SELL)
        assertEquals(monday.plusDays(1), ClosingPrices.pending(listOf(buy, sell), monday, monday.plusDays(8), emptyList(), 0, true).single().through)
    }

    @Test fun dailyUsdPricesAndFxValueTheHoldingButNeverSettleCashOrReplaceSameDayManualQuotes() {
        val book = LedgerSnapshot(accounts = listOf(bank), investments = listOf(buy), closeHistory = history)
        val automatic = Investments.portfolio(book, monday).positions.single()
        assertEquals("Market History 收盤價", automatic.priceSource)
        assertEquals(646_400L, automatic.marketValueMinor)
        assertEquals(-3_600L, automatic.totalGainMinor)
        assertEquals(200L, automatic.us?.totalPriceGainUsdMinor)
        assertEquals(5_000_000L, Ledger.balancesAsOf(book, monday)[bank.id])
        val manual = InvestmentEvent("m", day, InvestmentKind.QUOTE, "BRK.B", priceMinor = 10_200, us = UsTradeDetails(usdTwdRate = "33"))
        val days = book.copy(investments = listOf(manual, buy), closeHistory = history.copy(
            usPrices = listOf(close.copy(date = next, priceUsdMinor = 10_300), close)))
        val overridden = Investments.portfolio(days, monday).positions.single()
        assertEquals("手動估值", overridden.priceSource)
        assertEquals(10_200L, overridden.us?.priceUsdMinor)
        val latest = Investments.portfolio(days, monday.plusDays(1)).positions.single()
        assertEquals("Market History 收盤價", latest.priceSource)
        assertEquals("33", latest.us?.usdTwdRate)
        assertEquals(day, latest.us?.rateDate)
        assertEquals(10_300L, latest.us?.priceUsdMinor)
    }
}
