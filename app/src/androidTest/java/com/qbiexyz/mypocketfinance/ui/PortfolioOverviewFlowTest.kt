package com.qbiexyz.mypocketfinance.ui

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PortfolioOverviewFlowTest {
    @get:Rule val compose = createComposeRule()
    private val bank = Account("cash-bank", "銀行", AccountKind.BANK, 1_000_000L)
    private val day = today().minusDays(5)
    private val first = InvestmentEvent("first", day.toString(), InvestmentKind.BUY, "0050",
        shares = 29, priceMinor = 9_285, bankAccountId = bank.id, feeMinor = 200, wholeDollarGross = true)
    private val second = first.copy(id = "second", shares = 21, priceMinor = 9_286)
    private val old = first.copy(id = "old", symbol = "2330")
    private val closed = old.copy(id = "sold", kind = InvestmentKind.SELL, date = day.plusDays(1).toString())
    private val other = first.copy(id = "other", symbol = "006208", shares = 100)
    private val snapshot = LedgerSnapshot(accounts = listOf(bank), investments = listOf(first, second, old, closed, other))
    private var hidden by mutableStateOf(false)

    private fun show() {
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides hidden) {
                    InvestmentSheet(snapshot, false, null, {}, {}, {})
                }
            }
        }
    }

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

    @Test fun portfolioReturnUsesOpenCostAndMissingCostIsNotZero() {
        val position = Investments.portfolio(snapshot).positions.single { it.symbol == "0050" }
        val a = position.copy(costMinor = 20_000, unrealizedMinor = 2_000)
        val b = position.copy(symbol = "006208", costMinor = 80_000, unrealizedMinor = -1_500)
        val sold = position.copy(symbol = "2330", shares = 0, costMinor = null, unrealizedMinor = null)
        val result = requireNotNull(currentHoldingsReturn(listOf(a, b, sold)))
        assertEquals(500.toBigInteger(), result.gain)
        assertEquals("0.50", result.percent?.toPlainString())
        assertNull(currentHoldingsReturn(listOf(a, b.copy(costMinor = null))))
        assertNull(currentHoldingsReturn(listOf(a.copy(costMinor = 0)))?.percent)
    }

    @Test fun valuationNoticeDistinguishesMissingPricesTradeFallbackAndDatedQuotes() {
        val position = Investments.portfolio(snapshot, today()).positions.single { it.symbol == "0050" }
        assertEquals("暫用成交價估算", position.valuationNotice(today()))
        assertEquals("缺估值或匯率", position.copy(marketValueMinor = null).valuationNotice(today()))
        val close = position.copy(priceSource = "收盤價", priceDate = day.toString())
        assertEquals(null, close.valuationNotice(day.plusDays(6)))
        assertEquals("估值距今 7 天", close.valuationNotice(day.plusDays(7)))
        assertEquals(null, close.copy(shares = 0).valuationNotice(day.plusDays(7)))
        assertNull(staleValuationLabel(listOf(close), day.plusDays(6)))
        assertEquals("1 檔估值或匯率已達 7 天，最早 $day",
            staleValuationLabel(listOf(close, close.copy(shares = 0)), day.plusDays(7)))
    }

    @Test fun soldPositionsFoldAndCurrentAndHistoricalAveragesAreMasked() {
        show()
        val firstHolding = compose.onNodeWithTag("holding-0050").fetchSemanticsNode().positionInRoot.y
        val mix = compose.onNodeWithTag("investment-mix").fetchSemanticsNode().positionInRoot.y
        assertTrue(firstHolding < mix)
        compose.runOnIdle { hidden = true }
        compose.onNodeWithTag("portfolio-unrealized").assertTextContains("••••", substring = true)
        compose.runOnIdle { hidden = false }
        compose.onNodeWithTag("holding-2330").assertDoesNotExist()
        tap("investment-sold")
        compose.onNodeWithTag("holding-2330").assertExists()
        tap("holding-0050")
        compose.onNodeWithTag("holding-average-price").assertTextContains("92.8542", substring = true)
        compose.onNodeWithTag("holding-average-cost").assertTextContains("每股成本（含費稅）　NT$ 92.92")
        tap("investment-fill-averages")
        compose.onNodeWithText("買進 50 股", substring = true).assertExists()
        compose.runOnIdle { hidden = true }
        compose.onAllNodesWithText("92.8542", substring = true, useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithText("92.92", substring = true, useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText("買進 50 股", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("holding-return-0050").assertTextContains("••••", substring = true)
    }

    @Test fun sellShortcutCarriesLastSettlementAndPreservesAveragePrecision() {
        assertEquals("1,000", holdingPrice("1000.0000".toBigDecimal()))
        assertEquals("1,234.5678", holdingPrice("1234.5678".toBigDecimal()))
        assertEquals("0.0001", holdingPrice("0.00010".toBigDecimal()))
        show()
        tap("holding-0050")
        tap("investment-sell-selected")
        compose.onNodeWithContentDescription("紀錄類型").assertTextContains("賣出")
        compose.onNodeWithTag("investment-symbol").assertTextContains("0050")
        compose.onNodeWithContentDescription("交割帳戶").performScrollTo().assertTextContains(bank.name)
    }

    @Test fun sortAndFilterBySymbolTypeAndInclusiveDates() {
        val active = Investments.portfolio(snapshot).positions.filter { it.shares > 0 }
        assertEquals(other.symbol, HoldingOrder.MARKET_VALUE.arrange(active).first().symbol)
        assertEquals(first.symbol, HoldingOrder.SYMBOL.arrange(active).first().symbol)
        val dates = InvestmentFilter(from = closed.date, through = closed.date)
        assertEquals(listOf(closed), snapshot.investments.filter(dates::matches))
        show()
        tap("holding-order")
        compose.onNodeWithText("代號順序").performClick()
        tap("investment-history")
        compose.onNodeWithTag("investment-filter-query").performTextInput("2330")
        compose.onNodeWithTag("investment-event-first").assertDoesNotExist()
        tap("investment-filters")
        compose.onNodeWithContentDescription("篩選紀錄類型").performScrollTo().performClick()
        compose.onNodeWithText("賣出").performClick()
        compose.onNodeWithTag("investment-event-old").assertDoesNotExist()
        compose.onNodeWithTag("investment-event-sold").assertExists()
        tap("investment-filter-reset")
        compose.onNodeWithTag("investment-event-first").assertExists()
    }

    @Test fun previewOfEditedTradeCountsOnlyReplacementAndDisappearsInPrivateMode() {
        val order = first.copy(date = today().toString(), settlementDate = today().plusDays(1).toString(),
            shares = 10, priceMinor = 10_000, feeMinor = 0)
        val draft = order.copy(shares = 20)
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides hidden) {
                    TradeCashPreview(snapshot.copy(investments = listOf(order)), draft, 500_000L)
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("investment-cash-preview").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("NT$ 8,000", substring = true).assertExists()
        compose.runOnIdle { hidden = true }
        compose.onNodeWithText("NT$ 8,000", substring = true).assertDoesNotExist()
    }
}
