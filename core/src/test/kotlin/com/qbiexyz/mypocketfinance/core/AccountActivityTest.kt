package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import kotlin.test.*

class AccountActivityTest {
    private val bank = Account("bank", "銀行", AccountKind.BANK, 3_000_000)
    private val other = Account("other", "證券", AccountKind.BANK)
    private val credit = Account("credit", "卡", AccountKind.CREDIT, 1_500_000)
    private val today = LocalDate.of(2026, 12, 14)
    private val day = today.toString()
    private val buy = InvestmentEvent("buy", "2026-12-11", InvestmentKind.BUY, "0050", "台灣50",
        shares = 100, priceMinor = 10_000, feeMinor = 3_500, bankAccountId = bank.id, settlementDate = day)
    private val previous = InvestmentEvent("prior", "2026-11-30", InvestmentKind.BUY, "2330",
        shares = 4, priceMinor = 95_000, bankAccountId = other.id)
    private val sell = previous.copy(id = "sell", kind = InvestmentKind.SELL, date = "2026-12-12",
        priceMinor = 101_000, feeMinor = 1_000, taxMinor = 3_000, bankAccountId = bank.id, settlementDate = day)
    private val dividend = InvestmentEvent("div", day, InvestmentKind.DIVIDEND, "0050", amountMinor = 20_000,
        bankAccountId = bank.id)
    private val pending = InvestmentEvent("pending", "2026-12-10", InvestmentKind.BUY, "VOO", shares = 1,
        priceMinor = 50_000, bankAccountId = bank.id, settlementDate = day, us = UsTradeDetails())
    private val book = LedgerSnapshot(accounts = listOf(bank, other, credit), investments = listOf(
        previous, buy, dividend, sell, pending, buy.copy(id = "other", bankAccountId = other.id),
        buy.copy(id = "tomorrow", settlementDate = "2026-12-15")
    ), transactions = listOf(
        Transaction("transfer", day, TransactionType.TRANSFER, "轉入", 100_000, other.id, bank.id),
        Transaction("repay", day, TransactionType.REPAYMENT, "繳卡費", 1_500_000, bank.id, credit.id),
        Transaction("income", "2026-12-15", TransactionType.INCOME, "預登", 500_000, toAccountId = bank.id)
    ))

    private fun exact(value: String) = TransactionAmount.parse(AmountMode.EQ, value, "")

    @Test fun netAndFillsAreSearchableWithoutDroppingTheOtherSideOfTheSettlement() {
        val lines = AccountActivity.bankLines(book.investments, bank.id)
        assertEquals(4, lines.size)
        val net = lines.single { it.grouped }
        assertEquals(day, net.date)
        assertEquals((-603_500).toBigInteger(), net.netMinor)
        assertTrue(net.hasPendingTrades)
        for (query in listOf("", "6035", "6,035", "-6035", "交割淨扣款")) {
            val hit = assertNotNull(net.match(query, exact("6035")))
            assertFalse(hit.onlyDetails)
            assertEquals(listOf(buy, sell), hit.details)
        }
        for (query in listOf("10,035", "0050", "台灣50", "買進", "2026-12-11")) {
            val hit = assertNotNull(net.match(query, null))
            assertTrue(hit.onlyDetails)
            assertEquals(listOf(buy), hit.details)
            assertEquals(net.netMinor, hit.line.netMinor)
        }
        assertEquals(listOf(buy), net.match("", exact("10035"))?.details)
        assertEquals(listOf(sell), net.match("2330", exact("4000"))?.details)
        assertNull(net.match("0050", exact("4000")))
        assertNull(net.match("", exact("6035.01")))
        assertNull(net.match("", exact("5835"))) // Dividend is separate.
        val unknown = lines.single { it.netMinor == null }
        assertNull(unknown.match("", exact("0")))
        assertNull(unknown.match("", TransactionAmount.parse(AmountMode.GTE, "0", "")))
        assertEquals(listOf(pending), unknown.match("voo", null)?.details)
        assertEquals(listOf(dividend), lines.single { it.lastId == "div" }.match("200", null)?.details)
    }

    @Test fun periodChangeAndBalancesIncludeTheWholePostingExactlyOnce() {
        assertEquals(emptyList(), Ledger.validate(book))
        val posted = AccountActivity.postedChange(book, bank, today, day, null)
        assertEquals((-1_983_500).toBigInteger(), posted.knownMinor)
        assertEquals(1, posted.pendingCount)
        assertEquals(Ledger.balancesAsOf(book, today).getValue(bank.id).toBigInteger(),
            bank.openingMinor.toBigInteger() + posted.knownMinor)
        assertEquals((-1_500_000).toBigInteger(), AccountActivity.postedChange(book, credit, today, null, null).knownMinor)
        assertEquals(AccountNetChange(0.toBigInteger(), 0), AccountActivity.postedChange(book, bank, today, "2026-12-15", null))
        val after = AccountLedger.movementBalances(book, bank.id)
        assertEquals(2_396_500L, after.investments["buy"])
        assertEquals(after.investments["buy"], after.investments["sell"])
        assertEquals(2_416_500L, after.investments["div"])
        assertNull(after.investments["pending"])
        assertEquals(1_016_500L, after.transactions.values.elementAt(1))
        assertEquals(0L, LedgerInsights.totals(book.transactions.filter { it.date == day }).netMinor)
    }

    @Test fun equalDebitsAndCreditsAreRealZeroAndDollarsNeverReplaceCentsForExactMatching() {
        val sale = sell.copy(priceMinor = buy.priceMinor, shares = buy.shares, feeMinor = 0, taxMinor = 0)
        val zero = AccountActivity.bankLines(listOf(buy.copy(feeMinor = 0), sale), bank.id).single()
        assertNotNull(zero.match("", exact("0")))
        val partial = AccountActivity.bankLines(listOf(buy.copy(feeMinor = 3_560), sale), bank.id).single()
        assertNotNull(partial.match("36", null))
        assertNotNull(partial.match("35.60", exact("35.60")))
        assertNull(partial.match("", exact("36")))
    }
}
