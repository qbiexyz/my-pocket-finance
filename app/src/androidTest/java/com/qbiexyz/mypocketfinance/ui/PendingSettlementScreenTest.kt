package com.qbiexyz.mypocketfinance.ui

import android.text.format.DateFormat
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.format.DateTimeFormatter

class PendingSettlementScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun accountReconcilesMultipleUsFillsWithOneDateAndLeavesBlankRowsPending() {
        val day = today()
        val estimate = day.minusDays(1)
        val cashDate = estimate.toString()
        val actualDate = if (estimate.dayOfMonth == 1) estimate.plusDays(1) else estimate.minusDays(1)
        val pending = InvestmentEvent("fill", day.minusDays(3).toString(), InvestmentKind.BUY, "VOO", shares = 2,
            priceMinor = 15_000, bankAccountId = "esun", settlementDate = cashDate, us = UsTradeDetails())
        val previous = pending.copy(id = "prior", symbol = "NVDA", date = day.minusDays(10).toString(),
            settlementDate = day.minusDays(8).toString(), shares = 1, us = UsTradeDetails(settledTwdMinor = 100_000L))
        val sale = pending.copy(id = "sale", symbol = "NVDA", shares = 1, kind = InvestmentKind.SELL)
        val blank = pending.copy(id = "blank", symbol = "AAPL", settlementDate = null)
        val booked = pending.copy(id = "tw", symbol = "0050", us = null, settlementDate = day.plusDays(1).toString())
        val snapshot = mutableStateOf(LedgerSnapshot(accounts = listOf(Account("esun", "玉山證券", AccountKind.BANK, 2_000_000)),
            investments = listOf(previous, pending, booked, sale, blank)))
        val opened = mutableStateOf<String?>(null)
        compose.setContent {
            PocketFinanceTheme {
                AccountsScreen(snapshot.value, {}, {}, {}, onConfirmSettlements = { opened.value = it })
                opened.value?.let { accountId ->
                    UsSettlementSheet(snapshot.value, accountId, day, false, null, { opened.value = null }) { fills ->
                        snapshot.value = confirmUsSettlements(snapshot.value, fills)
                    }
                }
            }
        }
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("account-card-esun"))
        compose.onNodeWithText("交割後預估 待確認台幣款項", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("confirm-settlements-esun").performScrollTo().performClick()
        compose.onNodeWithText("核對美股交割", substring = false).assertExists()
        compose.onNodeWithTag("us-settlement-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("us-settlement-date-$cashDate").performScrollTo().performClick()
        val locale = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.locales[0]
        val spoken = actualDate.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "yMMMMEEEEd"), locale))
        compose.onNode(hasClickAction() and (hasText(actualDate.dayOfMonth.toString())
            or hasText(spoken, substring = true) or hasContentDescription(spoken, substring = true))).performClick()
        compose.onNodeWithText("確認").performClick()
        compose.onNodeWithTag("us-settlement-date-$cashDate").assertTextContains(actualDate.toString(), substring = true)
        compose.onNodeWithTag("us-settlement-amount-fill").performScrollTo().performTextReplacement("9600")
        compose.onNodeWithTag("us-settlement-amount-sale").performScrollTo().performTextReplacement("4200")
        compose.captureValidation("us-settlement-confirmation")
        compose.onNodeWithTag("us-settlement-confirm").assertTextContains("確認 2 筆").performClick()
        compose.onNodeWithTag("us-settlement-amount-fill").assertDoesNotExist()
        compose.onNodeWithTag("us-settlement-amount-blank").assertExists()
        compose.onNodeWithTag("us-settlement-confirm").assertIsNotEnabled()
        compose.runOnIdle {
            val result = snapshot.value.investments.associateBy { it.id }
            assertEquals(actualDate.toString(), result.getValue(pending.id).settlementDate)
            assertEquals(actualDate.toString(), result.getValue(sale.id).settlementDate)
            assertEquals(960_000L, result.getValue(pending.id).us?.settledTwdMinor)
            assertEquals(420_000L, result.getValue(sale.id).us?.settledTwdMinor)
            assertEquals(blank, result.getValue(blank.id))
            assertEquals(booked, result.getValue(booked.id))
        }
    }

    @Test fun accountShowsNextNetDebitAndExpandableFutureBalanceWithPrivacy() {
        val today = today()
        val next = today.plusDays(2).toString()
        val buy = InvestmentEvent("b", today.toString(), InvestmentKind.BUY, "0050", shares = 7,
            priceMinor = 9570, feeMinor = 100, bankAccountId = "esun", settlementDate = next, wholeDollarGross = true)
        val sale = buy.copy(id = "s", kind = InvestmentKind.SELL, shares = 2, priceMinor = 10_000,
            settlementDate = today.plusDays(3).toString())
        val snapshot = LedgerSnapshot(accounts = listOf(Account("esun", "玉山證券", AccountKind.BANK, 1_000_000)),
            investments = listOf(buy, sale))
        val hidden = mutableStateOf(false)
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides hidden.value) {
                    AccountsScreen(snapshot, {}, {}, {})
                }
            }
        }
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("account-card-esun"))
        compose.onNodeWithText("待扣 670 元", substring = true, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("交割後預估 9,330 元", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("accounts-group-SETTLEMENT"))
        val group = compose.onNodeWithTag("accounts-group-SETTLEMENT")
        group.performScrollTo().performClick()
        compose.onNodeWithTag("account-card-esun").assertDoesNotExist()
        group.assertTextContains("NT$ 10,000", substring = true)
        compose.runOnIdle { hidden.value = true }
        group.assertTextContains("投資交割戶（1）")
        compose.runOnIdle { hidden.value = false }
        group.performClick()
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("account-card-esun"))
        compose.onNodeWithTag("pending-more-esun").performScrollTo().performClick()
        compose.onNodeWithText("交割後預估 9,529 元", useUnmergedTree = true).assertExists()
        compose.captureValidation("esun-pending-settlements")
        compose.runOnIdle { hidden.value = true }
        compose.onNodeWithText("9,529", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("670", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }
}
