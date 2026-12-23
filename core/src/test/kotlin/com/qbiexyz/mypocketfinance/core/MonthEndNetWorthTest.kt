package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import kotlin.test.*

class MonthEndNetWorthTest {
    private val bank = Account("bank", "交割帳戶", AccountKind.BANK, 100_000)
    private val closedCash = Account("cash", "封存現金", AccountKind.CASH, 10_000, archived = true)
    private val credit = Account("card", "溢繳信用卡", AccountKind.CREDIT, -500)
    private val buy = InvestmentEvent("buy", "2026-01-30", InvestmentKind.BUY, "0050", shares = 2, priceMinor = 10_000,
        feeMinor = 100, bankAccountId = bank.id, settlementDate = "2026-02-03")
    private val quote = InvestmentEvent("quote", "2026-01-30", InvestmentKind.QUOTE, "0050", priceMinor = 11_000)
    private val sell = InvestmentEvent("sell", "2026-02-27", InvestmentKind.SELL, "0050", shares = 2, priceMinor = 12_500,
        taxMinor = 300, bankAccountId = bank.id, settlementDate = "2026-03-02")
    private val april = LocalDate.parse("2026-04-15")
    private val ledger = LedgerSnapshot(accounts = listOf(bank, closedCash, credit), investments = listOf(buy, quote, sell))

    @Test fun monthEndCrossingsCountBuyPayableAndSaleReceivableExactlyOnce() {
        val rows = MonthEndNetWorth.history(ledger, april, 6)
        assertEquals(listOf("2026-01-31", "2026-02-28", "2026-03-31"), rows.map { it.date.toString() })
        assertEquals(listOf(112_400, 115_100, 115_100).map { it.toBigInteger() }, rows.map { it.totalMinor })
    }

    @Test fun brokerageFundingAndTradesDoNotDuplicateCashAndDebtHasItsLedgerSign() {
        val deposit = InvestmentEvent("transfer", "2026-01-27", InvestmentKind.DEPOSIT, amountMinor = 30_000, bankAccountId = bank.id)
        val book = ledger.copy(accounts = listOf(bank, credit.copy(openingMinor = 500)),
            investments = listOf(deposit, buy.copy(bankAccountId = null, settlementDate = null), quote))
        assertEquals(101_400.toBigInteger(), MonthEndNetWorth.history(book, LocalDate.parse("2026-02-01"), 6).single().totalMinor)
    }

    @Test fun lateQuoteHasNoEffectOnEarlierMonthAndUnknownSettlementStaysUnknown() {
        val usBuy = buy.copy(symbol = "NVDA", us = UsTradeDetails(settledTwdMinor = 20_100), feeMinor = 0)
        val usdQuote = quote.copy(symbol = "NVDA", priceMinor = 150, us = UsTradeDetails(usdTwdRate = "32"))
        val late = usdQuote.copy(id = "later", date = "2026-03-31", priceMinor = 1_000)
        val priced = ledger.copy(investments = listOf(usBuy, usdQuote, late))
        val rows = MonthEndNetWorth.history(priced, april, 12)
        assertEquals(100_000.toBigInteger(), rows.first().totalMinor)
        assertNull(rows[1].totalMinor)
        assertEquals(listOf("NVDA"), rows[1].missingQuotes)
        assertEquals(154_400.toBigInteger(), rows.last().totalMinor)
        val unknown = priced.copy(investments = listOf(usBuy.copy(us = UsTradeDetails()), usdQuote))
        assertTrue(MonthEndNetWorth.history(unknown, april, 6).all { it.totalMinor == null && it.unknownSettlement })
    }

    @Test fun useConfirmedCoverageThroughMonthEndAndDoNotInventPastMonthsFromOpeningBalances() {
        val historic = CloseHistory(startedOn = "2026-01-30",
            prices = listOf(OfficialClose("0050", "2026-02-24", 11_000, CloseMarket.TWSE)),
            coverage = listOf(CloseCoverage("0050", "2026-02-24", "2026-02-28")))
        val data = ledger.copy(investments = listOf(buy), closeHistory = historic)
        val rows = MonthEndNetWorth.history(data, april, 6)
        assertNull(rows[0].totalMinor)
        assertEquals(112_400.toBigInteger(), rows[1].totalMinor)
        assertNull(rows[2].totalMinor)
        assertTrue(MonthEndNetWorth.history(ledger.copy(investments = emptyList()), april, 12).isEmpty())
    }
}
