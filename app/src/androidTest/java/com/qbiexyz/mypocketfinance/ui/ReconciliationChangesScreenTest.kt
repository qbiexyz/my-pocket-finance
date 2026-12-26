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
