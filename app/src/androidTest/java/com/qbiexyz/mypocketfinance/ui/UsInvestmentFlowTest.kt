package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class UsInvestmentFlowTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val defaults: org.junit.rules.TestRule = SettlementDefaultsRule("broker")
    private val esun = Account("broker", "玉山證券", AccountKind.BANK, openingMinor = 1_000_000L)
    private var ledger by mutableStateOf(LedgerSnapshot(accounts = listOf(esun)))
    private var hidden by mutableStateOf(false)

    private fun show(shortcut: Boolean = false) {
        compose.setContent {
            var fromAccount by remember { mutableStateOf(shortcut) }
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides hidden) {
                    Surface(Modifier.fillMaxSize()) {
                        InvestmentSheet(ledger, false, null, { fromAccount = false }, { updated ->
                            val rows = ledger.investments.toMutableList()
                            val index = rows.indexOfFirst { it.id == updated.id }
                            if (index >= 0) rows[index] = updated else rows.add(updated)
                            ledger = ledger.copy(investments = rows).also { assertTrue(Ledger.validate(it).toString(), Ledger.validate(it).isEmpty()) }
                        }, { id -> ledger = ledger.copy(investments = ledger.investments.filterNot { it.id == id }) },
                            initialBuyAccountId = esun.id.takeIf { fromAccount }, onRefresh = {})
                    }
                }
            }
        }
    }

    private fun button(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()
    private fun field(tag: String, value: String) = compose.onNodeWithTag(tag).performScrollTo().performTextReplacement(value)
    private fun save() {
        compose.onNodeWithTag("investment-save").performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithTag("investment-save").fetchSemanticsNodes().isEmpty() }
    }
    private fun confirmCashDate() {
        // Wait for the amount keypad to close before scrolling to the date control.
        Espresso.closeSoftKeyboard()
        compose.waitForIdle()
        button("investment-effective-date")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("確認").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("確認").performClick()
    }

    @Test fun annualDividendsGroupOnlyReceivedAmountsAndMaskAllValues() {
        val cutoff = LocalDate.of(2026, 6, 8)
        val tw = InvestmentEvent("tw", "2026-02-03", InvestmentKind.DIVIDEND, "0050",
            amountMinor = 12_500, bankAccountId = esun.id)
        val us = tw.copy(id = "us", date = "2026-06-08", symbol = "NVDA", name = "輝達",
            amountMinor = 6_025, us = UsTradeDetails(grossDividendUsdMinor = 240, withholdingUsdMinor = 72))
        val events = listOf(tw, us, tw.copy(id = "older", date = "2025-12-31"), us.copy(id = "later", date = "2026-06-09"))
        val portfolio = Investments.portfolio(ledger.copy(investments = events), cutoff)
        compose.setContent {
            PocketFinanceTheme { CompositionLocalProvider(LocalAmountsHidden provides hidden) { YearDividends(events, portfolio, cutoff) } }
        }
        val summary = compose.onNodeWithTag("investment-year-dividends")
        summary.assertTextContains("今年實收股息　NT$ 185")
        compose.onNodeWithText("185.25", substring = true, useUnmergedTree = true).assertDoesNotExist()
        summary.performClick()
        compose.onNodeWithText("2026-06").assertExists()
        compose.onNodeWithText("NT$ 60").assertExists()
        compose.onNodeWithText("NT$ 125").assertExists()
        compose.onNodeWithText("2025-12").assertDoesNotExist()
        compose.runOnIdle { hidden = true }
        summary.assertTextContains("••••", substring = true)
        compose.onNodeWithText("NT$ 60").assertDoesNotExist()
    }

    @Test fun holdingsMixUsesTwdMarketValuesAndHidesUnavailableOrPrivateWeights() {
        val day = today().minusDays(2).toString()
        val priced = today().minusDays(1).toString()
        val usBuy = InvestmentEvent("us", day, InvestmentKind.BUY, "NVDA", "輝達", shares = 1,
            priceMinor = 10_000, bankAccountId = esun.id, us = UsTradeDetails())
        val taiwanBuy = InvestmentEvent("tw", day, InvestmentKind.BUY, "0050", "元大台灣50", shares = 10,
            priceMinor = 8_000, bankAccountId = esun.id)
        val sold = taiwanBuy.copy(id = "old", symbol = "2330", name = "台積電")
        ledger = ledger.copy(investments = listOf(
            InvestmentEvent("cash", day, InvestmentKind.DEPOSIT, amountMinor = 90_000, bankAccountId = esun.id),
            sold, sold.copy(id = "sell", kind = InvestmentKind.SELL), usBuy, taiwanBuy
        ))
        show()
        val mix = compose.onNodeWithTag("investment-mix")
        mix.assertTextContains("1 檔待估值")
        button("investment-mix")
        compose.onNodeWithText("待匯率").assertExists()
        compose.runOnIdle {
            val quote = InvestmentEvent("quote", priced, InvestmentKind.QUOTE, "NVDA", priceMinor = 10_000,
                us = UsTradeDetails(usdTwdRate = "32"))
            ledger = ledger.copy(investments = ledger.investments + quote)
        }
        mix.assertTextContains("台股 20%　美股 80%")
        compose.onNodeWithTag("investment-weight-2330").assertDoesNotExist()
        compose.onNodeWithTag("investment-weight-NVDA").assert(hasAnyDescendant(hasText("80%")))
        compose.onNodeWithText("估值 $priced · 匯率 $priced").assertExists()
        compose.captureValidation("holdings-mix")
        compose.runOnIdle { hidden = true }
        compose.onNodeWithText("持股比重已隱藏").assertExists()
        compose.onAllNodesWithText("80%", substring = true, useUnmergedTree = true).assertCountEquals(0)
        compose.runOnIdle { hidden = false; ledger = ledger.copy(investments = emptyList()) }
        mix.assertDoesNotExist()
    }

    @Test fun usDividendCreditsEsunInTwdOnceAndMasksTheOptionalDollarBreakdown() {
        show(shortcut = true)
        button("investment-market-us")
        compose.onNodeWithContentDescription("紀錄類型").performScrollTo().performClick()
        compose.onNodeWithText("配息").performClick()
        compose.onNodeWithContentDescription("股息入帳帳戶").assertTextContains("玉山證券")
        compose.onNodeWithTag("investment-date").assertTextContains(today().toString(), substring = true)
        field("investment-symbol", "VOO")
        compose.onNodeWithTag("investment-save").performClick()
        compose.onNodeWithTag("planning-form-error").assertExists()
        field("investment-dividend-twd", "224")
        button("investment-dividend-details")
        field("investment-dividend-gross", "10")
        field("investment-dividend-tax", "11")
        compose.onNodeWithTag("investment-save").performClick()
        compose.onNodeWithText("美元預扣稅不能超過稅前股息").assertExists()
        field("investment-dividend-tax", "3")
        save()
        val event = ledger.investments.single()
        assertEquals(22_400L, event.amountMinor)
        assertEquals(1_022_400L, Ledger.balances(ledger)[esun.id])
        // A dividend without a recorded buy has no current shares.
        compose.onNodeWithTag("holding-VOO").assertDoesNotExist()
        button("investment-sold")
        button("holding-VOO")
        button("investment-gain-details")
        compose.onNodeWithText("實收股息（台幣）").assertExists()
        compose.onNodeWithText("稅前 US$ 10 · 預扣稅 US$ 3", useUnmergedTree = true).performScrollTo()
        compose.captureValidation("us-dividend-history")
        compose.runOnIdle { hidden = true }
        compose.onNodeWithText("稅前 US$ •••• · 預扣稅 US$ ••••", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithText("224", substring = true, useUnmergedTree = true).assertCountEquals(0)
        button("investment-event-${event.id}")
        field("investment-dividend-twd", "225")
        save()
        assertEquals(event.id, ledger.investments.single().id)
        assertEquals(1_022_500L, Ledger.balances(ledger)[esun.id])
    }

    @Test fun brokerageShortcutSavesPendingBuyAndConfirmsTheSameBankEntry() {
        show(shortcut = true)
        button("investment-market-us")
        compose.onNodeWithContentDescription("台幣交割帳戶").assertTextContains("玉山證券")
        field("investment-symbol", "aapl")
        field("investment-shares", "0.5")
        field("investment-price", "100")
        compose.onNodeWithTag("investment-save").performClick()
        compose.onNodeWithText("成交股數請填大於零的整數。").assertExists()
        field("investment-shares", "2")
        compose.onNodeWithTag("investment-us-twd").assertExists()
        save()
        val pending = ledger.investments.single()
        assertEquals("AAPL", pending.symbol)
        assertNull(pending.us!!.settledTwdMinor)
        assertEquals(1_000_000L, Ledger.balances(ledger).getValue(esun.id))
        compose.onNodeWithTag("investment-refresh").assertDoesNotExist()
        compose.onNodeWithTag("investment-us-refresh").assertExists()
        button("holding-AAPL")
        button("investment-event-${pending.id}")
        field("investment-us-twd", "6460")
        confirmCashDate()
        save()
        val settled = ledger.investments.single()
        assertEquals(pending.id, settled.id)
        assertEquals(646_000L, settled.us!!.settledTwdMinor)
        assertEquals(354_000L, Ledger.balancesAsOf(ledger, LocalDate.parse(settled.cashDate)).getValue(esun.id))
    }

    @Test fun pendingCashSummarySeparatesReceiptsAndPaymentsWithoutExposingHiddenAmounts() {
        val day = today().minusDays(5)
        val buy = InvestmentEvent("buy", day.toString(), InvestmentKind.BUY, "AAPL", shares = 2,
            priceMinor = 10_000, bankAccountId = esun.id, settlementDate = day.plusDays(2).toString(),
            us = UsTradeDetails())
        val sell = buy.copy(id = "sell", kind = InvestmentKind.SELL, shares = 1, date = day.plusDays(1).toString())
        val source = ledger.copy(investments = listOf(buy, sell))
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides hidden) {
                    UsSettlementSheet(source, esun.id, today(), false, null, {}) {}
                }
            }
        }
        field("us-settlement-amount-buy", "6400")
        field("us-settlement-amount-sell", "3200")
        compose.onNodeWithTag("us-settlement-totals").assertTextEquals("實扣 NT$ 6,400 · 實收 NT$ 3,200")
        compose.runOnIdle { hidden = true }
        compose.onNodeWithTag("us-settlement-totals").assertTextEquals("本次收付 ••••")
    }

    @Test fun changingTradeDateRequiresVisibleCashReviewButChangingOnlyCashDateDoesNot() {
        val day = LocalDate.of(2025, 6, 11)
        val first = InvestmentEvent("dated", day.toString(), InvestmentKind.BUY, "AAPL", shares = 1,
            priceMinor = 10_000, bankAccountId = esun.id, settlementDate = "2025-06-12",
            us = UsTradeDetails(settledTwdMinor = 320_000))
        ledger = ledger.copy(investments = listOf(first))
        show()
        button("holding-AAPL")
        button("investment-event-dated")
        fun pick(tag: String, date: LocalDate) {
            button(tag)
            val locale = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.locales[0]
            val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "yMMMMEEEEd")
            val spoken = date.format(DateTimeFormatter.ofPattern(pattern, locale))
            val cell = hasText(date.dayOfMonth.toString()).or(hasText(spoken, substring = true))
                .or(hasContentDescription(spoken, substring = true)).and(hasClickAction())
            compose.onNode(cell).performClick()
            compose.onNodeWithText("確認").performClick()
            compose.onNodeWithTag(tag).assertTextContains(date.toString(), substring = true)
        }
        pick("investment-effective-date", day.plusDays(2))
        compose.onNodeWithTag("investment-us-stale").assertDoesNotExist()
        save()
        val corrected = first.copy(settlementDate = "2025-06-13")
        assertEquals(corrected, ledger.investments.single())
        button("investment-event-dated")
        pick("investment-date", day.minusDays(1))
        compose.onNodeWithTag("investment-us-stale").assertExists()
        compose.runOnIdle { hidden = true }
        fun review() {
            compose.onNodeWithTag("investment-save").performClick()
            compose.onNodeWithText("成交日 2025-06-10").assertExists()
            compose.onNodeWithText("收付日 2025-06-13").assertExists()
            compose.onNodeWithText("實扣 NT$ ••••").assertExists()
            compose.onNodeWithTag("investment-us-confirm-amount").assertDoesNotExist()
            compose.onNodeWithTag("investment-us-reveal-amount").performClick()
            compose.onNodeWithText("實扣 NT$ 3200").assertExists()
            assertEquals(corrected, ledger.investments.single())
        }
        review()
        compose.onNodeWithText("返回修改").performClick()
        review()
        compose.onNodeWithTag("investment-us-confirm-amount").performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithTag("investment-save").fetchSemanticsNodes().isEmpty() }
        assertEquals(corrected.copy(date = "2025-06-10"), ledger.investments.single())
        assertTrue(hidden)
    }

    @Test fun changedExecutionDoesNotSilentlyReusePreviouslyConfirmedTwd() {
        val day = today().minusDays(7)
        val first = InvestmentEvent("verified", day.toString(), InvestmentKind.BUY, "AAPL", shares = 1,
            priceMinor = 10_000, bankAccountId = esun.id, settlementDate = day.plusDays(2).toString(),
            us = UsTradeDetails(settledTwdMinor = 320_000))
        ledger = ledger.copy(investments = listOf(first))
        show()
        button("holding-AAPL")
        button("investment-event-verified")
        field("investment-price", "100.00")
        compose.onNodeWithTag("investment-us-stale").assertDoesNotExist()
        field("investment-shares", "10")
        compose.onNodeWithTag("investment-us-stale").assertExists()
        compose.onNodeWithTag("investment-us-twd").assertTextContains("3200")
        Espresso.closeSoftKeyboard()
        compose.onNodeWithTag("investment-save").performClick()
        compose.onNodeWithTag("investment-us-confirm-amount").assertExists()
        assertEquals(first, ledger.investments.single())
        compose.onNodeWithText("返回修改").performClick()
        field("investment-us-twd", "32000")
        compose.onNodeWithTag("investment-us-stale").assertDoesNotExist()
        save()
        assertEquals(3_200_000L, ledger.investments.single().us!!.settledTwdMinor)
        button("investment-event-verified")
        field("investment-price", "100.01")
        Espresso.closeSoftKeyboard()
        compose.onNodeWithTag("investment-save").performClick()
        compose.onNodeWithTag("investment-us-confirm-amount").performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithTag("investment-save").fetchSemanticsNodes().isEmpty() }
        assertEquals(10_001L, ledger.investments.single().priceMinor)
        assertEquals(3_200_000L, ledger.investments.single().us!!.settledTwdMinor)
    }

    @Test fun quoteShowsTwdAndUsdResultsAndSellUsesActualTaiwanDollars() {
        val earlier = today().minusDays(5)
        ledger = ledger.copy(investments = listOf(InvestmentEvent("first", earlier.toString(), InvestmentKind.BUY, "AAPL",
            shares = 2, priceMinor = 10_000, bankAccountId = esun.id, settlementDate = earlier.plusDays(1).toString(),
            us = UsTradeDetails(settledTwdMinor = 646_000))))
        show()
        button("holding-AAPL")
        button("investment-update-price")
        field("investment-price", "110")
        compose.onNodeWithTag("investment-save").performClick()
        compose.onNodeWithText("請填寫有效的美元兌台幣匯率。").assertExists()
        field("investment-us-rate", "33")
        save()
        compose.onAllNodesWithText("800", useUnmergedTree = true).onFirst().assertExists()
        button("investment-gain-details")
        compose.onNodeWithText("US$ 20", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("估值匯率　33", substring = true, useUnmergedTree = true).performScrollTo()
        compose.captureValidation("us-investment-position")
        compose.runOnIdle { hidden = true }
        compose.onNodeWithText("US$ 20", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("估值匯率　33", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { hidden = false }
        button("investment-sell-selected")
        compose.onNodeWithContentDescription("紀錄類型").performScrollTo().assertTextContains("賣出")
        field("investment-shares", "1")
        field("investment-price", "110")
        field("investment-us-twd", "3500")
        compose.onNodeWithTag("investment-us-execution").assertTextContains("31.8182", substring = true)
        confirmCashDate()
        save()
        val sale = ledger.investments.last()
        assertEquals(InvestmentKind.SELL, sale.kind)
        assertEquals(350_000L, Investments.bankChange(sale))
        assertEquals(704_000L, Ledger.balancesAsOf(ledger, LocalDate.parse(sale.cashDate)).getValue(esun.id))
        assertEquals(1L, Investments.portfolio(ledger).positions.single().shares)
    }
}
