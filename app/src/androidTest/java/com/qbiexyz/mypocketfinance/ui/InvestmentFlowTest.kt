package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.investment.SettlementCalendarStore
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InvestmentFlowTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val defaults: org.junit.rules.TestRule = SettlementDefaultsRule("brokerage")
    private val bank = Account("bank", "玉山銀行", AccountKind.BANK, openingMinor = 2_000_000)
    private val brokerage = Account("brokerage", "玉山證券", AccountKind.BANK, openingMinor = 1_000_000)
    private var snapshot by mutableStateOf(LedgerSnapshot(accounts = listOf(bank)))
    private var hiddenAmounts by mutableStateOf(false)

    private fun show(hidden: Boolean = false) {
        hiddenAmounts = hidden
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides hiddenAmounts) {
                    Surface(Modifier.fillMaxSize()) {
                        InvestmentSheet(snapshot, false, null, {}, { event ->
                            val events = snapshot.investments
                            snapshot = snapshot.copy(investments = if (events.any { it.id == event.id })
                                events.map { if (it.id == event.id) event else it } else events + event)
                        }, { id -> snapshot = snapshot.copy(investments = snapshot.investments.filterNot { it.id == id }) })
                    }
                }
            }
        }
    }

    private fun button(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()

    private fun field(tag: String, value: String) =
        compose.onNodeWithTag(tag).performScrollTo().performTextReplacement(value)

    private fun choose(label: String, option: String) {
        compose.tapAfterScroll(compose.onNodeWithContentDescription(label))
        compose.waitForInputLayout(compose.onNodeWithText(option)).assertIsEnabled().performClick()
        compose.onNodeWithContentDescription(label).assertTextContains(option, substring = true)
    }

    private fun save() {
        compose.onNodeWithTag("investment-save").performClick()
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("investment-save").fetchSemanticsNodes().isEmpty() }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Save did not close the investment form: " + compose.onNodeWithTag("investment-save").onParent().onParent().printToString(), timeout)
        }
    }

    @Test fun accountBuyShortcutFillsNameAndShowsExactlyWhatWillBeDebited() {
        snapshot = snapshot.copy(accounts = listOf(bank, brokerage))
        compose.setContent {
            PocketFinanceTheme {
                var buyId by remember { mutableStateOf<String?>(null) }
                if (buyId == null) {
                    AccountsScreen(snapshot, {}, {}, {}, onBuy = { buyId = it.id })
                } else {
                    InvestmentSheet(snapshot, false, null, { buyId = null },
                        { event -> snapshot = snapshot.copy(investments = snapshot.investments + event) },
                        {}, initialBuyAccountId = buyId)
                }
            }
        }
        compose.onNodeWithTag("account-buy-bank").assertDoesNotExist()
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("account-buy-brokerage"))
        compose.onNodeWithTag("account-buy-brokerage").performClick()
        compose.onNodeWithContentDescription("交割帳戶").assertTextContains("玉山證券", substring = true)
        field("investment-symbol", "0050")
        compose.onNodeWithTag("investment-name").assertTextContains("元大台灣50")
        field("investment-name", "我的台灣50")
        field("investment-symbol", "009826")
        compose.onNodeWithTag("investment-name").assertTextContains("貝萊德世界股票")
        field("investment-shares", "7")
        field("investment-price", "95.70")
        button("investment-fees")
        field("investment-fee", "1")
        compose.onNodeWithTag("investment-debit").assert(hasAnyDescendant(hasText("應扣 NT$ 670")))
        val estimate = SettlementCalendarStore(InstrumentationRegistry.getInstrumentation().targetContext).estimate(today())
        compose.onNodeWithTag("investment-effective-date").assertTextContains(estimate?.toString() ?: "請手動指定", substring = true)
        compose.onNodeWithTag("investment-effective-date").performClick()
        compose.onNodeWithText("取消").performClick()
        button("investment-settlement-options")
        val date = today().plusDays(2).toString()
        field("investment-settlement-date", date)
        compose.onNodeWithTag("investment-effective-date").assertTextContains(date, substring = true)
        compose.captureValidation("stock-buy-settlement")
        save()
        val buy = snapshot.investments.single()
        assertEquals(brokerage.id, buy.bankAccountId)
        assertEquals("貝萊德世界股票", buy.name)
        assertTrue(buy.wholeDollarGross)
        assertEquals(67_000, -Investments.bankChange(buy))
        assertEquals(date, buy.cashDate)
        assertEquals(933_000, Ledger.balancesAsOf(snapshot, today().plusDays(2)).getValue(brokerage.id))
    }

    private fun editStored(event: InvestmentEvent) {
        snapshot = snapshot.copy(accounts = listOf(brokerage, bank), investments = listOf(event))
        compose.setContent {
            PocketFinanceTheme {
                var open by remember { mutableStateOf(true) }
                if (open) InvestmentEditor(snapshot, event, null, event.kind, false, null, { open = false },
                    { saved -> snapshot = snapshot.copy(investments = listOf(saved)) }, {})
            }
        }
    }

    private fun pickTradeDay(day: LocalDate) {
        button("investment-date")
        val locale = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.locales[0]
        val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "yMMMMEEEEd")
        val spoken = day.format(DateTimeFormatter.ofPattern(pattern, locale))
        val dayNode = hasText(day.dayOfMonth.toString())
            .or(hasText(spoken, substring = true))
            .or(hasContentDescription(spoken, substring = true))
            .and(hasClickAction())
        compose.onNode(dayNode).performClick()
        compose.onNodeWithText("確認").performClick()
        compose.onNodeWithTag("investment-date").assertTextContains(day.toString(), substring = true)
    }

    @Test fun savedAutoDateStaysUntilTradeDateChangesAndManualOverrideSurvivesEdits() {
        val first = LocalDate.of(2026, 2, 10)
        val stored = InvestmentEvent("buy", first.toString(), InvestmentKind.BUY, "0050", shares = 2,
            priceMinor = 8000, bankAccountId = brokerage.id, settlementDate = "2026-02-24", autoSettlement = true)
        editStored(stored)
        compose.onNodeWithTag("investment-effective-date").assertTextContains("2026-02-24")
        pickTradeDay(first.plusDays(1))
        compose.onNodeWithTag("investment-effective-date").assertTextContains("2026-02-13")
        button("investment-settlement-options")
        field("investment-settlement-date", "2026-02-23")
        pickTradeDay(first)
        compose.onNodeWithTag("investment-effective-date").assertTextContains("2026-02-23")
        button("investment-auto-settlement")
        compose.onNodeWithTag("investment-effective-date").assertTextContains("2026-02-12")
        compose.captureValidation("esun-auto-settlement")
        save()
        assertTrue(snapshot.investments.single().autoSettlement)
        assertEquals("2026-02-12", snapshot.investments.single().cashDate)
    }

    @Test fun previousSellKeepsSameDayAndAPickedDateMatchingTPlusTwoIsManual() {
        val event = InvestmentEvent("sell", "2026-02-11", InvestmentKind.SELL, "0050", shares = 1,
            priceMinor = 8000, bankAccountId = brokerage.id)
        editStored(event)
        button("investment-settlement-options")
        compose.onNodeWithTag("investment-settlement-date").assertTextContains(event.date)
        button("investment-auto-settlement")
        compose.onNodeWithTag("investment-settlement-date").assertTextContains("2026-02-13")
        compose.onNodeWithContentDescription("選擇交割日").performScrollTo().performClick()
        compose.onNodeWithText("確認").performClick()
        compose.onNodeWithTag("investment-auto-settlement").assertExists()
        save()
        val saved = snapshot.investments.single()
        assertEquals("2026-02-13", saved.cashDate)
        assertEquals(false, saved.autoSettlement)
    }

    @Test fun unconfirmedYearRequiresManualDateAndSwitchingAccountClearsAutomaticDate() {
        val event = InvestmentEvent("buy", "2098-02-24", InvestmentKind.BUY, "0050", shares = 1,
            priceMinor = 8000, bankAccountId = brokerage.id)
        editStored(event)
        button("investment-settlement-options")
        button("investment-auto-settlement")
        compose.onNodeWithTag("investment-effective-date").assertTextContains("請手動指定")
        compose.onNodeWithTag("investment-save").performClick()
        compose.onNodeWithText("請依券商明細手動指定交割日。").assertExists()
        field("investment-settlement-date", "2098-02-28")
        choose("交割帳戶", bank.name)
        compose.onNodeWithTag("investment-effective-date").assertTextContains(event.date)
        save()
        val saved = snapshot.investments.single()
        assertEquals(bank.id, saved.bankAccountId)
        assertEquals(event.date, saved.cashDate)
        assertEquals(false, saved.autoSettlement)
    }

    @Test fun ordinaryBuyUsesConfiguredDefaultButKeepsTheUserChosenAccountOnEdit() {
        snapshot = snapshot.copy(accounts = listOf(brokerage, bank))
        show()
        button("investment-add")
        compose.onNodeWithContentDescription("交割帳戶").assertTextContains(brokerage.name, substring = true)
        choose("交割帳戶", bank.name)
        field("investment-symbol", "0050")
        field("investment-name", "自訂名稱")
        field("investment-shares", "1")
        field("investment-price", "80")
        save()
        val buy = snapshot.investments.single()
        assertEquals("自訂名稱", buy.name)
        button("holding-0050")
        button("investment-event-${buy.id}")
        compose.onNodeWithContentDescription("交割帳戶").assertTextContains(bank.name, substring = true)
        compose.onNodeWithTag("investment-name").assertTextContains("自訂名稱")
    }

    @Test fun historicalProfitsUseDailyPositionsManualOverridesAndPrivacy() {
        val start = java.time.LocalDate.of(2025, 11, 3)
        val dates = listOf(0L, 1L, 2L, 3L, 4L, 7L, 8L).map { start.plusDays(it).toString() }
        val lastQuoteDay = dates.last()
        val dividendDay = start.plusDays(9).toString()
        val buy = InvestmentEvent("buy", dates.first(), InvestmentKind.BUY, symbol = "0050", shares = 2,
            priceMinor = 10_000, bankAccountId = bank.id)
        val manual = InvestmentEvent("estimate", lastQuoteDay, InvestmentKind.QUOTE, symbol = "0050", priceMinor = 12_000)
        val dividend = InvestmentEvent("dividend", dividendDay, InvestmentKind.DIVIDEND, symbol = "0050", amountMinor = 500, bankAccountId = bank.id)
        val closes = dates.mapIndexed { index, day -> OfficialClose("0050", day, 10_000L + index * 100, CloseMarket.TWSE) }
        snapshot = snapshot.copy(investments = listOf(buy, manual, dividend), closeHistory = CloseHistory(startedOn = dates.first(), prices = closes))
        show()
        button("holding-0050")
        compose.onNodeWithTag("investment-profit-$lastQuoteDay").assertDoesNotExist()
        button("investment-profit-history")
        val dividendRow = compose.onNodeWithTag("investment-profit-$dividendDay")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("investment-profit-$dividendDay").fetchSemanticsNodes().isNotEmpty() }
        dividendRow.assert(hasAnyDescendant(hasText("45")))
        dividendRow.assert(hasAnyDescendant(hasText("手動估值 $lastQuoteDay", substring = true)))
        val manualRow = compose.onNodeWithTag("investment-profit-$lastQuoteDay")
        manualRow.assert(hasAnyDescendant(hasText("40")))
        manualRow.assert(hasAnyDescendant(hasText("同日證交所收盤價　106")))
        manualRow.performScrollTo()
        compose.captureValidation("stock-historical-profits")
        compose.runOnIdle { hiddenAmounts = true }
        manualRow.assert(hasAnyDescendant(hasText("同日證交所收盤價　••••")))
        manualRow.assert(hasAnyDescendant(hasText("••••")))
        compose.onNodeWithText("較早").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("investment-profit-${dates.first()}").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("investment-profit-${dates.first()}").assert(hasAnyDescendant(hasText("證交所收盤價　••••")))
    }

    @Test fun singleStockCashOrderUsesActualBankMovementAndRetainsOrderOnReturn() {
        val day = today().minusDays(10)
        val first = InvestmentEvent("first", day.toString(), InvestmentKind.BUY, "0050",
            shares = 10, priceMinor = 10_000, bankAccountId = bank.id, feeMinor = 500, settlementDate = day.plusDays(5).toString())
        val second = first.copy(id = "second", date = day.plusDays(1).toString(), bankAccountId = brokerage.id,
            settlementDate = day.plusDays(2).toString())
        snapshot = snapshot.copy(accounts = listOf(bank, brokerage), investments = listOf(first, second))
        show()
        button("holding-0050")
        fun firstRowId(): String {
            val events = hasTestTag("investment-event-first") or hasTestTag("investment-event-second")
            return compose.onAllNodes(events).fetchSemanticsNodes().first().config[androidx.compose.ui.semantics.SemanticsProperties.TestTag]
        }
        assertEquals("investment-event-second", firstRowId())
        button("investment-history-cash")
        assertEquals("investment-event-first", firstRowId())
        compose.onNodeWithTag("investment-cash-line-first", useUnmergedTree = true).assertTextEquals("玉山銀行 · 實扣 NT$ 1,005")
        compose.runOnIdle { hiddenAmounts = true }
        compose.onNodeWithTag("investment-cash-line-second", useUnmergedTree = true).assertTextEquals("玉山證券 · 實扣 NT$ ••••")
        compose.runOnIdle { hiddenAmounts = false }
        button("investment-event-first")
        compose.onNodeWithTag("investment-save").performClick()
        compose.waitUntil(7_000) { compose.onAllNodesWithTag("investment-history-cash").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("investment-history-cash").assertIsSelected()
        assertEquals("investment-event-first", firstRowId())
    }

    @Test fun directBankTradeAndRevaluationExposeProfitAndPreserveOneEventOnCorrection() {
        show()
        button("investment-add")
        field("investment-symbol", "0050")
        field("investment-name", "台灣50")
        field("investment-shares", "10")
        field("investment-price", "100")
        compose.onNodeWithTag("investment-save").performClick()
        compose.onNodeWithText("請選擇交割帳戶。").assertExists()
        choose("交割帳戶", bank.name)
        button("investment-fees")
        field("investment-fee", "5")
        button("investment-settlement-options")
        field("investment-settlement-date", today().minusDays(1).toString())
        compose.onNodeWithTag("investment-save").performClick()
        assertTrue(compose.onNodeWithTag("investment-save").onParent().onParent().printToString(),
            compose.onAllNodesWithText("交割日不能早於成交日。").fetchSemanticsNodes().size == 1)
        val settlement = today().plusDays(2).toString()
        field("investment-settlement-date", settlement)
        save()
        val buy = snapshot.investments.single()
        assertEquals(bank.id, buy.bankAccountId)
        assertEquals(500, buy.feeMinor)
        assertEquals(settlement, buy.cashDate)
        button("holding-0050")
        compose.onNodeWithText("銀行交割　$settlement").performScrollTo().assertIsDisplayed()
        button("investment-update-price")
        field("investment-price", "110")
        save()
        compose.onNodeWithTag("investment-detail-summary").assert(hasAnyDescendant(hasText("95")))
        compose.captureValidation("stock-gain-breakdown")
        button("investment-event-${buy.id}")
        field("investment-shares", "20")
        save()
        assertEquals(2, snapshot.investments.size)
        assertEquals(20, snapshot.investments.first().shares)
        compose.onNodeWithTag("investment-detail-summary").assert(hasAnyDescendant(hasText("195")))
    }

    @Test fun brokerDepositPurchaseDividendAndSaleStayInBrokerWallet() {
        show()
        button("investment-add")
        choose("紀錄類型", "入金")
        field("investment-amount", "2000")
        choose("由哪個銀行轉入券商", bank.name)
        save()
        button("investment-add")
        field("investment-symbol", "2330")
        field("investment-shares", "10")
        field("investment-price", "100")
        choose("交割帳戶", "券商現金")
        save()
        button("holding-2330")
        button("investment-add-selected")
        choose("紀錄類型", "配息")
        field("investment-amount", "25")
        choose("股息入帳帳戶", "券商現金")
        save()
        button("investment-sell-selected")
        field("investment-shares", "4")
        field("investment-price", "110")
        compose.onNodeWithContentDescription("交割帳戶").assertTextContains("券商現金")
        save()
        val p = Investments.portfolio(snapshot)
        assertEquals(146_500L, p.brokerCashMinor)
        assertEquals(6L, p.positions.single().shares)
        assertEquals(2_500L, p.positions.single().dividendsMinor)
        assertEquals(4_000L, p.positions.single().realizedMinor)
        assertTrue(snapshot.transactions.isEmpty())
    }

    @Test fun historyRespectsHiddenAmountsAndRequiresConfirmationToDelete() {
        val event = InvestmentEvent("deposit", "2026-05-01", InvestmentKind.DEPOSIT,
            amountMinor = 123_400, bankAccountId = bank.id)
        snapshot = snapshot.copy(investments = listOf(event))
        show(hidden = true)
        compose.onNodeWithText("1,234", substring = true).assertDoesNotExist()
        button("investment-history")
        compose.onNodeWithText("1,234", substring = true).assertDoesNotExist()
        button("investment-event-deposit")
        button("investment-delete")
        compose.onNodeWithText("取消").performClick()
        assertEquals(1, snapshot.investments.size)
        button("investment-delete")
        compose.onNodeWithTag("investment-confirm-delete").performClick()
        compose.onNodeWithText("尚無投資紀錄").assertExists()
        assertTrue(snapshot.investments.isEmpty())
    }
}
