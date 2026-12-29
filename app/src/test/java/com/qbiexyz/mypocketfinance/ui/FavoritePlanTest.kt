package com.qbiexyz.mypocketfinance.ui

import com.qbiexyz.mypocketfinance.core.*
import kotlin.test.*

class FavoritePlanTest {
    private val fixture = LedgerSnapshot(
        accounts = listOf(Account("bank", "銀行", AccountKind.BANK), Account("card", "信用卡", AccountKind.CREDIT),
            Account("cash", "現金", AccountKind.CASH), Account("old", "舊帳戶", AccountKind.BANK, archived = true)),
        categories = listOf(Category("meal", "飲食", "餐點"), Category("tea", "飲食", "茶"),
            Category("old", "舊分類", "茶", archived = true))
    )
    private val favorite = Favorite("food", "午餐", amountMinor = 12_000, fromAccountId = "cash", categoryId = "meal")
    private val form = ExpenseForm("85.25", "原草稿", "2026-10-01", "bank", "tea", "", false,
        false, emptyList(), false, false, false, null, false, true, true, categoryChosen = true)

    @Test fun sameKindKeepsManualFieldsAndMasksOnlyThePreview() {
        val plan = planFavorite(favorite, fixture, TransactionType.EXPENSE, form, null)
        assertEquals("85.25", plan.amount)
        assertEquals("tea", plan.category?.id)
        assertEquals("bank", plan.from?.id)
        assertEquals("支出 · 沿用 85.25 元 · 保留 飲食 · 茶 · 保留 銀行", plan.summary(Ledger::inputAmount))
        assertEquals("支出 · 沿用 •••• 元 · 保留 飲食 · 茶 · 保留 銀行", plan.summary { "••••" })
    }

    @Test fun oldTemplatesAndNameSuggestionsAreNotManualChoices() {
        val automatic = form.copy(categoryChosen = false, accountChosen = false, amountEntered = false)
        val plan = planFavorite(favorite, fixture, TransactionType.EXPENSE, automatic, null)
        assertEquals("meal", plan.category?.id)
        assertEquals("cash", plan.from?.id)
        assertEquals("120", plan.amount)
        val missing = planFavorite(favorite.copy(categoryId = "old", fromAccountId = "old"),
            fixture, TransactionType.EXPENSE, automatic, null)
        assertNull(missing.category)
        assertNull(missing.from)
        assertEquals("支出 · 120 元 · 待選分類 · 待選付款帳戶", missing.summary(Ledger::inputAmount))
    }

    @Test fun incompatibleKindDoesNotCarryOverAnAmountOrPayment() {
        val income = Favorite("pay", "薪資", TransactionType.INCOME, toAccountId = "cash")
        val plan = planFavorite(income, fixture, TransactionType.EXPENSE, form, null)
        assertEquals("", plan.amount)
        assertEquals("cash", plan.to?.id)
        assertNull(plan.from)
        assertNull(plan.category)
        val chosen = planFavorite(income, fixture, TransactionType.INCOME, form.copy(destinationChosen = true), "bank")
        assertEquals("bank", chosen.to?.id)
        assertEquals("85.25", chosen.amount)
    }

    @Test fun transferConflictRequiresChoosingTheUnselectedSide() {
        val transfer = Favorite("transfer", "轉帳", TransactionType.TRANSFER, fromAccountId = "cash", toAccountId = "bank")
        val source = planFavorite(transfer, fixture, TransactionType.TRANSFER, form, "cash")
        assertEquals("bank", source.from?.id)
        assertNull(source.to)
        val target = planFavorite(transfer, fixture, TransactionType.TRANSFER,
            form.copy(accountChosen = false, destinationChosen = true), "cash")
        assertNull(target.from)
        assertEquals("cash", target.to?.id)
    }
}
