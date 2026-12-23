package com.qbiexyz.mypocketfinance.core

import com.qbiexyz.mypocketfinance.ai.FinancialAdvisor
import java.time.LocalDate
import kotlin.test.*

class ClosingPricesTest {
    private val buy = InvestmentEvent("buy", "2026-01-30", InvestmentKind.BUY, "0050", shares = 2,
        priceMinor = 1000, feeMinor = 10, bankAccountId = "b")
    private val manual = InvestmentEvent("manual", "2026-02-02", InvestmentKind.QUOTE, "0050", priceMinor = 1700)
    private val snapshot = LedgerSnapshot(accounts = listOf(Account("b", "測試", AccountKind.BANK, 10_000)),
        investments = listOf(buy, manual))
    private fun day(value: String) = LocalDate.parse(value)
    private fun range(from: String, end: String) = CloseRange("0050", day(from), day(end), 42)

    @Test fun sourcePriorityRespectsValuationDateAndNeverChangesCashOrCost() {
        val close = OfficialClose("0050", buy.date, 1200, CloseMarket.TWSE)
        val history = CloseHistory(buy.date, listOf(close.copy(date = "2026-02-03", priceMinor = 1600), close,
            close.copy(date = manual.date, priceMinor = 1300)), listOf(CloseCoverage("0050", buy.date, "2026-02-03")))
        val updated = snapshot.copy(closeHistory = history)
        assertTrue(Ledger.validate(updated).isEmpty())
        assertEquals(Ledger.balances(snapshot), Ledger.balances(updated))
        val purchaseDay = Investments.portfolio(updated, day(buy.date)).positions.single()
        assertEquals(1200L, purchaseDay.priceMinor)
        assertEquals(purchaseDay, FinancialAdvisor.portfolio(updated, day(buy.date)).positions.single())
        assertEquals("證交所收盤價", purchaseDay.priceSource)
        val manualDay = Investments.portfolio(updated, day(manual.date)).positions.single()
        assertEquals(1700L, manualDay.priceMinor)
        assertEquals("手動估值", manualDay.priceSource)
        val latest = Investments.portfolio(updated).positions.single()
        assertEquals("2026-02-03", latest.priceDate)
        assertEquals(2010L, latest.costMinor)
        assertEquals(1190L, latest.unrealizedMinor)
        assertEquals(0L, latest.realizedMinor)
        assertEquals(0L, latest.dividendsMinor)
    }

    @Test fun missingIntervalsFollowActualHoldingsAcrossOfflineMonthsAndKeepEmptyExchangeDaysCovered() {
        val sale = buy.copy(id = "sell", kind = InvestmentKind.SELL, date = "2026-02-03")
        val rebuy = buy.copy(id = "rebuy", date = "2026-02-07")
        val spans = ClosingPrices.pending(listOf(rebuy, buy, sale), day("2026-01-31"), day("2026-02-09"),
            listOf(CloseCoverage("0050", "2026-02-01", "2026-02-02"), CloseCoverage("0050", "2026-02-08", "2026-02-08")), 42)
        assertEquals(listOf(range("2026-01-31", "2026-01-31"), range(sale.date, sale.date),
            range(rebuy.date, rebuy.date), range("2026-02-09", "2026-02-09")), spans)
        assertEquals(listOf(CloseCoverage("0050", "2026-01-31", "2026-02-03")),
            ClosingPrices.mergeCoverage(listOf(CloseCoverage("0050", "2026-02-01", "2026-02-02")),
                listOf(spans[1], spans[0], spans[0])))
        val roundTrip = listOf(buy, sale.copy(date = buy.date), rebuy.copy(date = buy.date))
        assertEquals(listOf(range(buy.date, buy.date)), ClosingPrices.pending(roundTrip, day(buy.date), day(buy.date), emptyList(),42))
    }

    @Test fun invalidHistoryAndOlderSchemasDoNotSilentlyDropPrices() {
        val price = OfficialClose("0050", buy.date, 1200, CloseMarket.TWSE)
        val span = CloseCoverage("0050", buy.date, buy.date)
        val history = CloseHistory(buy.date, listOf(price), listOf(span))
        assertNull(ClosingPrices.validate(history))
        assertNotNull(ClosingPrices.validate(history.copy(prices = listOf(price, price))))
        assertNotNull(ClosingPrices.validate(history.copy(coverage = emptyList())))
        assertNotNull(ClosingPrices.validate(history.copy(prices = listOf(price.copy(priceMinor = 0)))))
        val incompatible = snapshot.copy(schemaVersion = 6, closeHistory = history)
        assertTrue(Ledger.validate(incompatible).isNotEmpty())
        assertFailsWith<IllegalArgumentException> { incompatible.currentFormat() }
        assertTrue(SnapshotChecks.compare(snapshot.copy(closeHistory = history), snapshot).isNotEmpty())
    }
}
