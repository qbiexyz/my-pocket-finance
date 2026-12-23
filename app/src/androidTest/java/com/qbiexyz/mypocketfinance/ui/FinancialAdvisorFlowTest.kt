package com.qbiexyz.mypocketfinance.ui

import android.content.Context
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
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.ai.*
import com.qbiexyz.mypocketfinance.core.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class FinancialAdvisorFlowTest {
    @get:Rule val compose = createComposeRule()
    private val date = LocalDate.of(2026, 11, 25)
    private val ledger = LedgerSnapshot(accounts = listOf(Account("b", "測試銀行", AccountKind.BANK, 1000000)),
        categories = listOf(Category("food", "飲食", "午餐")),
        transactions = listOf(Transaction("meal", date.toString(), TransactionType.EXPENSE, "測試午餐", 10000, fromAccountId = "b", categoryId = "food")),
        investments = listOf(InvestmentEvent("buy", "2026-11-23", InvestmentKind.BUY, "0050", "測試ETF", 1, 10000, bankAccountId = "b"),
            InvestmentEvent("quote", "2026-11-24", InvestmentKind.QUOTE, "0050", "測試ETF", priceMinor = 10500)))
    private val preferences get() = InstrumentationRegistry.getInstrumentation().targetContext.let { ctx ->
        check(ctx.packageName.endsWith(".debug")); ctx.getSharedPreferences("financial_advisor", Context.MODE_PRIVATE)
    }
    private var previousReserve: Long? = null

    @Before fun prepare() {
        previousReserve = preferences.takeIf { it.contains("bank_reserve") }?.getLong("bank_reserve", 0)
        preferences.edit().remove("bank_reserve").commit()
    }
    @After fun restorePreference() {
        val edit = preferences.edit()
        previousReserve?.let { edit.putLong("bank_reserve", it) } ?: edit.remove("bank_reserve")
        edit.commit()
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(10000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun cashReservePersistsAndCanBeRemovedAndWeeklyRowsNavigate() {
        var selected = ""
        var instance by mutableIntStateOf(0)
        compose.setContent {
            key(instance) {
                PocketFinanceTheme { Surface { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    FinancialAdvisorPanel(ledger, AiUiState(), {}, null, { selected = it.id }, asOf = date)
                } } }
            }
        }
        waitForTag("advisor-weekly-result")
        compose.onNodeWithTag("advisor-sources").performScrollTo().performClick()
        compose.onNodeWithTag("advisor-tx-meal").performScrollTo().performClick()
        assertEquals("meal", selected)
        compose.onNodeWithTag("advisor-CASH").performScrollTo().performClick()
        compose.onNodeWithTag("advisor-investment").performScrollTo().performTextInput("500")
        waitForTag("advisor-projected")
        compose.onNodeWithTag("advisor-projected").assertTextContains("9,300")
        compose.onNodeWithTag("advisor-preferences").performScrollTo().performClick()
        compose.onNodeWithTag("advisor-edit-reserve").performScrollTo().performClick()
        compose.onNodeWithTag("advisor-reserve").performScrollTo().performTextInput("1000")
        compose.onNodeWithTag("advisor-save-reserve").performScrollTo().performClick()
        assertEquals(100000L, preferences.getLong("bank_reserve", -1))
        compose.runOnIdle { instance++ }
        compose.onNodeWithTag("advisor-CASH").performScrollTo().performClick()
        compose.onNodeWithTag("advisor-preferences").performScrollTo().performClick()
        compose.onNodeWithTag("advisor-edit-reserve").assertTextContains("1,000", substring = true).performScrollTo().performClick()
        compose.onNodeWithTag("advisor-reserve").performScrollTo().performTextClearance()
        compose.onNodeWithTag("advisor-save-reserve").performScrollTo().performClick()
        assertFalse(preferences.contains("bank_reserve"))
    }

    @Test fun stockNaturalLanguageFollowupUsesLocalSourceAndRespectsHiddenAmounts() {
        var state by mutableStateOf(AiUiState(configured = true))
        var hidden by mutableStateOf(false)
        var opened: String? = null
        compose.setContent {
            PocketFinanceTheme { Surface { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                CompositionLocalProvider(LocalAmountsHidden provides hidden) {
                    FinancialAdvisorPanel(ledger, state, {}, { question, previous ->
                        assertEquals("0050 賺多少", question); assertEquals(AdvisorTopic.WEEK, previous?.topic)
                        state = AiUiState(configured = true, advisorIntent = AdvisorIntent(AdvisorTopic.POSITION, security = "0050"))
                    }, {}, { opened = it }, date)
                }
            } } }
        }
        compose.onNodeWithTag("advisor-question").performScrollTo().performTextInput("0050 賺多少")
        compose.onNodeWithTag("advisor-ask").performScrollTo().performClick()
        waitForTag("advisor-gain")
        compose.onNodeWithTag("advisor-gain").assertTextContains("累計損益 5")
        compose.onNodeWithTag("advisor-open-investment").performScrollTo().performClick()
        assertEquals("0050", opened)
        compose.runOnIdle { state = AiUiState(configured = true, advisorIntent = AdvisorIntent(AdvisorTopic.SOURCES)) }
        compose.onNodeWithText("剩餘成本 100 · 持有 1 股").performScrollTo().assertIsDisplayed()
        compose.captureValidation("advisor-position-sources")
        compose.runOnIdle { hidden = true }
        compose.onNodeWithTag("advisor-gain").assertDoesNotExist()
        compose.onNodeWithText("剩餘成本 100 · 持有 1 股").assertDoesNotExist()
    }
}
