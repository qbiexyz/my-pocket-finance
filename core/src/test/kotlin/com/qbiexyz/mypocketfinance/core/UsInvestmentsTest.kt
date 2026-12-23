package com.qbiexyz.mypocketfinance.core

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.time.LocalDate
import kotlin.test.*

class UsInvestmentsTest {
    @Test fun settlementBatchUsesEachExactNetAndDoesNotOverwriteAnEditedTrade() {
        val bank = Account("batch-bank", "測試交割", AccountKind.BANK, 1_000_000L)
        val purchase = InvestmentEvent("purchase", "2026-02-04", InvestmentKind.BUY, "NVDA", shares = 2,
            priceMinor = 10_000L, bankAccountId = bank.id, us = UsTradeDetails())
        val sale = purchase.copy(id = "sale", date = "2026-02-05", kind = InvestmentKind.SELL, shares = 1, priceMinor = 12_000L)
        val other = purchase.copy(id = "other", symbol = "VOO")
        val original = LedgerSnapshot(accounts = listOf(bank), investments = listOf(purchase, sale, other))
        val cashDate = LocalDate.parse("2026-02-06")
        val inputs = listOf(UsSettlementConfirmation(purchase, 640_000L, cashDate), UsSettlementConfirmation(sale, 380_000L, cashDate))
        val confirmed = confirmUsSettlements(original, inputs)
        assertEquals(listOf(purchase.id, sale.id, other.id), confirmed.investments.map { it.id })
        assertEquals(other, confirmed.investments.last())
        assertEquals(1_000_000L, Ledger.balancesAsOf(confirmed, cashDate.minusDays(1)).getValue(bank.id))
        assertEquals(740_000L, Ledger.balancesAsOf(confirmed, cashDate).getValue(bank.id))
        assertEquals(60_000L, Investments.portfolio(confirmed, cashDate).positions.first { it.symbol == "NVDA" }.realizedMinor)
        assertFailsWith<IllegalArgumentException> { confirmUsSettlements(confirmed, inputs) }
        assertFailsWith<IllegalArgumentException> {
            confirmUsSettlements(original.copy(investments = listOf(purchase, sale.copy(priceMinor = 11_000L), other)), inputs)
        }
        assertFailsWith<IllegalArgumentException> {
            confirmUsSettlements(original, listOf(inputs.first(), inputs.last().copy(cashDate = cashDate.minusDays(2))))
        }
        assertEquals(1_000_000L, Ledger.balancesAsOf(original, cashDate).getValue(bank.id))
    }

    private val bank = Account("esun", "玉山證券", AccountKind.BANK, 2_000_000L)
    private val buy = InvestmentEvent("b", "2026-11-23", InvestmentKind.BUY, "BRK.B", shares = 3,
        priceMinor = 10_000, bankAccountId = bank.id, us = UsTradeDetails())
    private val confirmed = buy.copy(settlementDate = "2026-11-24", us = UsTradeDetails(966_002))
    private val quote = InvestmentEvent("q", "2026-11-24", InvestmentKind.QUOTE, buy.symbol,
        priceMinor = 11_000, us = UsTradeDetails(usdTwdRate = "32.12345"))
    private val sale = confirmed.copy(id = "s", date = "2026-11-25", kind = InvestmentKind.SELL, shares = 1,
        priceMinor = 11_500, settlementDate = "2026-11-27", us = UsTradeDetails(367_000))
    private fun snapshot(vararg events: InvestmentEvent) = LedgerSnapshot(accounts = listOf(bank), investments = events.toList())
    private fun position(vararg events: InvestmentEvent) = Investments.portfolio(snapshot(*events)).positions.single()

    @Test fun dividendUsesOnlyNetTwdOnItsPostingDateAndAddsToTotalGainOnce() {
        val dividend = InvestmentEvent("d", "2026-11-26", InvestmentKind.DIVIDEND, buy.symbol, amountMinor = 22_580,
            bankAccountId = bank.id, us = UsTradeDetails(grossDividendUsdMinor = 1_000, withholdingUsdMinor = 300))
        val prior = snapshot(confirmed, quote)
        val book = snapshot(confirmed, quote, dividend)
        val before = LocalDate.parse(dividend.date).minusDays(1)
        val posted = before.plusDays(1)
        assertEquals(Ledger.balancesAsOf(prior, before), Ledger.balancesAsOf(book, before))
        assertEquals(Ledger.balancesAsOf(prior, posted).getValue(bank.id) + 22_580L, Ledger.balancesAsOf(book, posted)[bank.id])
        val prev = Investments.portfolio(prior).positions.single()
        val result = Investments.portfolio(book).positions.single()
        assertEquals(prev.costMinor, result.costMinor)
        assertEquals(prev.marketValueMinor, result.marketValueMinor)
        assertEquals(prev.us?.totalPriceGainUsdMinor, result.us?.totalPriceGainUsdMinor)
        assertEquals(prev.totalGainMinor!! + 22_580L, result.totalGainMinor)
        assertEquals(22_580L, result.dividendsMinor)
        assertEquals(0L, Ledger.monthSummary(book, "2026-11").incomeMinor)
        assertEquals(book, LedgerJson.format.decodeFromString<LedgerSnapshot>(LedgerJson.format.encodeToString(book)))
        assertFalse("withholdingUsdMinor" in LedgerJson.format.encodeToString(confirmed))

        val dividendOnly = position(dividend.copy(us = UsTradeDetails(withholdingUsdMinor = 0)))
        assertEquals(22_580L, dividendOnly.totalGainMinor)
        assertNull(dividendOnly.us?.priceUsdMinor)
        assertEquals(0L, dividendOnly.shares)
        assertEquals(0, dividendOnly.us?.pendingCount)
    }

    @Test fun informationalUsdAmountsAreOptionalAndCannotCreateExtraCashOrFeeEntries() {
        val net = InvestmentEvent("d", "2026-11-26", InvestmentKind.DIVIDEND, "VOO", amountMinor = 321,
            bankAccountId = bank.id, us = UsTradeDetails())
        listOf(UsTradeDetails(), UsTradeDetails(grossDividendUsdMinor = 15), UsTradeDetails(withholdingUsdMinor = 5)).forEach {
            assertEquals(321L, position(net.copy(us = it)).dividendsMinor)
        }
        listOf(net.copy(us = UsTradeDetails(grossDividendUsdMinor = 100, withholdingUsdMinor = 101)),
            net.copy(us = UsTradeDetails(withholdingUsdMinor = -1)), net.copy(bankAccountId = null),
            net.copy(amountMinor = 0), net.copy(us = UsTradeDetails(settledTwdMinor = 321)),
            net.copy(us = UsTradeDetails(usdTwdRate = "31")), net.copy(settlementDate = "2026-11-30"),
            confirmed.copy(us = UsTradeDetails(settledTwdMinor = 600, grossDividendUsdMinor = 15)),
            quote.copy(us = UsTradeDetails(usdTwdRate = "30", withholdingUsdMinor = 1))).forEach {
            assertFailsWith<IllegalArgumentException> { position(it) }
        }
    }

    @Test fun pendingFillHasSharesAndUsdGainWithoutInventingCashFxOrTwdCost() {
        val pending = position(buy)
        assertEquals(3L, pending.shares)
        assertNull(pending.costMinor)
        assertNull(pending.marketValueMinor)
        assertNull(pending.totalGainMinor)
        assertNull(pending.priceMinor)
        assertEquals(0L, pending.us?.totalPriceGainUsdMinor)
        assertEquals(1, pending.us?.pendingCount)
        assertEquals(0L, Investments.bankChange(buy))
        assertEquals(2_000_000L, Ledger.balancesAsOf(snapshot(buy), LocalDate.parse("2026-11-30"))[bank.id])
        val estimated = position(buy, quote)
        assertEquals(1_060_074L, estimated.marketValueMinor)
        assertEquals(3_000L, estimated.us?.totalPriceGainUsdMinor)
        assertNull(estimated.totalGainMinor)
        val settled = position(confirmed, quote)
        assertEquals(94_072L, settled.totalGainMinor)
        assertEquals(0, settled.us?.pendingCount)
        assertEquals(2_000_000L, Ledger.balancesAsOf(snapshot(confirmed, quote), LocalDate.parse(buy.date))[bank.id])
        assertEquals(1_033_998L, Ledger.balancesAsOf(snapshot(confirmed, quote), LocalDate.parse(quote.date))[bank.id])
        val restored = LedgerJson.format.decodeFromString<LedgerSnapshot>(LedgerJson.format.encodeToString(snapshot(confirmed, quote)))
        assertEquals(settled, Investments.portfolio(restored).positions.single())
    }

    @Test fun confirmedTwdCashAndGrossUsdPricesHaveIndependentMovingAverageGains() {
        val partial = position(confirmed, quote, sale)
        assertEquals(644_001L, partial.costMinor)
        assertEquals(44_999L, partial.realizedMinor)
        assertEquals(738_839L, partial.marketValueMinor)
        assertEquals(94_838L, partial.unrealizedMinor)
        assertEquals(139_837L, partial.totalGainMinor)
        assertEquals(4_500L, partial.us?.totalPriceGainUsdMinor)
        assertEquals(11_500L, partial.us?.priceUsdMinor)
        assertEquals(sale.date, partial.priceDate)
        assertEquals(quote.date, partial.us?.rateDate)
        val final = sale.copy(id = "s2", shares = 2, priceMinor = 9500, us = UsTradeDetails(603_000))
        val closed = position(confirmed, quote, sale, final)
        assertEquals(0L, closed.costMinor)
        assertEquals(0L, closed.marketValueMinor)
        assertEquals(3_998L, closed.totalGainMinor)
        assertEquals(500L, closed.us?.totalPriceGainUsdMinor)
        val book = snapshot(confirmed, quote, sale, final)
        assertEquals(1_033_998L, Ledger.balancesAsOf(book, LocalDate.parse(sale.date))[bank.id])
        assertEquals(2_003_998L, Ledger.balancesAsOf(book, LocalDate.parse(sale.cashDate))[bank.id])
    }

    @Test fun unknownBasisOrProceedsNeverInventRealizedGainsAfterLiquidationOrReentry() {
        val pendingSale = sale.copy(us = UsTradeDetails())
        val partlySold = position(confirmed, pendingSale)
        assertEquals(644_001L, partlySold.costMinor)
        assertNull(partlySold.realizedMinor)
        assertNull(partlySold.totalGainMinor)
        val closed = sale.copy(shares = 3)
        val nextBuy = confirmed.copy(id = "again", date = "2026-11-26", settlementDate = "2026-11-27",
            shares = 1, us = UsTradeDetails(320_500, "32.10"))
        val reopened = position(buy, closed, nextBuy)
        assertEquals(320_500L, reopened.costMinor)
        assertEquals(500L, reopened.unrealizedMinor)
        assertNull(reopened.realizedMinor)
        assertNull(reopened.totalGainMinor)
        assertEquals(4_500L, reopened.us?.totalPriceGainUsdMinor)
        assertEquals(1, reopened.us?.pendingCount)
    }

    @Test fun valuationsRetainFxDateAndSameDayManualPriorityAndRespectHistoricalCutoff() {
        val earlierTrade = confirmed.copy(us = UsTradeDetails(966_002, "31.9"))
        val laterOnQuoteDate = sale.copy(date = quote.date, us = UsTradeDetails(367_000, "30.1"))
        val latest = position(earlierTrade, quote, laterOnQuoteDate)
        assertEquals(quote.priceMinor, latest.us?.priceUsdMinor)
        assertEquals("32.12345", latest.us?.usdTwdRate)
        assertEquals("手動估值", latest.priceSource)
        val earlier = Investments.portfolio(snapshot(earlierTrade, quote, laterOnQuoteDate), LocalDate.parse(buy.date)).positions.single()
        assertEquals("31.9", earlier.us?.usdTwdRate)
        assertEquals("成交價", earlier.priceSource)
        assertEquals(-9_002L, earlier.unrealizedMinor)
    }

    @Test fun rejectsImpossibleAmountsMissingConfirmationDatesInvalidRatesAndOverselling() {
        val invalid = listOf(confirmed.copy(settlementDate = null), confirmed.copy(bankAccountId = null),
            confirmed.copy(us = UsTradeDetails(0)), confirmed.copy(us = UsTradeDetails(-10)), buy.copy(symbol = "0050"),
            confirmed.copy(feeMinor = 1), confirmed.copy(taxMinor = 1), confirmed.copy(wholeDollarGross = true),
            confirmed.copy(autoSettlement = true), quote.copy(us = UsTradeDetails()), quote.copy(us = UsTradeDetails(10, "30")),
            quote.copy(us = UsTradeDetails(usdTwdRate = "0")), quote.copy(us = UsTradeDetails(usdTwdRate = "1e3")),
            buy.copy(shares = Long.MAX_VALUE), quote.copy(shares = 2), sale.copy(shares = 4))
        invalid.forEach { e -> assertFailsWith<IllegalArgumentException> { Investments.portfolio(snapshot(e)) } }
        assertFalse(UsInvestments.validRate("-30"))
        assertTrue(UsInvestments.validRate("31.00001"))
        assertNull(Investments.portfolio(snapshot(buy)).totalValueMinor)
        val legacy = buy.copy(symbol = "0050", us = null)
        assertFalse("\"us\"" in LedgerJson.format.encodeToString(legacy))
        assertEquals(legacy, LedgerJson.format.decodeFromString<InvestmentEvent>(LedgerJson.format.encodeToString(legacy)))
    }
}
