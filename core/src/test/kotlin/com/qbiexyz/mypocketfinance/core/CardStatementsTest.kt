package com.qbiexyz.mypocketfinance.core

import com.qbiexyz.mypocketfinance.backup.BackupCrypto
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.*

class CardStatementsTest {
    private val card = Account("card", "合成信用卡", AccountKind.CREDIT)
    private val bank = Account("bank", "合成扣款銀行", AccountKind.BANK, 1_000_000)
    private val setup = CardBillingSetup(card.id, bank.id, 20, 5)
    private val base = CardStatements.saveSetup(LedgerSnapshot(accounts = listOf(bank, card), categories = listOf(Category("food", "餐飲", "餐費"))), setup)
    private val bill = CardStatements.template(setup, YearMonth.of(2026, 11)).copy(actualMinor = 10_000)
    private val day = LocalDate.parse(bill.dueDate)
    private fun paying(id: String, amount: Long, date: String = bill.dueDate) =
        Transaction(id, date, TransactionType.REPAYMENT, "已手動繳款", amount, bank.id, card.id)
    private fun review(s: LedgerSnapshot, vararg ids: String) = CardPaymentReview(CardStatements.manualPayments(s, bill, day), ids.toList())

    @Test fun exactDebitTakesPriorityOverAnEarlierPartialAndConfirmationNeverRepostsIt() {
        val partial = paying("partial", 2_000L, bill.closeDate)
        val full = paying("full", bill.actualMinor)
        val saved = CardStatements.saveBill(base.copy(transactions = listOf(partial, full)), bill, null)
        val projection = CardStatements.projections(saved, day).single()
        assertEquals(listOf(full), projection.matched)
        assertEquals(0L, projection.remainingMinor)
        val cleared = CardStatements.confirm(saved, bill, review(saved, full.id), day)
        assertEquals(saved.transactions, cleared.transactions)
        assertEquals(listOf(full.id), cleared.planning.cardBills.single().repaymentIds)
    }

    @Test fun monthEndAndActualCyclePersistDespiteSettingsChanges() {
        val leap = CardStatements.template(setup.copy(closeDay = 31, debitDay = 10), YearMonth.of(2024, 2))
        assertEquals(listOf("2024-01-31", "2024-02-29", "2024-03-10"), listOf(leap.startDate, leap.closeDate, leap.dueDate))
        val saved = CardStatements.saveBill(base, bill.copy(dueDate = "2026-12-07"), null)
        assertEquals("2026-12-07", CardStatements.saveSetup(saved, setup.copy(debitDay = 10)).planning.cardBills.single().dueDate)
        assertFailsWith<IllegalArgumentException> { CardStatements.saveBill(saved, bill, null) }
        val next = CardStatements.template(setup, YearMonth.of(2026, 12))
        CardStatements.saveBill(saved, next.copy(startDate = bill.closeDate), null)
        assertFailsWith<IllegalArgumentException> { CardStatements.saveBill(saved, next.copy(startDate = "2026-11-19"), null) }
        assertFailsWith<IllegalArgumentException> { CardStatements.saveSetup(base, setup.copy(foreignFeeBps = 1001)) }
    }

    @Test fun statementEstimationsUseCardAndAssignedForeignMonthAndExcludeRepayments() {
        fun charge(id: String, date: String, amount: Long) =
            Transaction(id, date, TransactionType.EXPENSE, id, amount, card.id, categoryId = "food")
        val domestic = charge("meal", bill.startDate, 7_000)
        val movedIn = charge("foreign", "2026-10-19", 3_300).copy(foreignCard = ForeignCardCharge("USD", 100, statementMonth = bill.month))
        val movedOut = movedIn.copy(id = "next", date = bill.closeDate, foreignCard = movedIn.foreignCard!!.copy(statementMonth = "2026-12"))
        val refund = Transaction("refund", "2026-11-19", TransactionType.REFUND, "退款", 500, toAccountId = card.id, categoryId = "food", refundedTransactionId = domestic.id)
        val closingDay = charge("end", bill.closeDate, 5_000)
        val s = base.copy(transactions = listOf(domestic, movedIn, movedOut, refund, closingDay, paying("already", 30_000)))
        assertEquals(9_800.toBigInteger(), CardStatements.estimate(s, bill))
        assertTrue(CardStatements.includes(movedIn, bill))
        assertFalse(CardStatements.includes(movedOut, bill))
        assertFalse(CardStatements.includes(closingDay, bill))
    }

    @Test fun doubleConfirmationAndEncryptedRestoreReusePartialManualPaymentsExactlyOnce() {
        val manual = paying("partial", 2_000)
        val saved = CardStatements.saveBill(base.copy(transactions = listOf(manual)), bill, null)
        val approve = review(saved, manual.id)
        assertEquals(8_000.toBigInteger(), approve.remaining(bill.actualMinor))
        val once = CardStatements.confirm(saved, bill, approve, day)
        assertEquals(listOf(2_000L, 8_000L), once.transactions.map { it.amountMinor })
        assertEquals(990_000L, Ledger.balances(once).getValue(bank.id))
        assertEquals(-10_000L, Ledger.balances(once).getValue(card.id))
        assertEquals(0L, Ledger.monthSummary(once, bill.dueDate.take(7)).expenseMinor)
        val password = "synthetic-card-bill".toCharArray()
        val bytes = BackupCrypto.encrypt(LedgerJson.format.encodeToString(once).toByteArray(), password)
        val reopened = LedgerJson.format.decodeFromString<LedgerSnapshot>(BackupCrypto.decrypt(bytes, password).decodeToString())
        assertEquals(once, CardStatements.confirm(reopened, bill, approve, day))
        assertTrue(CardStatements.paymentsIntact(reopened, reopened.planning.cardBills.single()))
        val removed = Trash.delete(once, manual.id)
        assertFalse(CardStatements.paymentsIntact(removed, removed.planning.cardBills.single()))
        assertEquals(removed, CardStatements.confirm(removed, bill, approve, day))
    }

    @Test fun manualMatchesStaleViewsAndNotYetDebitedBillsAreGuarded() {
        val saved = CardStatements.saveBill(base, bill, null)
        assertFailsWith<IllegalArgumentException> { CardStatements.confirm(saved, bill, review(saved), day.minusDays(1)) }
        val manual = paying("matching", 10_000)
        val changed = saved.copy(transactions = listOf(manual))
        assertFailsWith<IllegalArgumentException> { CardStatements.confirm(changed, bill, review(saved), day) }
        assertFailsWith<IllegalArgumentException> { CardStatements.confirm(changed, bill, review(changed), day) }
        val settled = CardStatements.confirm(changed, bill, review(changed, manual.id), day)
        assertEquals(listOf(manual), settled.transactions)
        assertEquals(listOf(manual.id), settled.planning.cardBills.single().repaymentIds)
        assertTrue(CardStatements.manualPayments(settled, bill, day).isEmpty())
        val zero = bill.copy(actualMinor = 0)
        val free = CardStatements.confirm(CardStatements.saveBill(base, zero, null), zero, CardPaymentReview(emptyList(), emptyList()), day)
        assertTrue(free.transactions.isEmpty())
        assertTrue(free.planning.cardBills.single().confirmed)
    }
}
