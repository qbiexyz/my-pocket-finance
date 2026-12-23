package com.qbiexyz.mypocketfinance.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class UsSecurityLookupFlowTest {
    @get:Rule val compose = createComposeRule()
    private val bank = Account("broker", "玉山證券", AccountKind.BANK)
    private val original = InvestmentEvent("old", "2026-10-01", InvestmentKind.BUY, "NVDA", "小綠",
        shares = 1, priceMinor = 100, bankAccountId = bank.id, us = UsTradeDetails())
    private var saved: InvestmentEvent? = null

    private fun show(events: List<InvestmentEvent>, edit: InvestmentEvent? = null,
                     refresh: (File) -> Map<String, String> = { emptyMap() }) {
        val ledger = LedgerSnapshot(accounts = listOf(bank), investments = events)
        compose.setContent {
            PocketFinanceTheme {
                UsInvestmentEditor(ledger, edit?.id ?: "new", edit, null, InvestmentKind.BUY, bank.id,
                    false, null, null, {}, { saved = it }, {}, refresh)
            }
        }
    }
    private fun type(tag: String, value: String) = compose.onNodeWithTag(tag).performScrollTo().performTextReplacement(value)

    @Test fun exactTickerAndChineseLookupFillNameAndSaveTheSelectedTicker() {
        show(emptyList())
        type("investment-symbol", "nvda")
        compose.onNodeWithTag("investment-name").assertTextContains("NVIDIA（輝達）")
        type("investment-symbol", "蘋果")
        compose.captureValidation("us-symbol-search")
        compose.onNodeWithTag("us-symbol-AAPL").performScrollTo().performClick()
        compose.onNodeWithTag("investment-symbol").assertTextContains("AAPL")
        type("investment-name", "我的蘋果")
        type("investment-shares", "1")
        type("investment-price", "100")
        compose.onNodeWithTag("investment-save").performClick()
        compose.runOnIdle {
            assertEquals("AAPL", saved?.symbol)
            assertEquals("我的蘋果", saved?.name)
        }
    }

    @Test fun singleLetterTickerCanResolveByFetchingTheFullDirectory() {
        val requested = AtomicBoolean()
        show(emptyList()) { requested.set(true); mapOf("F" to "Ford Motor Company") }
        type("investment-symbol", "F")
        compose.waitUntil(8_000) {
            requested.get() && compose.onAllNodes(hasTestTag("investment-name") and hasText("Ford Motor Company"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        type("investment-name", "我的福特")
        compose.onNodeWithTag("investment-name").assertTextContains("我的福特")
    }

    @Test fun editingOriginalAndReselectingOwnedStockPreservesPersonalName() {
        show(listOf(original.copy(name = "別筆名稱")), original)
        compose.onNodeWithTag("investment-name").assertTextContains("小綠")
        type("investment-symbol", "AAPL")
        type("investment-name", "另一檔名稱")
        type("investment-symbol", "NVDA")
        compose.onNodeWithTag("investment-name").assertTextContains("小綠")
        compose.onNodeWithTag("investment-save").performClick()
        compose.runOnIdle { assertEquals("小綠", saved?.name) }
    }
}
