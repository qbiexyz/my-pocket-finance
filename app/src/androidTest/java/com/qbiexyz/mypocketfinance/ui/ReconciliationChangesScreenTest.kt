package com.qbiexyz.mypocketfinance.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Rule
import org.junit.Test

class ReconciliationChangesScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun billContentsMatchStatementPeriodAndOpenTheSpecificRefund() {
        val bill = CardBill("card", "2026-10", "bank", "2026-09-15", "2026-10-15", "2026-10-25", 8_000)
        val charge = Transaction("buy", "2026-09-15", TransactionType.EXPENSE, "上月消費", 10_000,
            fromAccountId = "card", categoryId = "food")
        val refund = Transaction("refund", "2026-10-01", TransactionType.REFUND, "本期退款", 2_000,
            toAccountId = "card", categoryId = "food", refundedTransactionId = "buy")
        val next = charge.copy(id = "next", date = bill.closeDate)
        val ledger = LedgerSnapshot(
            accounts = listOf(Account("card", "刷卡", AccountKind.CREDIT), Account("bank", "銀行", AccountKind.BANK)),
            categories = listOf(Category("food", "飲食", "餐點")),
            transactions = listOf(charge, refund, next), planning = PlanningData(cardBills = listOf(bill)))
        val hidden = mutableStateOf(false)
        var selected: Pair<String, String>? = null
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides hidden.value) {
                    CardStatementSheet(ledger, "card", false, null, {}, {}, { _, _ -> }, { _, _ -> },
                        requestedMonth = bill.month, onStatementItem = { item, draft -> selected = item.id to draft.month })
                }
            }
        }
        compose.onNodeWithTag("bill-items").performScrollTo().performClick()
        compose.onNodeWithText("刷卡 100 · 退款 20").assertExists()
        compose.onNodeWithTag("bill-item-buy").assertTextContains("上月消費")
        compose.onNodeWithTag("bill-item-next").assertDoesNotExist()
        compose.runOnIdle { hidden.value = true }
        compose.onNodeWithText("刷卡 100 · 退款 20").assertDoesNotExist()
        compose.onNodeWithTag("bill-item-refund").assertTextContains("••••").performScrollTo().performClick()
        org.junit.Assert.assertEquals("refund" to bill.month, selected)
    }

    @Test fun aSubDollarMismatchDoesNotLookSettledAndRespectsPrivacy() {
        val account = Account("cash", "錢包", AccountKind.CASH, 1_003L)
        val snapshot = LedgerSnapshot(accounts = listOf(account))
        val hidden = mutableStateOf(false)
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides hidden.value) {
                    ReconciliationSheet(snapshot, account.id, false, null, {}, { _, _, _ -> }, {})
                }
            }
        }
        compose.onNodeWithTag("reconciliation-baseline").assert(hasAnyDescendant(hasText("NT$ 10")))
        compose.onNodeWithTag("reconciliation-actual").performScrollTo().performTextReplacement("10")
        compose.onNodeWithText("差額（實際 − 帳本）少不到 1 元").assertExists()
        compose.onNodeWithText("金額相符").assertDoesNotExist()
        compose.runOnIdle { hidden.value = true }
        compose.onNodeWithText("少不到 1 元", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("差額（實際 − 帳本）NT$ ••••").assertExists()
    }

    @Test fun expandableListShowsPostedUsCashOnceAndRespectsHiddenAmounts() {
        val account = Account("bank", "玉山證券", AccountKind.BANK, 1_000_000)
        val old = LedgerSnapshot(accounts = listOf(account))
        val checked = Planning.reconcile(old, "bank", account.openingMinor, Planning.fingerprint(old, "bank"))
        val posted = InvestmentEvent("fill", "2026-01-05", InvestmentKind.BUY, "AAPL", shares = 1, priceMinor = 10_000,
            bankAccountId = "bank", settlementDate = "2026-01-06", us = UsTradeDetails(settledTwdMinor = 311_215))
        val pending = posted.copy(id = "pending", symbol = "NVDA", us = UsTradeDetails())
        val snapshot = checked.copy(investments = listOf(posted, pending))
        val hidden = mutableStateOf(false)
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides hidden.value) {
                    ReconciliationSheet(snapshot, "bank", false, null, {}, { _, _, _ -> }, {})
                }
            }
        }
        compose.onNodeWithTag("reconciliation-changes").performScrollTo().performClick()
        val row = compose.onNodeWithTag("reconciliation-change-i:fill")
        row.performScrollTo().assert(hasAnyDescendant(hasText("AAPL　-3,112")))
        compose.onNodeWithTag("reconciliation-change-i:pending").assertDoesNotExist()
        compose.captureValidation("reconciliation-us-changes")
        compose.runOnIdle { hidden.value = true }
        row.assert(hasAnyDescendant(hasText("AAPL　••••")))
        compose.onNodeWithText("-3,112", substring = true).assertDoesNotExist()
    }
}
