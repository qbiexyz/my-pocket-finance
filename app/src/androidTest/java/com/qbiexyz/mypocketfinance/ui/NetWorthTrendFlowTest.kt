package com.qbiexyz.mypocketfinance.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.qbiexyz.mypocketfinance.core.*
import java.time.YearMonth
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class NetWorthTrendFlowTest {
    @get:Rule val compose = createComposeRule()

    @Test fun estimateRoundsToTheNearestDollarWithoutChangingAmounts() {
        assertEquals("1,234", estimatedTwd(123_449.toBigInteger()))
        assertEquals("1,235", estimatedTwd(123_450.toBigInteger()))
        assertEquals("-1,235", estimatedTwd((-123_450).toBigInteger()))
        assertEquals("0", estimatedTwd((-49).toBigInteger()))
        assertEquals("1,235", money(123_456L))
        assertEquals("1,234.56", exactMoney(123_456L))
    }

    @Test fun accountSummaryOpensTrendChangesMonthRangeAndMasksHistory() {
        val month = YearMonth.now(ZoneId.of("Asia/Taipei"))
        val oldest = month.minusMonths(9)
        val latest = month.minusMonths(1).atEndOfMonth()
        val bank = Account("bank", "趨勢測試帳戶", AccountKind.BANK)
        val data = LedgerSnapshot(accounts = listOf(bank), transactions = listOf(
            Transaction("start", oldest.atDay(1).toString(), TransactionType.INCOME, "收入", 123_456, toAccountId = bank.id)))
        var hidden by mutableStateOf(false)
        compose.setContent {
            PocketFinanceTheme { CompositionLocalProvider(LocalAmountsHidden provides hidden) {
                Surface { AccountsScreen(data, {}, {}, {}) }
            } }
        }
        compose.onNodeWithTag("today-worth").assertTextContains("NT$ 1,235")
        compose.onNodeWithTag("current-assets").assert(hasAnyDescendant(hasText("NT$ 1,235")))
        compose.onNodeWithTag("assets-details").performClick()
        compose.onNodeWithTag("open-net-worth").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("net-worth-line").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("today-worth-breakdown").assert(hasAnyDescendant(hasText("NT$ 1,235")))
            .assert(hasAnyDescendant(hasText("1,235")))
        compose.onNodeWithTag("net-worth-$latest").assert(hasAnyDescendant(hasText("NT$ 1,235")))
        compose.onNodeWithTag("net-worth-${oldest.atEndOfMonth()}").assertDoesNotExist()
        compose.onNodeWithTag("net-worth-period-12").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("net-worth-${oldest.atEndOfMonth()}").fetchSemanticsNodes().isNotEmpty() }
        compose.captureValidation("month-end-net-worth")
        compose.runOnIdle { hidden = true }
        compose.onNodeWithTag("net-worth-line").assertDoesNotExist()
        compose.onNodeWithTag("today-worth-breakdown").assert(hasAnyDescendant(hasText("••••")))
        compose.onAllNodesWithText("1,235", substring = true, useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithTag("net-worth-$latest").assert(hasAnyDescendant(hasText("••••")))
        compose.onAllNodesWithText("NT$ 1,235", useUnmergedTree = true).assertCountEquals(0)
    }
}
