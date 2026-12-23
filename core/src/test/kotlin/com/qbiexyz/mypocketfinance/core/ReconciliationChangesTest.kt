package com.qbiexyz.mypocketfinance.core

import java.time.LocalDate
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlin.test.*

class ReconciliationChangesTest {
    private val day = LocalDate.parse("2026-12-01")
    private val accounts = listOf(Account("bank", "玉山證券", AccountKind.BANK, 1_000_000),
        Account("other", "其他銀行", AccountKind.BANK), Account("card", "信用卡", AccountKind.CREDIT))
    private val base = LedgerSnapshot(accounts = accounts)
    private val transfer = Transaction("same", "2026-11-30", TransactionType.TRANSFER, "生活費", 20_000, "bank", "other")
    private val buy = InvestmentEvent("same", "2026-11-30", InvestmentKind.BUY, "0050", shares = 7,
        priceMinor = 9570, feeMinor = 100, bankAccountId = "bank", settlementDate = "2026-12-01", wholeDollarGross = true)
    private fun check(s: LedgerSnapshot, date: LocalDate = day): Reconciliation {
        val rows = ReconciliationChanges.capture(s, "bank", date)
        return Reconciliation("r", "bank", "${date}T02:00:00Z", rows.sumOf { it.amountMinor }, 0L,
            Planning.fingerprint(s, "bank", date), rows)
    }

    @Test fun newEditedRemovedAndBackdatedEntriesShareOneAccountStatement() {
        val old = base.copy(transactions = listOf(transfer), investments = listOf(buy))
        val saved = check(old, day.minusDays(1))
        val corrected = transfer.copy(date = "2026-11-28", amountMinor = 19_800)
        val backdated = Transaction("extra", "2026-11-20", TransactionType.INCOME, "補登", 10, toAccountId = "bank")
        val live = old.copy(transactions = listOf(corrected, backdated))
        val changes = ReconciliationChanges.since(live, saved, day)
        assertEquals(listOf("i:same", "t:same", "t:extra"), changes.map { it.entry.key })
        assertEquals(listOf(MovementChangeKind.ADDED, MovementChangeKind.CHANGED, MovementChangeKind.ADDED), changes.map { it.kind })
        assertEquals(listOf(-67_000L, -19_800L, 10L), changes.map { it.entry.amountMinor })
        assertEquals(-20_000L, changes[1].before!!.amountMinor)
        val deleted = ReconciliationChanges.since(base, saved, day).single()
        assertEquals(MovementChangeKind.REMOVED, deleted.kind)
        assertEquals(-20_000L, deleted.before?.amountMinor)
    }

    @Test fun pendingUsCashDoesNotPostOrStaleTheCheckAndConfirmationOnlyAppearsOnce() {
        val order = buy.copy(symbol = "AAPL", wholeDollarGross = false, feeMinor = 0, settlementDate = null, us = UsTradeDetails())
        val first = base.copy(investments = listOf(order))
        assertEquals(emptyList(), Ledger.validate(first))
        val previous = check(base)
        assertTrue(ReconciliationChanges.since(first, previous, day).isEmpty())
        assertEquals(previous.fingerprint, Planning.fingerprint(first, "bank", day))
        val final = first.copy(investments = listOf(order.copy(us = UsTradeDetails(settledTwdMinor = 99_900), settlementDate = "2026-12-01")))
        val posted = ReconciliationChanges.since(final, previous, day).single()
        assertEquals("2026-12-01", posted.entry.date)
        assertEquals(-99_900L, posted.entry.amountMinor)
        assertTrue(ReconciliationChanges.since(final, check(final), day).isEmpty())
    }

    @Test fun creditDebtDirectionsAndSplitAmountsMatchTheActualBalance() {
        val charge = Transaction("p", "2026-12-01", TransactionType.EXPENSE, "拆分", 3_000, fromAccountId = "card",
            splits = listOf(TransactionSplit("a", "f", 1_000), TransactionSplit("b", "g", 2_000)))
        val refund = Transaction("r", "2026-12-01", TransactionType.REFUND, "退貨", 300, toAccountId = "card",
            refundedTransactionId = charge.id, splits = listOf(TransactionSplit("a", "f", 300)))
        val payment = Transaction("c", "2026-12-01", TransactionType.REPAYMENT, "繳卡費", 2_000, "bank", "card")
        val s = base.copy(categories = listOf(Category("f", "食", "餐"), Category("g", "食", "飲")),
            transactions = listOf(charge, refund, payment, transfer))
        val card = ReconciliationChanges.capture(s, "card", day)
        assertEquals(Ledger.balancesAsOf(s, day).getValue("card"), card.sumOf { it.amountMinor })
        assertEquals(listOf(0L, 3_000L, -300L, -2_000L), card.map { it.amountMinor })
        assertEquals(listOf(1_000_000L, -2_000L, -20_000L), ReconciliationChanges.capture(s, "bank", day).map { it.amountMinor })
        assertEquals(20_000L, ReconciliationChanges.capture(s, "other", day).last().amountMinor)
    }

    @Test fun olderChecksExposeOnlyVerifiableTimesAndKeepOriginalFinancialHistory() {
        val previous = check(base).copy(movements = null)
        val before = transfer.copy(createdAt = "2026-12-01T01:00:00Z", updatedAt = "2026-12-01T01:00:00Z")
        val backdated = before.copy(id = "new", date = "2026-01-01", createdAt = "2026-12-01T03:00:00Z")
        val s = base.copy(transactions = listOf(before, backdated), investments = listOf(buy))
        assertEquals(listOf("t:new"), ReconciliationChanges.since(s, previous, day).map { it.entry.key })
        val checked = Planning.reconcile(s, "bank", 0, Planning.fingerprint(s, "bank"))
        val twice = Planning.reconcile(checked, "bank", 0, Planning.fingerprint(checked, "bank"))
        assertNull(twice.planning.reconciliations.first().movements)
        val latest = twice.planning.reconciliations.last()
        assertTrue(ReconciliationChanges.valid(latest))
        assertFalse(ReconciliationChanges.valid(latest.copy(ledgerBalanceMinor = 11L)))
        val restored = LedgerJson.format.decodeFromString<LedgerSnapshot>(LedgerJson.format.encodeToString(twice))
        assertEquals(twice.planning, restored.planning)
    }
}
