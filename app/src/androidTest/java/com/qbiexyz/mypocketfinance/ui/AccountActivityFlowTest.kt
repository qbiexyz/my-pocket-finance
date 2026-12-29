package com.qbiexyz.mypocketfinance.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.YearMonth

class AccountActivityFlowTest {
    @get:Rule val compose = createComposeRule()
    private val date = today()
    private val bank = Account("bank", "測試交割戶", AccountKind.BANK, 3_000_000)
    private val buy = InvestmentEvent("buy", date.minusDays(2).toString(), InvestmentKind.BUY, "0050", "台灣50",
        shares = 100, priceMinor = 10_000, feeMinor = 3_500, bankAccountId = bank.id, settlementDate = date.toString())
    private val sale = buy.copy(id = "sale", date = date.minusDays(1).toString(),
        kind = InvestmentKind.SELL, shares = 40, feeMinor = 0)
    private val book = LedgerSnapshot(accounts = listOf(bank), investments = listOf(buy, sale))

    @Test fun bankSearchMatchesThePostingAndFillsWithoutChangingThePeriod() {
        var selected = ""
        compose.setContent {
            PocketFinanceTheme {
                TransactionsScreen(book, YearMonth.from(date), {}, null, bank.id,
                    onInvestment = { selected = it }, onTransaction = {})
            }
        }
        val list = compose.onNodeWithTag("transactions-list")
        val search = compose.onNodeWithTag("transaction-search")
        fun find(query: String) {
            list.performScrollToIndex(0)
            compose.waitForInputLayout(search.performScrollTo()).performClick()
            search.performTextReplacement(query)
            search.performImeAction()
            search.assertIsNotFocused()
        }
        find("6,035")
        val group = "account-net-$date"
        list.performScrollToNode(hasTestTag("account-period-change"))
        compose.onNodeWithTag("account-period-change").assertTextContains("NT$ -6,035", substring = true)
        list.performScrollToNode(hasTestTag(group))
        val net = compose.onNodeWithTag(group)
        net.assertTextContains("交割淨扣款").assertTextContains("-6,035")
        compose.onNodeWithTag("account-investment-sale").assertDoesNotExist()
        compose.tapAfterScroll(net)
        list.performScrollToNode(hasTestTag("account-investment-sale"))
        compose.onNodeWithTag("account-investment-sale").assertTextContains("+4,000")
        find("10035")
        list.performScrollToNode(hasTestTag(group))
        net.assertTextContains("-6,035").assertTextContains("符合 1 筆", substring = true)
        list.performScrollToNode(hasTestTag("account-investment-buy"))
        compose.onNodeWithTag("account-investment-sale").assertDoesNotExist()
        val row = compose.onNodeWithTag("account-investment-buy")
        row.assertTextContains("-10,035")
        compose.tapAfterScroll(row)
        compose.runOnIdle { assertEquals("buy", selected) }
    }

    @Test fun accountMinimumIncludesLaterCardPaymentEvenWhenThereIsNoWarning() {
        val next = date.plusDays(1)
        val due = date.plusDays(2)
        val card = Account("card", "測試卡", AccountKind.CREDIT, 1_500_000)
        val close = date.minusDays(1)
        val bill = CardBill(card.id, YearMonth.from(close).toString(), bank.id,
            close.minusMonths(1).toString(), close.toString(), due.toString(), 1_500_000)
        val data = book.copy(accounts = listOf(bank, card), investments = listOf(
            buy.copy(priceMinor = 5_000, feeMinor = 0, settlementDate = next.toString())),
            planning = PlanningData(cardBills = listOf(bill)))
        val hidden = mutableStateOf(false)
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides hidden.value) {
                    AccountsScreen(data, {}, {}, {}, onForecast = {})
                }
            }
        }
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("account-card-bank"))
        val tag = "account-funding-bank"
        compose.waitUntil(15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        val summary = compose.onNodeWithTag(tag)
        summary.assertTextContains("${due.monthValue}/${due.dayOfMonth} 最低保守餘額", substring = true)
            .assertTextContains("NT$ 10,000")
        compose.onNodeWithText("交割後預估 25,000 元", useUnmergedTree = true).assertExists()
        compose.runOnIdle { hidden.value = true }
        summary.assertTextContains("NT$ ••••")
    }

    @Test fun upcomingDividendsAreNeverLabelledReceived() {
        val dividend = InvestmentEvent("future", date.plusDays(1).toString(), InvestmentKind.DIVIDEND, "0050",
            amountMinor = 5_000, bankAccountId = bank.id)
        val data = book.copy(investments = book.investments + dividend)
        compose.setContent {
            PocketFinanceTheme {
                InvestmentSheet(data, false, null, {}, {}, {})
            }
        }
        compose.tapAfterScroll(compose.onNodeWithTag("investment-history"))
        compose.onNodeWithTag("investment-event-future").performScrollTo()
            .assertTextContains("預計 NT$ 50", substring = true)
            .assertTextContains("股息預計入帳", substring = true)
    }

    @Test fun cardEstimateIsScopedAndOpeningForecastNeverConfirmsPayment() {
        val card = Account("credit", "測試卡", AccountKind.CREDIT, 1_500_000)
        val bill = CardBill(card.id, YearMonth.from(date).toString(), bank.id,
            date.minusMonths(1).toString(), date.toString(), date.plusDays(1).toString(), 1_500_000)
        val data = book.copy(accounts = listOf(bank, card), planning = PlanningData(cardBills = listOf(bill)))
        var opened = false
        compose.setContent {
            PocketFinanceTheme {
                CardStatementSheet(data, card.id, false, null, {}, {}, { _, _ -> error("Unexpected write") },
                    { _, _ -> error("Unexpected confirmation") }, onForecast = { opened = true })
            }
        }
        compose.onNodeWithText("僅扣本期未繳款，預估餘額 NT$ 8,965").performScrollTo().assertExists()
        compose.tapAfterScroll(compose.onNodeWithTag("bill-forecast"))
        compose.runOnIdle { assertEquals(true, opened) }
    }
}
