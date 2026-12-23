package com.qbiexyz.mypocketfinance.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import java.time.LocalDate
import kotlinx.serialization.encodeToString

class InvestmentsTest {
    private val bank = Account("bank", "交割銀行", AccountKind.BANK, 100_000)
    private val buy = InvestmentEvent("a", "2026-01-10", InvestmentKind.BUY, "0050", "測試 ETF",
        shares = 3, priceMinor = 1000, feeMinor = 10, bankAccountId = bank.id)
    private val second = buy.copy(id = "b", date = "2026-01-11", shares = 2, priceMinor = 1500, feeMinor = 1)
    private val sell = buy.copy(id = "c", date = "2026-01-12", kind = InvestmentKind.SELL,
        shares = 2, priceMinor = 1600, feeMinor = 5, taxMinor = 3)
    private val quote = InvestmentEvent("q", "2026-01-13", InvestmentKind.QUOTE, "0050", priceMinor = 1550)
    private val dividend = InvestmentEvent("d", "2026-01-14", InvestmentKind.DIVIDEND, "0050",
        amountMinor = 35, bankAccountId = bank.id)
    private fun ledger(vararg events: InvestmentEvent) = LedgerSnapshot(accounts = listOf(bank), investments = events.toList())

    @Test fun wholeDollarFillsRoundGrossOnceBeforeFeesAndLeaveLegacyTradesUnchanged() {
        val old = buy.copy(shares = 7, priceMinor = 9570, feeMinor = 100)
        val rounded = old.copy(wholeDollarGross = true)
        assertEquals(-67_090L, Investments.settlementMinor(old))
        assertEquals(-67_000L, Investments.settlementMinor(rounded))
        assertEquals(67_000L, Investments.portfolio(ledger(rounded)).positions.single().costMinor)
        assertEquals(bank.openingMinor - 67_000L, Ledger.balances(ledger(rounded)).getValue(bank.id))
        val sale = rounded.copy(id = "sale", kind = InvestmentKind.SELL, taxMinor = 200)
        assertEquals(66_600L, Investments.settlementMinor(sale))
        assertEquals(-400L, Investments.portfolio(ledger(rounded, sale)).positions.single().realizedMinor)
        assertTrue("wholeDollarGross" !in LedgerJson.format.encodeToString(old))
        assertTrue("wholeDollarGross" in LedgerJson.format.encodeToString(rounded))
        assertTrue(Ledger.validate(ledger(quote.copy(wholeDollarGross = true))).isNotEmpty())
        val v6 = ledger(rounded).copy(schemaVersion = 6)
        assertTrue(Ledger.validate(v6).isNotEmpty())
        kotlin.test.assertFailsWith<IllegalArgumentException> { v6.currentFormat() }
    }

    @Test fun partialSalesAllocateAverageCostWithFeesAndNetDividends() {
        val snapshot = ledger(buy, second, sell, quote, dividend)
        val portfolio = Investments.portfolio(snapshot)
        val position = portfolio.positions.single()
        assertEquals(3L, position.shares)
        assertEquals(3607L, position.costMinor)
        assertEquals(788L, position.realizedMinor)
        assertEquals(1043L, position.unrealizedMinor)
        assertEquals(35L, position.dividendsMinor)
        assertEquals(1866L, position.totalGainMinor)
        assertEquals(4650L, portfolio.totalValueMinor)
        assertEquals(97_216L, Ledger.balances(snapshot).getValue("bank"))
        assertEquals(0L, Ledger.monthSummary(snapshot, "2026-01").expenseMinor)
        assertEquals(0L, Ledger.monthSummary(snapshot, "2026-01").incomeMinor)
        val close = sell.copy(id = "last", date = "2026-01-15", shares = 3, feeMinor = 0, taxMinor = 0)
        val closed = Investments.portfolio(ledger(buy, second, sell, close, dividend)).positions.single()
        assertEquals(0L, closed.costMinor)
        assertEquals(0L, closed.unrealizedMinor)
        assertEquals(2016L, closed.totalGainMinor)
    }

    @Test fun preFundingAndDirectSettlementProduceTheSameGainAndTotalAssets() {
        val deposit = InvestmentEvent("in", "2026-01-01", InvestmentKind.DEPOSIT, amountMinor = 7000, bankAccountId = "bank")
        val withdraw = deposit.copy(id = "out", date = "2026-01-15", kind = InvestmentKind.WITHDRAW, amountMinor = 1000)
        val funded = ledger(deposit, buy.copy(bankAccountId = null), second.copy(bankAccountId = null),
            sell.copy(bankAccountId = null), dividend.copy(bankAccountId = null), quote, withdraw)
        val direct = ledger(buy, second, sell, dividend, quote)
        val portfolio = Investments.portfolio(funded)
        assertEquals(3216L, portfolio.brokerCashMinor)
        assertEquals(94_000L, LedgerInsights.assets(funded).depositsAndCashMinor)
        assertEquals(Investments.portfolio(direct).positions, portfolio.positions)
        assertEquals(LedgerInsights.assets(direct).depositsAndCashMinor + Investments.portfolio(direct).totalValueMinor!!,
            LedgerInsights.assets(funded).depositsAndCashMinor + portfolio.totalValueMinor!!)
    }

    @Test fun historicalEditsCannotOversellOrOverdrawOrHideEventsInOlderBackups() {
        val sellEarly = sell.copy(date = "2025-12-31")
        val invalid = listOf(ledger(buy, sellEarly), ledger(sell), ledger(buy.copy(bankAccountId = null)),
            ledger(buy, buy), ledger(buy.copy(bankAccountId = "missing")), ledger(buy.copy(priceMinor = Long.MAX_VALUE)),
            ledger(buy.copy(date = "2026-02-30")), ledger(buy.copy(shares = 0)), ledger(buy.copy(symbol = "AAPL")),
            ledger(buy.copy(feeMinor = -1)), ledger(dividend.copy(feeMinor = 1)), ledger(buy).copy(schemaVersion = 5))
        invalid.forEach { assertTrue(Ledger.validate(it).isNotEmpty(), it.investments.toString()) }
        val sorted = ledger(buy, sell.copy(date = buy.date))
        assertTrue(Ledger.validate(sorted).isEmpty())
        assertTrue(SnapshotChecks.compare(sorted, sorted.copy(investments = sorted.investments.reversed())).isNotEmpty())
        assertTrue(SnapshotChecks.compare(ledger().copy(schemaVersion = 5), ledger()).isEmpty())
    }

    @Test fun valuationsAreDatedAndExplicitClosingPriceWinsOverTradeOnSameDay() {
        val current = Investments.portfolio(ledger(buy, quote, second.copy(date = quote.date))).positions.single()
        assertEquals(1550L, current.priceMinor)
        assertEquals(quote.date, current.priceDate)
        val trade = Investments.portfolio(ledger(buy)).positions.single()
        assertEquals(1000L, trade.priceMinor)
        assertEquals(buy.date, trade.priceDate)
        val other = buy.copy(id = "other", symbol = "00632R")
        assertEquals(2, Investments.portfolio(ledger(buy, other)).positions.size)
        val earlyDividend = Investments.portfolio(ledger(dividend)).positions.single()
        assertEquals(null, earlyDividend.priceDate)
        assertEquals(35L, earlyDividend.totalGainMinor)
    }

    @Test fun bankReconciliationAndPerTransactionBalancesIncludePostedInvestmentCashOnce() {
        val first = Transaction("t1", "2026-01-09", TransactionType.INCOME, "薪資", 100, toAccountId = "bank")
        val last = first.copy(id = "t2", date = "2026-01-11")
        val snapshot = ledger(buy).copy(transactions = listOf(last, first))
        assertEquals(mapOf("t1" to 100_100L, "t2" to 97_190L), AccountLedger.balancesAfter(snapshot, bank.id))
        assertEquals(97_190L, Ledger.balances(snapshot).getValue(bank.id))
        val prior = snapshot.copy(investments = emptyList())
        assertNotEquals(Planning.fingerprint(prior, bank.id), Planning.fingerprint(snapshot, bank.id))
        assertEquals(Planning.fingerprint(snapshot, bank.id), Planning.fingerprint(snapshot.copy(investments = listOf(buy, quote)), bank.id))
    }

    @Test fun crossingMonthsKeepsTradeDateForPositionAndSettlementDateForBank() {
        val trade = buy.copy(date = "2026-01-31", settlementDate = "2026-02-02")
        val salary = Transaction("pay", "2026-02-01", TransactionType.INCOME, "薪水", 100, toAccountId = bank.id)
        val after = salary.copy(id = "later", date = "2026-02-02")
        val snapshot = ledger(trade).copy(transactions = listOf(salary, after))
        val janEnd = LocalDate.parse("2026-01-31")
        val febSecond = LocalDate.parse("2026-02-02")
        assertTrue(Investments.portfolio(snapshot, janEnd.minusDays(1)).positions.isEmpty())
        assertEquals(3L, Investments.portfolio(snapshot, janEnd).positions.single().shares)
        assertEquals(3L, Investments.portfolio(snapshot).positions.single().shares)
        assertEquals(100_000L, Ledger.balancesAsOf(snapshot, janEnd).getValue(bank.id))
        assertEquals(100_100L, Ledger.balancesAsOf(snapshot, janEnd.plusDays(1)).getValue(bank.id))
        assertEquals(97_190L, Ledger.balancesAsOf(snapshot, febSecond).getValue(bank.id))
        assertEquals(mapOf("pay" to 100_100L, "later" to 97_190L), AccountLedger.balancesAfter(snapshot, bank.id))
        assertEquals(Planning.fingerprint(snapshot.copy(investments = emptyList()), bank.id, janEnd), Planning.fingerprint(snapshot, bank.id, janEnd))
        assertNotEquals(Planning.fingerprint(snapshot, bank.id, janEnd), Planning.fingerprint(snapshot, bank.id, febSecond))
        assertTrue(Ledger.validate(ledger(trade.copy(settlementDate = "2026-01-30"))).isNotEmpty())
        assertTrue(Ledger.validate(ledger(dividend.copy(settlementDate = "2026-02-02"))).isNotEmpty())
    }
}
