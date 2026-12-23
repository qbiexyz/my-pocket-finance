package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.*

class PostedCashTest {
    private val day = LocalDate.now(ZoneId.of("Asia/Taipei"))
    private val bank = Account("bank", "銀行", AccountKind.BANK, 1_000_000)
    private val base = LedgerSnapshot(accounts = listOf(bank))
    private val buy = InvestmentEvent("buy", day.toString(), InvestmentKind.BUY, "0050", "元大台灣50",
        shares = 100, priceMinor = 20_000, bankAccountId = bank.id, settlementDate = day.plusDays(1).toString())

    @Test fun futureSalaryDoesNotChangeTodaysBalanceOrFingerprint() {
        val incoming = Transaction("salary", day.plusDays(3).toString(), TransactionType.INCOME, "薪水", 3_000_000, toAccountId = bank.id)
        val book = base.copy(transactions = listOf(incoming), investments = listOf(buy))
        assertEquals(1_000_000L, Ledger.balances(book).getValue(bank.id))
        assertEquals(-1_000_000L, Ledger.balancesAsOf(book, day.plusDays(1)).getValue(bank.id))
        assertEquals(2_000_000L, Ledger.balancesAsOf(book, day.plusDays(3)).getValue(bank.id))
        assertEquals(Planning.fingerprint(base, bank.id), Planning.fingerprint(book, bank.id))
        val checked = Planning.reconcile(book, bank.id, 1_000_000L, Planning.fingerprint(base, bank.id))
        val record = checked.planning.reconciliations.single()
        assertEquals(listOf("i:buy"), ReconciliationChanges.since(checked, record, day.plusDays(1)).map { it.entry.key })
        assertEquals(listOf("t:salary", "i:buy"), ReconciliationChanges.since(checked, record, day.plusDays(3)).map { it.entry.key })
    }

    @Test fun settledAndUnsettledOwnershipHaveSameWorth() {
        val book = base.copy(investments = listOf(buy))
        val now = MonthEndNetWorth.today(book, day)
        assertEquals(1_000_000.toBigInteger(), now.totalMinor)
        assertEquals((-2_000_000).toBigInteger(), now.settlementsMinor)
        assertEquals(now.totalMinor, MonthEndNetWorth.today(book, day.plusDays(1)).totalMinor)
        assertEquals(listOf("0050"), now.estimatedFromTrade)
        val us = buy.copy(symbol = "VOO", name = "Vanguard", us = UsTradeDetails())
        val unknown = MonthEndNetWorth.today(base.copy(investments = listOf(us)), day)
        assertNull(unknown.totalMinor)
        assertTrue(unknown.unknownSettlement)
        assertEquals(listOf("VOO"), unknown.missingQuotes)
    }

    @Test fun todayKeepsItsWarningAndNeverPostsTwice() {
        val trade = buy.copy(settlementDate = day.toString())
        val book = base.copy(investments = listOf(trade))
        val now = CashForecast.days(book, day).first()
        assertTrue(now.hasSettlement && now.hasActivity && now.belowThreshold)
        assertEquals((-1_000_000).toBigInteger(), now.conservativeMinor)
        assertEquals((-2_000_000).toBigInteger(), now.postedNetMinor)
        assertEquals(0.toBigInteger(), now.netMinor)
    }

    @Test fun projectedSaleNeverCoversALiveSettlementUntilTraded() {
        val sale = buy.copy(id = "sell", date = day.plusDays(1).toString(), kind = InvestmentKind.SELL)
        val projection = CashForecast.days(base.copy(investments = listOf(buy, sale)), day)[1]
        assertEquals(1_000_000.toBigInteger(), projection.balanceMinor)
        assertEquals((-1_000_000).toBigInteger(), projection.conservativeMinor)
        assertTrue(projection.belowThreshold)
    }

    @Test fun dollarDividendIsPostedInTaiwanDollarsEvenWithoutTradeConfirmationField() {
        val dividend = InvestmentEvent("div", day.toString(), InvestmentKind.DIVIDEND, "VOO", "Vanguard",
            amountMinor = 1_234, bankAccountId = bank.id, us = UsTradeDetails(grossDividendUsdMinor = 60, withholdingUsdMinor = 18))
        val book = base.copy(investments = listOf(dividend))
        assertNotEquals(Planning.fingerprint(base, bank.id), Planning.fingerprint(book, bank.id))
        val posted = AccountLedger.movementBalances(book, bank.id)
        assertEquals(1_001_234L, posted.investments["div"])
        val checked = Planning.reconcile(book, bank.id, 1_001_234L, Planning.fingerprint(book, bank.id))
        assertTrue(Ledger.validate(checked).isEmpty())
        assertEquals(1_234L, checked.planning.reconciliations.single().movements!!.last().amountMinor)
    }
}
