package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import kotlin.test.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

class PendingSettlementsTest {
    private val friday = LocalDate.parse("2026-11-27")
    private val tuesday = "2026-12-01"
    private val buy = InvestmentEvent("buy", friday.toString(), InvestmentKind.BUY, "0050",
        shares = 7, priceMinor = 9570, feeMinor = 100, bankAccountId = "esun",
        settlementDate = tuesday, wholeDollarGross = true, autoSettlement = true)
    private val account = Account("esun", "玉山證券", AccountKind.BANK, openingMinor = 1_000_000)
    private fun snapshot(vararg trades: InvestmentEvent) = LedgerSnapshot(accounts = listOf(account), investments = trades.toList())

    @Test fun cashPreviewUsesSameRoundedAmountsAsPostedBalanceWithoutDebitingEarly() {
        val ledger = snapshot(buy)
        val before = Ledger.balancesAsOf(ledger, friday)
        val upcoming = pendingSettlements(ledger.investments, before, friday).getValue("esun").single()
        assertEquals(1_000_000L, before.getValue("esun"))
        assertEquals((-67_000L).toBigInteger(), upcoming.netMinor)
        assertEquals(933_000L.toBigInteger(), upcoming.balanceAfterMinor)
        val postedDate = LocalDate.parse(tuesday)
        val posted = Ledger.balancesAsOf(ledger, postedDate)
        assertEquals(posted.getValue("esun").toBigInteger(), upcoming.balanceAfterMinor)
        assertTrue(pendingSettlements(ledger.investments, posted, postedDate).isEmpty())
    }

    @Test fun netsOnlySameAccountAndSameSettlementDayThenCarriesBalanceForward() {
        val sell = buy.copy(id = "sell", kind = InvestmentKind.SELL, shares = 3, priceMinor = 10_000)
        val later = sell.copy(id = "late", settlementDate = "2026-12-02")
        val another = buy.copy(id = "other", bankAccountId = "second")
        val futureOrder = buy.copy(id = "future", date = "2026-11-30")
        val cash = buy.copy(id = "cash", bankAccountId = null, settlementDate = null, autoSettlement = false)
        val balances = mapOf("esun" to 20_000L, "second" to 90_000L)
        val days = pendingSettlements(listOf(later, another, buy, cash, futureOrder, sell), balances, friday)
        assertEquals(listOf(-37_100L, 29_900L), days.getValue("esun").map { it.netMinor.toLong() })
        assertEquals(listOf(-17_100L, 12_800L), days.getValue("esun").map { it.balanceAfterMinor.toLong() })
        assertEquals(23_000L.toBigInteger(), days.getValue("second").single().balanceAfterMinor)
        val zero = pendingSettlements(listOf(buy.copy(feeMinor = 0), buy.copy(id = "sell", kind = InvestmentKind.SELL, feeMinor = 0)), balances, friday)
        assertEquals(0L.toBigInteger(), zero.getValue("esun").single().netMinor)
    }

    @Test fun oldBackupKeepsItsDateAndManualProvenanceWhileNewBackupPreservesAutomaticSelection() {
        val manual = buy.copy(autoSettlement = false)
        val old = snapshot(manual).copy(schemaVersion = 7)
        val raw = LedgerJson.format.encodeToString(old)
        assertFalse("autoSettlement" in raw)
        assertEquals(manual, LedgerJson.format.decodeFromString<LedgerSnapshot>(raw).currentFormat().investments.single())
        val automatic = snapshot(buy)
        assertEquals(automatic, LedgerJson.format.decodeFromString<LedgerSnapshot>(LedgerJson.format.encodeToString(automatic)))
        val asOf = LocalDate.parse(tuesday)
        assertEquals(Planning.fingerprint(old, account.id, asOf), Planning.fingerprint(automatic, account.id, asOf))
        assertTrue(Ledger.validate(automatic.copy(schemaVersion = 7)).isNotEmpty())
        assertTrue(Ledger.validate(snapshot(buy.copy(settlementDate = null))).isNotEmpty())
    }
}
