package com.qbiexyz.mypocketfinance.ui

import com.qbiexyz.mypocketfinance.core.Transaction
import com.qbiexyz.mypocketfinance.core.TransactionSplit
import com.qbiexyz.mypocketfinance.core.TransactionType
import kotlin.test.*

class EntryDefaultsTest {
    private val original = EntryDefaults(null, false, "cash")
    private val breakfast = EntryDefaults("meal", true, "card")

    @Test fun nameMappingsAffectOnlyUnchosenFields() {
        assertEquals(breakfast, resolveEntryDefaults(original, "meal", "card", keepAccount = false))
        assertEquals(original, resolveEntryDefaults(breakfast, null, "cash", keepAccount = false))
        assertEquals(EntryDefaults("meal", true, "cash"),
            resolveEntryDefaults(original, "meal", "card", keepAccount = true))
        val manual = EntryDefaults("transport", false, "bank")
        assertEquals(manual, resolveEntryDefaults(manual, "meal", "card", keepAccount = true))
        assertEquals(manual.copy(account = "card"), resolveEntryDefaults(manual, "meal", "card", keepAccount = false))
    }

    @Test fun unavailableMappedAccountStaysBlankAndManualAccountStillWins() {
        assertNull(resolveEntryDefaults(original, "meal", null, keepAccount = false).account)
        assertEquals("cash", resolveEntryDefaults(original, "meal", null, keepAccount = true).account)
    }

    @Test fun historyTemplatesOnlyAcceptRepresentableIncomeAndExpenses() {
        val tx = Transaction("a", "2026-12-24", TransactionType.EXPENSE, "早餐", 8_500L, "cash", categoryId = "meal")
        assertTrue(canSaveTemplate(tx))
        assertTrue(canSaveTemplate(tx.copy(type = TransactionType.INCOME, toAccountId = "bank", fromAccountId = null)))
        assertFalse(canSaveTemplate(tx.copy(type = TransactionType.REPAYMENT)))
        assertFalse(canSaveTemplate(tx.copy(type = TransactionType.TRANSFER)))
        assertFalse(canSaveTemplate(tx.copy(type = TransactionType.REFUND)))
        assertFalse(canSaveTemplate(tx.copy(currency = "USD")))
        assertFalse(canSaveTemplate(tx.copy(splits = listOf(TransactionSplit("a", "meal", 8_500L)))))
    }

    @Test fun normalizedValuesIgnoreFormattingButKeepPaymentChoiceAndNotes() {
        val draft = EntryDraft(TransactionType.EXPENSE, "85", "早餐", "2026-12-24", "bank", null,
            "meal", "", false, emptyList(), false)
        assertEquals(draft.normalized(), draft.copy(amount = "85.00", title = "早餐 ").normalized())
        assertNotEquals(draft.normalized(), draft.copy(from = "card").normalized())
        assertNotEquals(draft.normalized(), draft.copy(note = "外帶").normalized())
        assertFailsWith<IllegalArgumentException> { draft.copy(from = null).checkField(3, false) }
        assertNull(draft.copy(date = null, amount = "").checkedAmount())
    }
}
