package com.qbiexyz.mypocketfinance.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LedgerTest {
    private val cash = Account("cash", "現金", AccountKind.CASH, 10_000)
    private val bank = Account("bank", "銀行", AccountKind.BANK, 1_000_000)
    private val card = Account("card", "信用卡", AccountKind.CREDIT, 200_000)
    private val food = Category("food", "生活", "餐飲")
    private val travel = Category("travel", "交通", "捷運")
    private val base = LedgerSnapshot(accounts = listOf(cash, bank, card), categories = listOf(food, travel))

    private fun expense(
        id: String = "expense", amount: Long = 2_500, from: String = "cash", date: String = "2026-10-14"
    ) = Transaction(id, date, TransactionType.EXPENSE, "午餐", amount, fromAccountId = from, categoryId = "food")

    private val entries get() = listOf(
        Transaction("income", "2026-10-01", TransactionType.INCOME, "薪資", 500_000, toAccountId = "bank"),
        expense(),
        expense("card-spend", 30_000, "card"),
        Transaction("transfer", "2026-10-14", TransactionType.TRANSFER, "提款", 50_000, "bank", "cash"),
        Transaction("repayment", "2026-10-14", TransactionType.REPAYMENT, "繳卡費", 100_000, "bank", "card")
    )

    @Test fun `all transaction types update balances without double counting transfers or repayments`() {
        val snapshot = base.copy(transactions = entries)
        assertEquals(emptyList(), Ledger.validate(snapshot))
        assertEquals(mapOf("cash" to 57_500L, "bank" to 1_350_000L, "card" to 130_000L), Ledger.balances(snapshot))
        assertEquals(MonthSummary(500_000, 32_500, mapOf("food" to 32_500L)), Ledger.monthSummary(snapshot, "2026-10"))
    }

    @Test fun `credit opening debt and overpayment are preserved`() {
        assertEquals(200_000L, Ledger.balances(base).getValue("card"))
        val repayment = Transaction("repay", "2026-10-14", TransactionType.REPAYMENT, "還款", 210_000, "bank", "card")
        assertEquals(-10_000L, Ledger.balances(base.copy(transactions = listOf(repayment))).getValue("card"))
    }

    @Test fun `editing and deleting recompute balances from unchanged opening amounts`() {
        val original = base.copy(transactions = entries)
        val edited = original.copy(transactions = original.transactions.map { if (it.id == "expense") it.copy(amountMinor = 4_000) else it })
        val deleted = edited.copy(transactions = edited.transactions.filterNot { it.id == "card-spend" })
        assertEquals(56_000L, Ledger.balances(edited).getValue("cash"))
        assertEquals(100_000L, Ledger.balances(deleted).getValue("card"))
        assertEquals(base.accounts, deleted.accounts)
        assertEquals(4_000L, Ledger.monthSummary(deleted, "2026-10").expenseMinor)
    }

    @Test fun `month summaries isolate months and aggregate classification`() {
        val snapshot = base.copy(transactions = listOf(
            expense("september", 4_000, date = "2026-09-30"),
            expense("october", 2_001),
            expense("subway", 500).copy(categoryId = "travel")
        ))
        assertEquals(MonthSummary(0, 2_501, mapOf("food" to 2_001L, "travel" to 500L)), Ledger.monthSummary(snapshot, "2026-10"))
        assertEquals(MonthSummary(0, 0, emptyMap()), Ledger.monthSummary(snapshot, "2026-11"))
        assertFailsWith<IllegalArgumentException> { Ledger.monthSummary(snapshot, "2026-13") }
        assertFailsWith<IllegalArgumentException> { Ledger.monthSummary(snapshot, "2026-1") }
    }

    @Test fun `invalid directions and account kinds are rejected`() {
        val invalid = listOf(
            Transaction("same", "2026-10-14", TransactionType.TRANSFER, "同帳", 1, "bank", "bank"),
            Transaction("credit-transfer", "2026-10-14", TransactionType.TRANSFER, "轉卡", 1, "bank", "card"),
            Transaction("credit-source", "2026-10-14", TransactionType.REPAYMENT, "還款", 1, "card", "bank"),
            Transaction("wrong-repayment", "2026-10-14", TransactionType.REPAYMENT, "还款", 1, "cash", "bank"),
            Transaction("credit-income", "2026-10-14", TransactionType.INCOME, "收入", 1, toAccountId = "card"),
            Transaction("income-source", "2026-10-14", TransactionType.INCOME, "收入", 1, "cash", "bank"),
            Transaction("missing-income", "2026-10-14", TransactionType.INCOME, "收入", 1),
            Transaction("missing-transfer", "2026-10-14", TransactionType.TRANSFER, "轉帳", 1, "cash"),
            Transaction("missing-repayment", "2026-10-14", TransactionType.REPAYMENT, "還款", 1, toAccountId = "card"),
            expense().copy(fromAccountId = null),
            expense().copy(toAccountId = "bank"),
            expense().copy(fromAccountId = "missing")
        )
        invalid.forEach { transaction ->
            val snapshot = base.copy(transactions = listOf(transaction))
            assertFalse(Ledger.validate(snapshot).isEmpty(), transaction.id)
            assertFailsWith<IllegalArgumentException>(transaction.id) { Ledger.balances(snapshot) }
        }
    }

    @Test fun `categories must exist and expense categories must be specified`() {
        listOf(expense().copy(categoryId = null), expense().copy(categoryId = "missing")).forEach {
            assertTrue(Ledger.validate(base.copy(transactions = listOf(it))).any { message -> "分類" in message })
        }
        val income = Transaction("income", "2026-10-14", TransactionType.INCOME, "薪資", 1, toAccountId = "bank", categoryId = "food")
        assertTrue(Ledger.validate(base.copy(transactions = listOf(income))).any { "分類" in it })
    }

    @Test fun `duplicate or blank identifiers are rejected within each collection`() {
        val favorite = Favorite("favorite", "午餐", fromAccountId = "cash", categoryId = "food")
        val invalid = listOf(
            base.copy(accounts = base.accounts + cash),
            base.copy(categories = base.categories + food),
            base.copy(transactions = listOf(expense(), expense())),
            base.copy(favorites = listOf(favorite, favorite)),
            base.copy(accounts = listOf(cash.copy(id = " "))),
            base.copy(categories = listOf(food.copy(id = ""))),
            base.copy(transactions = listOf(expense(id = ""))),
            base.copy(favorites = listOf(favorite.copy(id = "")))
        )
        invalid.forEach { assertTrue(Ledger.validate(it).any { message -> "ID" in message }) }
    }

    @Test fun `historical archived references are accepted and opening balances are not reset`() {
        val snapshot = base.copy(
            accounts = base.accounts.map { it.copy(archived = true) },
            categories = base.categories.map { it.copy(archived = true) },
            transactions = entries
        )
        assertEquals(emptyList(), Ledger.validate(snapshot))
        assertEquals(130_000L, Ledger.balances(snapshot).getValue("card"))
    }

    @Test fun `dates currency title and transaction amounts are checked strictly`() {
        val invalid = listOf(
            expense().copy(date = "2026-02-29"), expense().copy(date = "2026-2-01"),
            expense().copy(date = "0000-01-01"), expense().copy(date = "2026-10-14T12:00:00Z"),
            expense().copy(currency = "USD"), expense().copy(title = " \t"),
            expense(amount = 0), expense(amount = -1)
        )
        invalid.forEach { assertFalse(Ledger.validate(base.copy(transactions = listOf(it))).isEmpty(), it.toString()) }
        assertEquals(emptyList(), Ledger.validate(base.copy(transactions = listOf(expense(date = "2024-02-29")))))
        assertFalse(Ledger.validate(base.copy(schemaVersion = CURRENT_LEDGER_VERSION + 1)).isEmpty())
        assertFalse(Ledger.validate(base.copy(accounts = listOf(cash.copy(name = "")))).isEmpty())
        assertFalse(Ledger.validate(base.copy(categories = listOf(food.copy(major = "")))).isEmpty())
    }

    @Test fun `favorites may be incomplete but supplied references and amounts must be valid`() {
        assertEquals(emptyList(), Ledger.validate(base.copy(favorites = listOf(Favorite("favorite", "午餐")))))
        val favorite = Favorite("favorite", "午餐", amountMinor = 5_000, fromAccountId = "cash", categoryId = "food")
        assertEquals(emptyList(), Ledger.validate(base.copy(favorites = listOf(favorite))))
        val invalid = listOf(
            favorite.copy(title = ""), favorite.copy(amountMinor = 0), favorite.copy(amountMinor = -1),
            favorite.copy(fromAccountId = "missing"), favorite.copy(categoryId = "missing"),
            favorite.copy(toAccountId = "bank"),
            Favorite("transfer", "轉帳", type = TransactionType.TRANSFER, fromAccountId = "card"),
            Favorite("repay", "還款", type = TransactionType.REPAYMENT, toAccountId = "cash")
        )
        invalid.forEach { assertFalse(Ledger.validate(base.copy(favorites = listOf(it))).isEmpty(), it.toString()) }
    }

    @Test fun `decimal conversion is exact across Long boundaries`() {
        assertEquals(10L, Ledger.parseAmount("0.10"))
        assertEquals(29L, Ledger.parseAmount("0.29"))
        assertEquals(-2_301L, Ledger.parseAmount(" -23.01 "))
        assertEquals(100L, Ledger.parseAmount("+1"))
        assertEquals("0.00", Ledger.formatAmount(0))
        assertEquals("-0.01", Ledger.formatAmount(-1))
        listOf(0L, 1L, -1L, 100L, Long.MIN_VALUE, Long.MAX_VALUE).forEach {
            assertEquals(it, Ledger.parseAmount(Ledger.formatAmount(it)))
        }
        listOf("", "1.234", "1e3", "NaN", "1,000", "1.", "--1", "92233720368547758.08", "-92233720368547758.09").forEach {
            assertFailsWith<IllegalArgumentException>(it) { Ledger.parseAmount(it) }
        }
    }

    @Test fun `balance overflow fails instead of wrapping`() {
        val snapshot = base.copy(
            accounts = listOf(bank.copy(openingMinor = Long.MAX_VALUE)),
            transactions = listOf(Transaction("income", "2026-10-14", TransactionType.INCOME, "收入", 1, toAccountId = "bank"))
        )
        assertTrue(Ledger.validate(snapshot).any { "範圍" in it })
        assertFailsWith<IllegalArgumentException> { Ledger.balances(snapshot) }
        val underflow = base.copy(accounts = listOf(cash.copy(openingMinor = Long.MIN_VALUE)), transactions = listOf(expense(amount = 1)))
        assertTrue(Ledger.validate(underflow).any { "範圍" in it })
    }

    @Test fun `monthly aggregate overflow is detected even when individual balances fit`() {
        val snapshot = base.copy(
            accounts = listOf(card.copy(openingMinor = 0), card.copy(id = "second-card", openingMinor = 0)),
            transactions = listOf(expense("first", Long.MAX_VALUE, "card"), expense("second", 1, "second-card"))
        )
        assertTrue(Ledger.validate(snapshot).any { "範圍" in it })
        assertFailsWith<IllegalArgumentException> { Ledger.monthSummary(snapshot, "2026-10") }
    }

    @Test fun `snapshot read-back ignores order and export time but checks every persisted field`() {
        val expected = base.copy(transactions = entries, favorites = listOf(Favorite("fav", "午餐")))
        val same = expected.copy(exportedAt = "2030-01-01T00:00:00Z", accounts = expected.accounts.reversed(), transactions = expected.transactions.reversed())
        assertEquals(emptyList(), SnapshotChecks.compare(expected, same))
        assertFalse(SnapshotChecks.compare(expected, expected.copy(transactions = entries.dropLast(1))).isEmpty())
        val changed = expected.copy(transactions = expected.transactions.map { if (it.id == "expense") it.copy(amountMinor = 2_501) else it })
        val messages = SnapshotChecks.compare(expected, changed)
        assertTrue(messages.any { "expense 欄位" in it })
        assertTrue(messages.any { "帳戶餘額" in it })
        assertTrue(messages.any { "月收支" in it })
        assertFalse(SnapshotChecks.compare(expected, expected.copy(accounts = expected.accounts.map { it.copy(openingMinor = 0) })).isEmpty())
        assertFalse(SnapshotChecks.compare(expected, expected.copy(favorites = emptyList())).isEmpty())
        assertFalse(SnapshotChecks.compare(expected, expected.copy(transactions = expected.transactions.map { it.copy(note = "changed") })).isEmpty())
    }
}
