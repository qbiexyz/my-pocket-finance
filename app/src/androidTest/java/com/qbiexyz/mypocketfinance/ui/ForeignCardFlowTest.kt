package com.qbiexyz.mypocketfinance.ui

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.YearMonth

class ForeignCardFlowTest {
    @get:Rule val compose = createComposeRule()

    @Test fun oneLineUsesCachedRateAndBillCorrectionUpdatesTheSameCardCharge() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rates = context.getSharedPreferences("reference_fx", Context.MODE_PRIVATE)
        val categories = context.getSharedPreferences("entry_title_categories", Context.MODE_PRIVATE)
        val rateKey = "JPY:${today()}"
        val title = "午餐測試外食"
        val previousRate = rates.getString(rateKey, null)
        val previousCategory = categories.getString(title, null)
        val period = YearMonth.from(today()).toString()
        var saved by mutableStateOf<Transaction?>(null)
        var writes = 0
        val data = LedgerSnapshot(accounts = listOf(Account("card", "玉山信用卡", AccountKind.CREDIT)),
            categories = listOf(Category("lunch", "飲食", "午餐")))
        try {
            rates.edit().putString(rateKey, "0.21").commit()
            categories.edit().putString(title, "lunch").commit()
            compose.setContent {
                val original = saved
                PocketFinanceTheme {
                    key(original) {
                        TransactionEditor(data.copy(transactions = listOfNotNull(original)), original, null, false, false,
                            false, null, {}, { value, _ -> saved = value; writes++ }, {}, {}, billingMonth = period)
                    }
                }
            }
            compose.onNodeWithTag("entry-title").performScrollTo().performTextReplacement("$title 1200 日圓")
            compose.onNodeWithTag("quick-foreign-fill").performScrollTo().performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("entry-amount") and hasText("256.00")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("foreign-card-details").performScrollTo()
            compose.captureValidation("foreign-card-entry")
            compose.onNodeWithTag("save-transaction").performClick()
            compose.waitUntil(5_000) { writes == 1 }
            val first = requireNotNull(saved)
            assertEquals(25_600L, first.amountMinor)
            assertEquals("card", first.fromAccountId)
            assertEquals("lunch", first.categoryId)
            assertEquals(false, first.foreignCard?.confirmed)
            compose.onNodeWithTag("entry-amount").performScrollTo().performTextReplacement("259")
            compose.onNodeWithTag("foreign-confirm-bill").performScrollTo().performClick()
            compose.onNodeWithTag("save-transaction").performClick()
            compose.waitUntil(5_000) { writes == 2 }
            val final = requireNotNull(saved)
            assertEquals(first.id, final.id)
            assertEquals(25_900L, final.amountMinor)
            assertEquals(period, final.foreignCard?.statementMonth)
            assertEquals(true, final.foreignCard?.confirmed)
        } finally {
            rates.edit().putString(rateKey, previousRate).commit()
            categories.edit().putString(title, previousCategory).commit()
        }
    }
}
