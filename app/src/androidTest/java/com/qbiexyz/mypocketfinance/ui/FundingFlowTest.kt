package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.YearMonth

class FundingFlowTest {
    @get:Rule val compose = createComposeRule()
    private val day = today()
    private val bank = Account("funding-bank", "測試證券戶", AccountKind.BANK, 1_000_000)
    private val buy = InvestmentEvent("buy", day.toString(), InvestmentKind.BUY, "0050", "元大台灣50",
        shares = 100, priceMinor = 8_000, bankAccountId = bank.id, settlementDate = day.plusDays(1).toString())
    private val ledger = LedgerSnapshot(accounts = listOf(bank), investments = listOf(buy))

    @Test fun overviewOnlyShowsOutstandingReviewsAndRoutesToOriginalAccount() {
        val current = mutableStateOf(ledger)
        var routed: ReviewItem? = null
        compose.setContent {
            PocketFinanceTheme {
                OverviewScreen(current.value, YearMonth.from(day), {}, {}, {}, { _, _, _ -> },
                    onReview = { routed = it })
            }
        }
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("review-list").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("review-list").assertTextContains("待核對 1 項").performScrollTo().performClick()
        compose.onNodeWithTag("review-FUNDING-${bank.id}").performClick()
        compose.runOnIdle {
            assertEquals(ReviewKind.FUNDING, routed?.kind)
            assertEquals(bank.id, routed?.id)
            current.value = ledger.copy(investments = emptyList())
        }
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("review-list").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun currentValueAndForecastStaySeparateAndPrivacyCoversDetails() {
        val opened = mutableStateOf(false)
        val hidden = mutableStateOf(false)
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides hidden.value) {
                    Surface(Modifier.fillMaxSize(), color = Ink) {
                        androidx.compose.foundation.layout.Box(Modifier.safeDrawingPadding()) {
                            OverviewScreen(ledger, YearMonth.from(day), {}, {}, {}, { _, _, _ -> }, onReview = {}, onForecast = { opened.value = true })
                        }
                    }
                    if (opened.value) ForecastSheet(ledger, day, 500_000L, { opened.value = false }) {}
                }
            }
        }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("forecast-warning").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("today-worth").assertTextContains("NT$ 10,000")
        compose.onNodeWithTag("review-list").assertDoesNotExist()
        compose.onNodeWithTag("forecast-warning").assertTextContains("交割淨付 NT$ 8,000", substring = true)
            .assertTextContains("扣後剩 NT$ 2,000", substring = true)
            .assertTextContains("可交割，低於安全餘額 NT$ 3,000")
        compose.captureValidation("overview-funding")
        compose.onNodeWithTag("forecast-warning").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("預估餘額 NT$ 2,000").fetchSemanticsNodes().isNotEmpty() }
        compose.captureValidation("funding-details")
        compose.runOnIdle { hidden.value = true }
        compose.onAllNodesWithText("2,000", substring = true, useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithText("8,000", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun forecastActionsOpenTheMatchingBillAndRuleWithoutPostingEither() {
        val card = Account("card:one", "測試信用卡", AccountKind.CREDIT)
        val setup = CardBillingSetup(card.id, bank.id, 15, 25)
        val bill = CardStatements.template(setup, YearMonth.from(day).minusMonths(2)).copy(actualMinor = 5_000)
        val rule = RecurringRule("rule", "餐費", TransactionType.EXPENSE, 20_000, bank.id, "meal",
            day.toString(), RecurrenceFrequency.MONTHLY)
        val data = LedgerSnapshot(accounts = listOf(bank, card), categories = listOf(Category("meal", "餐飲", "午餐")),
            planning = PlanningData(cardSetup = setup, cardBills = listOf(bill), rules = listOf(rule)))
        var openedCard: String? = null
        var recurring = 0
        compose.setContent {
            PocketFinanceTheme {
                ForecastSheet(data, day, 500_000L, {}, onCardStatement = { openedCard = it }, onRecurring = { recurring++ }) {}
            }
        }
        val statement = "forecast-card-${card.id}-$day"
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(statement).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(statement).performScrollTo().performClick()
        compose.onNodeWithTag("forecast-recurring-${bank.id}-$day").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(card.id, openedCard)
            assertEquals(1, recurring)
            assertEquals(0, data.transactions.size)
            assertEquals(false, data.planning.cardBills.single().confirmed)
        }
    }

    @Test fun forecastHighlightsTheNextSettlementAndDoesNotGuessAnUnknownAmount() {
        val settlement = day.plusDays(1)
        val later = day.plusDays(2)
        val known = ledger.copy(investments = listOf(buy.copy(priceMinor = 2_000),
            buy.copy(id = "second", priceMinor = 1_000, settlementDate = later.toString())))
        val unknown = buy.copy(symbol = "VOO", name = "", us = UsTradeDetails())
        val data = mutableStateOf(known)
        compose.setContent {
            PocketFinanceTheme {
                ForecastButton(data.value, Result.success(CashForecast.days(data.value, day)), false) {}
            }
        }
        val button = compose.onNodeWithTag("open-forecast")
        button.assertTextContains("${settlement.monthValue}/${settlement.dayOfMonth} 交割充足", substring = true)
            .assertTextContains("交割淨付 NT$ 2,000", substring = true)
            .assertTextContains("扣後剩 NT$ 8,000", substring = true)
        compose.runOnIdle { data.value = ledger.copy(investments = listOf(unknown)) }
        button.assertTextContains("交割金額待確認", substring = true)
        compose.onAllNodesWithText("交割淨付", substring = true, useUnmergedTree = true).assertCountEquals(0)
        compose.onAllNodesWithText("扣後剩", substring = true, useUnmergedTree = true).assertCountEquals(0)
        compose.runOnIdle { data.value = ledger.copy(investments = listOf(buy.copy(priceMinor = 12_000))) }
        button.assertTextContains("不足 NT$ 2,000", substring = true)
            .assertTextContains("交割淨付 NT$ 12,000", substring = true)
    }

    @Test fun projectedTransactionShowsInterveningSettlementAndTodaySeparately() {
        val tx = Transaction("future", day.plusDays(2).toString(), TransactionType.EXPENSE, "預約付款", 100_000, bank.id, categoryId = "cost")
        val data = ledger.copy(investments = listOf(buy.copy(priceMinor = 6000)), transactions = listOf(tx),
            categories = listOf(Category("cost", "生活", "雜支")))
        compose.setContent {
            PocketFinanceTheme {
                TransactionsScreen(data, YearMonth.from(day), {}, null, bank.id, onTransaction = {},
                    initialPeriod = MonthRange(YearMonth.from(day), YearMonth.from(day.plusDays(2))))
            }
        }
        val list = compose.onNodeWithTag("transactions-list")
        list.performScrollToNode(hasTestTag("running-balance-toggle"))
        compose.onNodeWithText("今日餘額 10,000", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("running-balance-toggle").performClick()
        list.performScrollToNode(hasTestTag("account-investment-buy"))
        compose.onNodeWithTag("account-investment-buy").assertTextContains("預估餘額 4,000")
        list.performScrollToNode(hasTestTag("transaction-row-future"))
        compose.onNodeWithTag("transaction-row-future").assertTextContains("預估餘額 3,000").assertTextContains("預登 · 尚未入帳")
    }

    @Test fun accountWithOnlySettlementsShowsCashRowWithoutChangingOrdinaryTotals() {
        val booked = buy.copy(settlementDate = day.toString())
        var opened: String? = null
        compose.setContent {
            PocketFinanceTheme {
                TransactionsScreen(ledger.copy(investments = listOf(booked)), YearMonth.from(day), {}, null, bank.id,
                    onInvestment = { opened = it }, onTransaction = {})
            }
        }
        compose.onNodeWithText("找不到交易").assertDoesNotExist()
        compose.onNodeWithTag("transactions-list").performScrollToNode(hasTestTag("running-balance-toggle"))
        compose.onNodeWithTag("running-balance-toggle").performClick()
        compose.onNodeWithTag("transactions-list").performScrollToNode(hasTestTag("account-investment-buy"))
        compose.onNodeWithTag("account-investment-buy").assertTextContains("餘額 2,000").performClick()
        compose.runOnIdle { assertEquals("buy", opened) }
    }
}
