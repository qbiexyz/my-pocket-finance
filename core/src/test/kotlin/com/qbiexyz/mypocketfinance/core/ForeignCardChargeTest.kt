package com.qbiexyz.mypocketfinance.core

import kotlin.test.*

class ForeignCardChargeTest {
    private val card = Account("card", "玉山信用卡", AccountKind.CREDIT)
    private val category = Category("meal", "飲食", "午餐")
    private val charge = ForeignCardCharge("JPY", 120000, referenceRate = "0.21", rateDate = "2026-10-02")
    private val tx = Transaction("meal", "2026-10-04", TransactionType.EXPENSE, "午餐", 25600, card.id, categoryId = category.id, foreignCard = charge)
    private val ledger = LedgerSnapshot(accounts = listOf(card), categories = listOf(category), transactions = listOf(tx))

    @Test fun oneLinePreservesCurrencyAndPrecision() {
        assertEquals(ForeignExpenseInput("午餐", ForeignCardCharge("JPY", 120000)), ForeignExpenseInput.parse("午餐 １２００ 日圓"))
        assertEquals("CNY", ForeignExpenseInput.parse("飲料 2.50人民幣")?.charge?.currency)
        assertEquals(325L, ForeignExpenseInput.parse("咖啡 3.25 USD")?.charge?.originalMinor)
        for (s in listOf("午餐 1.2 日幣", "午餐 0 美元", "午餐 -1 人民幣", "午餐 1,22 USD", "午餐 120", "退款 120 USD")) assertNull(ForeignExpenseInput.parse(s))
    }

    @Test fun confirmationReplacesEstimateAndKeepsSpendingMonth() {
        assertEquals(25600L, charge.estimateMinor())
        val final = tx.copy(amountMinor = 25900, foreignCard = charge.copy(confirmed = true, statementMonth = "2026-11"))
        val updated = ledger.copy(transactions = listOf(final))
        assertEquals(emptyList(), Ledger.validate(updated))
        assertEquals(25900, Ledger.monthSummary(updated, "2026-10").expenseMinor)
        assertEquals(25900, Ledger.balances(updated).getValue(card.id))
        assertEquals(updated, LedgerJson.format.decodeFromString<LedgerSnapshot>(LedgerJson.format.encodeToString(updated)))
        assertEquals(false, TransactionCopies.draft(final).foreignCard?.confirmed)
        assertNull(TransactionCopies.draft(final).foreignCard?.statementMonth)
    }

    @Test fun rejectsIncorrectAccountsAndLegacyPayloads() {
        assertTrue(Ledger.validate(ledger.copy(accounts = listOf(card.copy(kind = AccountKind.BANK)))).isNotEmpty())
        assertTrue(Ledger.validate(ledger.copy(schemaVersion = 9)).isNotEmpty())
        assertFailsWith<IllegalArgumentException> { ledger.copy(schemaVersion = 9).currentFormat() }
        assertFalse(charge.copy(referenceRate = "-2").valid())
        assertFalse(charge.copy(statementMonth = "2026-13").valid())
        assertFalse(charge.copy(currency = "TWD").valid())
    }
}
