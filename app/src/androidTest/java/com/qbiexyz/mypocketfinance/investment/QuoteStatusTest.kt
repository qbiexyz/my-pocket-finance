package com.qbiexyz.mypocketfinance.investment

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.core.CloseRange
import com.qbiexyz.mypocketfinance.ui.PocketFinanceTheme
import com.qbiexyz.mypocketfinance.ui.QuoteStatusRow
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class QuoteStatusTest {
    @get:Rule val compose = createComposeRule()
    private val through = LocalDate.parse("2026-11-27")
    private val gap = listOf(CloseRange("0050", through.minusDays(3), through.minusDays(2), 9))

    @Test fun verifiedCoverageAndActualPriceDateAreDistinctAndNewPriceCannotHideOldGap() {
        fun status(pending: List<CloseRange>, price: String?) =
            describeQuotes(through, pending, true, price, false, false, true, null)
        assertEquals("收盤價已更新至 2026-11-27", status(emptyList(), through.toString()).message)
        assertEquals("已核對至 2026-11-27 · 最近收盤 2026-11-26", status(emptyList(), "2026-11-26").message)
        assertEquals("等待首次收盤行情", status(emptyList(), null).message)
        assertEquals("已核對至 2026-11-27 · 尚無官方收盤價",
            describeQuotes(through, emptyList(), true, null, false, false, true, null, hasCoverage = true).message)
        assertEquals("等待更新 · 2026-11-24 起待補 · 最近收盤 2026-11-27", status(gap, through.toString()).message)
        assertFalse(describeQuotes(through, emptyList(), false, null, false, false, true, null).enabled)
    }

    @Test fun previousLedgerOrCutoffCannotShowAnOldErrorAfterRestore() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "synthetic-quote-notice"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            prefs.edit().putLong("generation", 9L).putString("through", through.toString())
                .putString("result", QuoteBatchResult.FETCH_FAILED.name).commit()
            assertEquals(QuoteBatchResult.FETCH_FAILED, matchingQuoteAttempt(prefs, gap, through))
            assertNull(matchingQuoteAttempt(prefs, listOf(gap.first().copy(generation = 10)), through))
            assertNull(matchingQuoteAttempt(prefs, gap, through.plusDays(1)))
            assertNull(matchingQuoteAttempt(prefs, emptyList(), through))
        } finally { context.deleteSharedPreferences(name) }
    }

    @Test fun retryWaitsForRealWorkerStateAndOfflineQueueNeedsNoSecondTap() {
        fun state(online: Boolean = true, running: Boolean = false, attempt: QuoteBatchResult? = null) =
            describeQuotes(through, gap, true, "2026-11-23", running, true, online, attempt)
        val display = mutableStateOf(state(online = false))
        var taps = 0
        compose.setContent { PocketFinanceTheme { QuoteStatusRow(display.value) { taps++ } } }
        compose.onNodeWithText("離線", substring = true).assertExists()
        compose.onNodeWithTag("investment-refresh").assertIsNotEnabled()
        compose.runOnIdle { display.value = state(attempt = QuoteBatchResult.AWAITING_REPORT) }
        compose.onNodeWithText("等待交易所確認行情", substring = true).assertExists()
        compose.runOnIdle { display.value = state(attempt = QuoteBatchResult.FETCH_FAILED) }
        compose.onNodeWithTag("investment-refresh").assertTextContains("重試").performClick()
        compose.runOnIdle { assertEquals(1, taps); display.value = state(running = true) }
        compose.onNodeWithText("正在更新收盤價", substring = true).assertExists()
        compose.onNodeWithTag("investment-refresh").assertIsNotEnabled()
    }
}
