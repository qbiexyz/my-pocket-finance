package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class FinanceReviewPanelTest {
    @get:Rule val compose = createComposeRule()
    private val sunday = LocalDate.of(2026, 12, 27)
    private val snapshot = LedgerSnapshot(
        accounts = listOf(Account("b", "測試銀行", AccountKind.BANK, 500_000)),
        categories = listOf(Category("meal", "飲食", "午餐")),
        transactions = listOf(
            Transaction("sun", "2026-12-27", TransactionType.EXPENSE, "週日午餐", 10049, fromAccountId = "b", categoryId = "meal"),
            Transaction("mon", "2026-12-28", TransactionType.EXPENSE, "週一午餐", 12050, fromAccountId = "b", categoryId = "meal")),
        investments = listOf(InvestmentEvent("trade", "2026-12-24", InvestmentKind.BUY, "0050", shares = 1,
            priceMinor = 5873, bankAccountId = "b", settlementDate = "2026-12-28"))
    )

    private fun waitForTag(tag: String) {
        compose.waitUntil(10000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun historicalPeriodStartsWithOnlyThatPeriodsTransactionsAndRespectsPrivacy() {
        val november = java.time.YearMonth.of(2026, 11)
        val archive = snapshot.copy(transactions = snapshot.transactions +
            snapshot.transactions.first().copy(id = "nov", date = "2026-11-03", title = "十一月早餐"))
        var selected = ""
        var hidden by mutableStateOf(false)
        compose.setContent {
            PocketFinanceTheme { Surface { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                CompositionLocalProvider(LocalAmountsHidden provides hidden) {
                    FinanceReviewPanel(archive, sunday, null, 500_000,
                        { selected = it.id }, {}, {}, {}, reviewPeriod = MonthRange(november))
                }
            } } }
        }
        waitForTag("review-period-summary")
        compose.onNodeWithText("2026-11-01 ～ 2026-11-30").assertExists()
        compose.onNodeWithTag("review-today").assertDoesNotExist()
        compose.onNodeWithTag("review-forecast").assertDoesNotExist()
        compose.onNodeWithTag("review-period-sources").performScrollTo().performClick()
        compose.onNodeWithTag("period-tx-nov").performScrollTo().performClick()
        assertEquals("nov", selected)
        compose.onNodeWithTag("period-tx-sun").assertDoesNotExist()
        compose.runOnIdle { hidden = true }
        compose.onNodeWithTag("review-period-summary").assertDoesNotExist()
        compose.onNodeWithText("十一月早餐", substring = true).assertDoesNotExist()
        compose.runOnIdle { hidden = false }
        compose.onNodeWithTag("review-current").performScrollTo().performClick()
        waitForTag("review-today")
        compose.onNodeWithTag("review-period-summary").assertDoesNotExist()
    }

    @Test fun pinnedWeekStaysOnSundayAfterMidnightAndOpensSourcesAndCurrentWeek() {
        var today by mutableStateOf(sunday)
        var selected = ""
        var hidden by mutableStateOf(false)
        compose.setContent {
            PocketFinanceTheme { Surface { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                CompositionLocalProvider(LocalAmountsHidden provides hidden) {
                    FinanceReviewPanel(snapshot, today, "2026-12-21", 500_000,
                        { selected = it.id }, { selected = it }, { selected = "forecast" }, {}, onInvestmentEvent = { selected = it })
                }
            } } }
        }
        waitForTag("advisor-weekly-result")
        compose.onNodeWithTag("advisor-weekly-result").assertTextContains("本週淨支出 100")
        compose.onNodeWithTag("review-week-period").assertTextContains("截至", substring = true)
        compose.runOnIdle { today = sunday.plusDays(1) }
        waitForTag("advisor-weekly-result")
        compose.onNodeWithTag("advisor-weekly-result").assertTextContains("上週淨支出 100")
        compose.onNodeWithTag("review-week-period").assertTextContains("2026-12-21 ～ 2026-12-27")
        compose.onNodeWithTag("advisor-sources").performScrollTo().performClick()
        compose.onNodeWithTag("advisor-tx-sun").performScrollTo().performClick()
        assertEquals("sun", selected)
        compose.onNodeWithTag("advisor-tx-mon").assertDoesNotExist()
        waitForTag("review-investment-details")
        compose.onNodeWithTag("review-investment-details").performScrollTo().performClick()
        compose.onNodeWithTag("review-investment-trade").performScrollTo().performClick()
        assertEquals("trade", selected)
        compose.onNodeWithTag("review-forecast").performScrollTo().performClick()
        assertEquals("forecast", selected)
        compose.onNodeWithTag("review-this-week").performScrollTo().performClick()
        waitForTag("review-top-mon")
        compose.onNodeWithTag("highlight-largest").performScrollTo().performClick()
        assertEquals("mon", selected)
        compose.onNodeWithTag("highlight-sources").performScrollTo().performClick()
        compose.onNodeWithTag("highlight-tx-mon").performScrollTo().assertExists()
        compose.onNodeWithTag("highlight-tx-sun").assertDoesNotExist()
        compose.onNodeWithTag("advisor-weekly-result").assertTextContains("本週淨支出 121")
        compose.onNodeWithTag("review-top-mon").performScrollTo().performClick()
        assertEquals("mon", selected)
        compose.runOnIdle { hidden = true }
        compose.onNodeWithTag("advisor-weekly-result").assertDoesNotExist()
        compose.onNodeWithTag("review-investments").assertDoesNotExist()
        compose.onNodeWithTag("review-forecast").assertDoesNotExist()
        compose.onNodeWithText("週一午餐", substring = true).assertDoesNotExist()
    }
}
