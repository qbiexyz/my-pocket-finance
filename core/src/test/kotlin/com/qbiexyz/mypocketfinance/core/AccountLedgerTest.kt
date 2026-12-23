package com.qbiexyz.mypocketfinance.core

import kotlin.test.*

class AccountLedgerTest {
    private fun tx(id: String, day: Int, type: TransactionType, amount: Long, from: String? = null, to: String? = null, category: String? = null) =
        Transaction(id, "2026-10-0$day", type, id, amount, from, to, category, createdAt = "2026-10-01T00:00:00Z")
    private val base = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH, 100_000), Account("bank", "銀行", AccountKind.BANK, 200_000), Account("card", "卡", AccountKind.CREDIT)),
        categories = listOf(Category("a", "飲食", "餐點"), Category("b", "飲食", "飲料")),
        transactions = listOf(
            tx("income", 1, TransactionType.INCOME, 30_000, to = "cash"),
            tx("transfer", 2, TransactionType.TRANSFER, 20_000, "cash", "bank"),
            tx("split", 3, TransactionType.EXPENSE, 3_000, "bank").copy(splits = listOf(TransactionSplit("one", "a", 1_200), TransactionSplit("two", "b", 1_800))),
            tx("charge", 3, TransactionType.EXPENSE, 10_000, "card", category = "a"),
            tx("repay", 4, TransactionType.REPAYMENT, 4_000, "bank", "card"),
            tx("refund", 5, TransactionType.REFUND, 2_000, to = "card", category = "a").copy(refundedTransactionId = "charge"),
            tx("cash-refund", 6, TransactionType.REFUND, 500, to = "cash", category = "a").copy(refundedTransactionId = "charge")
        ),
        trash = listOf(DeletedTransaction(tx("deleted", 1, TransactionType.EXPENSE, 500, "cash", category = "a"), "2026-10-10T00:00:00Z"))
    )

    @Test fun runningBalancesUseExactAccountEffectsAndAgreeWithFinalBalances() {
        assertEquals(mapOf("income" to 130_000L, "transfer" to 110_000L, "cash-refund" to 110_500L), AccountLedger.balancesAfter(base, "cash"))
        assertEquals(mapOf("transfer" to 220_000L, "split" to 217_000L, "repay" to 213_000L), AccountLedger.balancesAfter(base, "bank"))
        assertEquals(mapOf("charge" to 10_000L, "repay" to 6_000L, "refund" to 4_000L), AccountLedger.balancesAfter(base, "card"))
        base.accounts.forEach { assertEquals(Ledger.balances(base).getValue(it.id), AccountLedger.balancesAfter(base, it.id).values.last()) }
    }

    @Test fun filteringAndSplitsDoNotResetHistoricalBalanceAndBackdatedEditsRecalculate() {
        val filter = TransactionFilter(type = TransactionType.EXPENSE, categoryIds = setOf("a"), accountIds = setOf("bank"), query = "split")
        val row = LedgerInsights.filter(base, filter).single()
        assertEquals(1_200L, LedgerInsights.totals(base, listOf(row), filter).expenseMinor)
        assertEquals(217_000L, AccountLedger.balancesAfter(base, "bank").getValue(row.id))
        val changed = base.copy(transactions = base.transactions.map { if (it.id == "transfer") it.copy(amountMinor = 25_000) else it })
        assertEquals(222_000L, AccountLedger.balancesAfter(changed, "bank").getValue("split"))
        assertEquals(218_000L, AccountLedger.balancesAfter(changed, "bank").getValue("repay"))
        assertEquals(200_000L, changed.accounts.single { it.id == "bank" }.openingMinor)
    }

    @Test fun sameDayOrderMatchesListEvenForEqualImportTimestampsAndDeletedRowsStayExcluded() {
        val a = tx("a", 1, TransactionType.EXPENSE, 300, "cash", category = "a")
        val b = a.copy(id = "b", amountMinor = 700)
        val earlier = a.copy(id = "z", amountMinor = 200, createdAt = "2026-09-30T00:00:00Z")
        val snapshot = base.copy(transactions = listOf(b, a, earlier))
        val running = AccountLedger.balancesAfter(snapshot, "cash")
        assertEquals(listOf("z", "a", "b"), running.keys.toList())
        assertEquals(listOf(99_800L, 99_500L, 98_800L), running.values.toList())
        assertEquals(running.keys.reversed(), LedgerInsights.filter(snapshot, TransactionFilter()).map { it.id })
        assertEquals(running, AccountLedger.balancesAfter(snapshot.copy(transactions = snapshot.transactions.reversed()), "cash"))
    }

    @Test fun archivedAccountsOverpaymentAndEmptyAccountsRemainSupported() {
        val snapshot = base.copy(accounts = base.accounts.map { if (it.id == "card") it.copy(openingMinor = -20_000, archived = true) else it } + Account("empty", "空帳戶", AccountKind.BANK, 100))
        assertEquals(-16_000L, AccountLedger.balancesAfter(snapshot, "card").values.last())
        assertTrue(AccountLedger.balancesAfter(snapshot, "empty").isEmpty())
        assertFailsWith<IllegalArgumentException> { AccountLedger.balancesAfter(snapshot, "missing") }
    }

    @Test fun chronologicalOverflowIsReportedInsteadOfWrappingOrReturningPartialValues() {
        val snapshot = base.copy(accounts = listOf(Account("cash", "現金", AccountKind.CASH, Long.MAX_VALUE - 1)), transactions = listOf(
            tx("later-expense", 2, TransactionType.EXPENSE, 2, "cash", category = "a"),
            tx("early-income", 1, TransactionType.INCOME, 2, to = "cash")
        ), trash = emptyList())
        assertTrue(Ledger.validate(snapshot).isEmpty())
        assertFailsWith<IllegalArgumentException> { AccountLedger.balancesAfter(snapshot, "cash") }
    }
}
