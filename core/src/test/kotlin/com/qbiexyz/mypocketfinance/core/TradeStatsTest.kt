package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import kotlin.test.*

class TradeStatsTest {
    private val bank = Account("bank", "銀行", AccountKind.BANK, 1_000_000L)
    private val first = InvestmentEvent("a", "2026-02-02", InvestmentKind.BUY, "0050",
        shares = 29, priceMinor = 9_285, bankAccountId = bank.id, feeMinor = 200, wholeDollarGross = true)
    private val second = first.copy(id = "b", shares = 21, priceMinor = 9_286)
    private val partial = first.copy(id = "s", date = "2026-02-03", kind = InvestmentKind.SELL, shares = 25, priceMinor = 10_000)
    private val again = first.copy(id = "c", date = "2026-02-04", shares = 25, priceMinor = 8_000)
    private fun ledger(vararg fills: InvestmentEvent) = LedgerSnapshot(accounts = listOf(bank), investments = fills.toList())
    private fun stats(vararg fills: InvestmentEvent) = Investments.portfolio(ledger(*fills)).positions.single().stats

    @Test fun nativePriceIgnoresSettlementRoundingAndCostsUseActualDebits() {
        val stats = stats(first, second)
        assertEquals("92.8542", stats.avgPrice?.toPlainString())
        assertEquals("92.9200", stats.avgCostTwd?.toPlainString())
        assertEquals(50.toBigInteger(), stats.boughtShares)
        assertEquals(stats.avgPrice, stats.avgBuyPrice)
        assertNull(stats.avgSellPrice)
        val before = Investments.portfolio(ledger(first, second, partial, again), LocalDate.parse(first.date))
        assertEquals(stats, before.positions.single().stats)
    }

    @Test fun partialSaleDoesNotChangeNativePriceAndNewBuyIsWeightedByRemainingShares() {
        val reduced = stats(first, second, partial)
        assertEquals("92.8542", reduced.avgPrice?.toPlainString())
        assertEquals("92.9200", reduced.avgCostTwd?.toPlainString())
        assertEquals("7.62", reduced.returnPercent?.toPlainString())
        val later = stats(first, second, partial, again)
        assertEquals("86.4271", later.avgPrice?.toPlainString())
        assertEquals("88.5695", later.avgBuyPrice?.toPlainString())
        assertEquals("100.0000", later.avgSellPrice?.toPlainString())
        assertEquals(75.toBigInteger(), later.boughtShares)
        assertEquals(25.toBigInteger(), later.soldShares)
    }

    @Test fun liquidationClearsAveragesAndReturnButKeepsAllHistoricalFillsOnReentry() {
        val final = partial.copy(id = "last", priceMinor = 9_500)
        val sold = stats(first, second, partial, final)
        assertNull(sold.avgPrice)
        assertNull(sold.avgCostTwd)
        assertNull(sold.returnPercent)
        assertEquals("97.5000", sold.avgSellPrice?.toPlainString())
        val reopened = stats(first, second, partial, final, again)
        assertEquals("80.0000", reopened.avgPrice?.toPlainString())
        assertEquals("80.0800", reopened.avgCostTwd?.toPlainString())
        assertEquals(50.toBigInteger(), reopened.soldShares)
        assertEquals(75.toBigInteger(), reopened.boughtShares)
    }

    @Test fun usNativeAverageIsIndependentOfExecutionCashAndValuationFx() {
        val us = first.copy(symbol = "AAPL", shares = 2, priceMinor = 10_000, feeMinor = 0,
            wholeDollarGross = false, settlementDate = "2026-02-03", us = UsTradeDetails())
        val priced = InvestmentEvent("quote", "2026-02-05", InvestmentKind.QUOTE, us.symbol, priceMinor = 11_000,
            us = UsTradeDetails(usdTwdRate = "32"))
        val pending = stats(us, priced)
        assertEquals("100.0000", pending.avgPrice?.toPlainString())
        assertNull(pending.avgCostTwd)
        assertNull(pending.returnPercent)
        val paid = us.copy(us = UsTradeDetails(settledTwdMinor = 640_000))
        assertNull(stats(paid).returnPercent)
        val settled = stats(paid, priced)
        assertEquals("3200.0000", settled.avgCostTwd?.toPlainString())
        assertEquals("10.00", settled.returnPercent?.toPlainString())
        val free = first.copy(shares = 1, priceMinor = 20, feeMinor = 0)
        assertNull(stats(free).returnPercent)
    }
}
