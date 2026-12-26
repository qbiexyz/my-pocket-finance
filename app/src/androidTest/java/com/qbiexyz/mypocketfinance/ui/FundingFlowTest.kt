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

    @Test fun accountKeepsPureSettlementMathButUsesAllDebitsForSafety() {
        val rent = RecurringRule("rent", "租金", TransactionType.EXPENSE, 300_000, bank.id, "rent",
            day.plusDays(1).toString(), RecurrenceFrequency.MONTHLY)
        val data = ledger.copy(categories = listOf(Category("rent", "住", "房租")),
            planning = PlanningData(rules = listOf(rent)))
        val hidden = mutableStateOf(false)
        var opened = false
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides hidden.value) {
                    AccountsScreen(data, {}, {}, {}, onForecast = { opened = true })
                }
            }
        }
        val tag = "account-funding-${bank.id}"
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("open-forecast").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("account-card-${bank.id}"))
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("交割後預估 2,000 元", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(tag).assertTextContains("預估餘額不足 NT$ 1,000").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(true, opened); hidden.value = true }
        compose.onNodeWithTag(tag).assertTextContains("預估餘額不足")
        compose.onAllNodesWithText("1,000", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun twoOverdueBillsOnTheSameCardOpenTheRequestedMonth() {
        val card = Account("card:one", "測試信用卡", AccountKind.CREDIT)
        val setup = CardBillingSetup(card.id, bank.id, 15, 25)
        val first = CardStatements.template(setup, YearMonth.from(day).minusMonths(3)).copy(actualMinor = 5_000)
        val second = CardStatements.template(setup, YearMonth.from(day).minusMonths(2)).copy(actualMinor = 6_000)
        val data = LedgerSnapshot(accounts = listOf(bank, card),
            planning = PlanningData(cardSetup = setup, cardBills = listOf(first, second)))
        val bill = mutableStateOf<Pair<String, String>?>(null)
        compose.setContent {
            PocketFinanceTheme {
                val target = bill.value
                if (target == null) ForecastSheet(data, day, 500_000L, {},
                    onBillOccurrence = { id, month -> bill.value = id to month }) {}
                else CardStatementSheet(data, target.first, false, null, {}, {}, { _, _ -> }, { _, _ -> },
                    requestedMonth = target.second)
            }
        }
        val tag = "forecast-card-${card.id}-$day-${second.month}"
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(card.id to second.month, bill.value) }
        compose.onNodeWithTag("bill-focus-${card.id}-${second.month}").assertIsDisplayed()
        compose.onNodeWithTag("bill-actual").assertTextContains("60")
    }

    @Test fun pastUnknownSettlementsOpenTheOriginalGroupFromTodaysForecast() {
        val unknown = buy.copy(symbol = "VOO", name = "", us = UsTradeDetails(),
            date = day.minusDays(5).toString(), settlementDate = day.minusDays(3).toString())
        val second = unknown.copy(id = "second", settlementDate = day.minusDays(1).toString())
        val data = ledger.copy(investments = listOf(unknown, second))
        val selection = mutableStateOf<Pair<String, String>?>(null)
        compose.setContent {
            PocketFinanceTheme {
                val target = selection.value
                if (target == null) ForecastSheet(data, day, 500_000L, {},
                    onSettlementDate = { id, date -> selection.value = id to date }) {}
                else UsSettlementSheet(data, target.first, day, false, null, {}, requestedDate = target.second) {}
            }
        }
        val tag = "forecast-us-${bank.id}-${second.settlementDate}"
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.onNodeWithTag("settlement-focus-${second.settlementDate}").assertIsDisplayed()
        compose.onNodeWithTag("settlement-focus-${unknown.settlementDate}").assertDoesNotExist()
        compose.onNodeWithTag("us-settlement-confirm").assertIsNotEnabled()
    }

    @Test fun futureOccurrenceIsHighlightedWithoutPostOrSkipControls() {
        val next = day.plusDays(2).toString()
        val rule = RecurringRule("rule", "餐費", TransactionType.EXPENSE, 20_000, bank.id, "meal", next, RecurrenceFrequency.MONTHLY)
        val data = LedgerSnapshot(accounts = listOf(bank), categories = listOf(Category("meal", "餐飲", "午餐")),
            planning = PlanningData(rules = listOf(rule)))
        val focus = mutableStateOf<Pair<String, String>?>(null)
        compose.setContent {
            PocketFinanceTheme {
                val target = focus.value
                if (target == null) ForecastSheet(data, day, 500_000L, {},
                    onRuleOccurrence = { id, date -> focus.value = id to date }) {}
                else RecurringPanel(data, false, null, {}, { _, _, _, _ -> }, { _, _ -> }, {}, true, { _, _ -> }, {},
                    focusRuleId = target.first, focusDueDate = target.second)
            }
        }
        val tag = "forecast-recurring-${bank.id}-$next"
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.onNodeWithTag("recurring-focus-rule-$next").assertIsDisplayed()
        compose.onNodeWithTag("confirm-rule-$next").assertDoesNotExist()
        compose.onNodeWithTag("skip-rule-$next").assertDoesNotExist()
    }

    @Test fun dailyBudgetReservesPlannedCostsAndIncludesToday() {
        val month = YearMonth.from(day)
        val days = month.lengthOfMonth() - day.dayOfMonth + 1
        val rent = RecurringRule("rent", "租金", TransactionType.EXPENSE, 300_000, bank.id, "rent",
            day.toString(), RecurrenceFrequency.MONTHLY)
        val limit = MonthlyBudget("total", month.toString(), limitMinor = rent.amountMinor + days * 8_599L)
        val data = LedgerSnapshot(accounts = listOf(bank), categories = listOf(Category("rent", "住", "房租")),
            planning = PlanningData(rules = listOf(rent), budgets = listOf(limit)))
        val hidden = mutableStateOf(false)
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides hidden.value) {
                    BudgetsPanel(data, false, null, {}, {}, {}, {})
                }
            }
        }
        val amount = compose.onNodeWithTag("budget-daily-total")
        amount.assertTextContains("含今天剩 $days 天 · 每日參考 NT$ 86")
        compose.runOnIdle { hidden.value = true }
        amount.assertTextContains("含今天剩 $days 天 · 每日參考 NT$ ••••")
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
