package com.qbiexyz.mypocketfinance.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.YearMonth

/** Synthetic overview, no production repository, credentials or cloud writes. */
@RunWith(AndroidJUnit4::class)
class OverviewUxTest {
    @get:Rule val compose = createComposeRule()
    private val restoration = StateRestorationTester(compose)
    // Overview month shortcuts and trend presets use the device calendar.
    private val current = YearMonth.from(today())
    private val previous = current.minusMonths(1)
    private val fixture = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH, 100_000), Account("bank", "銀行", AccountKind.BANK), Account("card", "信用卡", AccountKind.CREDIT)),
        categories = listOf(Category("meal", "飲食", "餐飲"), Category("drink", "飲食", "飲料"), Category("ride", "交通", "車資")),
        transactions = listOf(
            Transaction("income", current.atDay(1).toString(), TransactionType.INCOME, "本月收入", 200_000, toAccountId = "bank"),
            Transaction("split", current.atDay(1).toString(), TransactionType.EXPENSE, "拆分刷卡", 20_000, "card", splits = listOf(TransactionSplit("a", "meal", 12_000), TransactionSplit("b", "drink", 3_000), TransactionSplit("c", "ride", 5_000))),
            Transaction("drink", current.atDay(1).toString(), TransactionType.EXPENSE, "飲料", 5_000, "cash", categoryId = "drink"),
            Transaction("old", previous.atEndOfMonth().toString(), TransactionType.EXPENSE, "上月餐飲", 10_000, "cash", categoryId = "meal"),
            Transaction("old-income", previous.atDay(1).toString(), TransactionType.INCOME, "上月收入", 100_000, toAccountId = "bank"),
            Transaction("transfer", current.atDay(1).toString(), TransactionType.TRANSFER, "轉帳", 4_000, "bank", "cash"),
            Transaction("repay", current.atDay(1).toString(), TransactionType.REPAYMENT, "繳卡費", 9_000, "bank", "card")
        )
    )
    private var selection: Triple<String, String?, MonthRange>? = null

    @Before fun resetDisplayPreference() { preferences().edit().remove("overview_hide_amounts").remove("cashflow_expanded").commit() }
    @After fun cleanDisplayPreference() { preferences().edit().remove("overview_hide_amounts").remove("cashflow_expanded").commit() }
    private fun preferences() = InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences("display_preferences", android.content.Context.MODE_PRIVATE)

    @Test fun privacyMasksOverviewTextAndAccessibilityPersistsAndCanBeReversed() {
        show()
        item("overview-privacy").performClick()
        item("current-assets").assert(hasAnyDescendant(hasText("NT$ ••••")))
        item("overview-summary").assert(hasAnyDescendant(hasText("NT$ ••••")))
        item("expense-slice-飲食").assert(hasText("••••") and hasText("80.0%"))
        item("expense-donut").assert(hasContentDescription("飲食 ••••；交通 ••••"))
        item("trend-collapse").performClick()
        item("trend-selected").assertTextEquals("$current · 收入 •••• · 支出 ••••")
        compose.onNodeWithTag("trend-bar-$current").assert(hasContentDescription("$current，收入 ••••，支出 ••••"))
        screenshot("overview-hidden")
        restoration.emulateSavedInstanceStateRestore()
        item("overview-summary").assert(hasAnyDescendant(hasText("NT$ ••••")))
        compose.runOnIdle { assertTrue(preferences().getBoolean("overview_hide_amounts", false)) }
        item("overview-privacy").performClick()
        item("overview-summary").assert(hasAnyDescendant(hasText("NT$ 1,750")))
        item("expense-slice-飲食").assert(hasText("200"))
        compose.runOnIdle { assertFalse(preferences().getBoolean("overview_hide_amounts", true)) }
    }

    @Test fun summaryComesBeforeDonutAndTrendAndUsesExpenseOnly() {
        show()
        item("overview-summary").assert(hasAnyDescendant(hasText("NT$ 1,750")))
        val summaryPosition = scrollPosition()
        item("expense-donut").assertIsDisplayed()
        val donutPosition = scrollPosition()
        item("expense-breakdown")
        screenshot("overview-donut")
        item("expense-slice-飲食").assert(hasText("200") and hasText("80.0%"))
        item("overview-summary").assert(hasAnyDescendant(hasText("NT$ 1,750")))
        item("cashflow-history").assertIsDisplayed()
        compose.onNodeWithTag("trend-period").assertDoesNotExist()
        item("trend-collapse").performClick()
        item("trend-period")
        assertTrue(summaryPosition < donutPosition && donutPosition < scrollPosition())
        compose.onNodeWithTag("trend-period").assertTextEquals(periodLabel(MonthRange(current.minusMonths(5), current)))
        compose.onNodeWithText("本月預算").assertDoesNotExist()
    }

    @Test fun majorAndMinorDrilldownUseDifferentDenominatorsAndKeepTransactionIdentity() {
        show()
        item("expense-donut").performTouchInput { click(androidx.compose.ui.geometry.Offset(width * .9f, height * .5f)) }
        item("expense-slice-meal").assert(hasText("120") and hasText("60.0%"))
        item("expense-slice-drink").assert(hasText("80") and hasText("40.0%"))
        item("expense-breakdown"); screenshot("overview-minors")
        item("expense-slice-drink").performClick()
        item("expense-transactions").performClick()
        compose.runOnIdle { assertEquals(Triple("飲食", "drink", MonthRange(current)), selection) }
        item("expense-back").performClick()
        item("expense-slice-飲食").assert(hasText("200") and hasText("80.0%"))
    }

    @Test fun rangeAppliesToBothChartAndSummaryAndSurvivesRestorationWithoutChangingTrend() {
        show()
        item("overview-custom").performClick()
        pickRangeMonth("start-", previous)
        compose.onNodeWithTag("apply-range").performClick()
        item("overview-period").assert(hasText(periodLabel(MonthRange(previous, current))))
        item("expense-slice-飲食").assert(hasText("300") and hasText("85.7%"))
        item("overview-summary").assert(hasAnyDescendant(hasText("NT$ 2,650")))
        compose.onNodeWithTag("overview-comparison").assertDoesNotExist()
        item("expense-slice-飲食").performClick()
        restoration.emulateSavedInstanceStateRestore()
        item("expense-transactions").performClick()
        compose.runOnIdle { assertEquals(Triple("飲食", null, MonthRange(previous, current)), selection) }
        item("cashflow-history").assertIsDisplayed()
        item("trend-collapse").performClick()
        item("trend-period").assertTextEquals(periodLabel(MonthRange(current.minusMonths(5), current)))
        screenshot("overview-trend-six")
        item("overview-single").performClick()
        item("overview-summary").assert(hasAnyDescendant(hasText("NT$ 1,750")))
        compose.onNodeWithTag("overview-comparison").assertExists()
    }

    @Test fun invalidRangeCannotApplyAndCancelLeavesBothNumbersUnchanged() {
        show()
        item("overview-custom").performClick()
        pickRangeMonth("start-", current.plusMonths(1))
        compose.onNodeWithTag("range-error").assertIsDisplayed()
        compose.onNodeWithTag("apply-range").assertIsNotEnabled()
        compose.onNodeWithText("取消", substring = false).performClick()
        item("overview-single").assertIsSelected()
        item("overview-summary").assert(hasAnyDescendant(hasText("NT$ 1,750")))
    }

    @Test fun trendPresetsAndCustomAreIndependentOfOverviewMonthAndRange() {
        show()
        item("choose-month").performClick()
        compose.onNodeWithTag("month-year").performTextReplacement(previous.year.toString())
        compose.onNodeWithTag("month-option-${previous.monthValue}").performClick()
        item("trend-window").performClick()
        compose.onNodeWithTag("trend-YEAR").performClick()
        compose.onNodeWithTag("trend-period").assertTextEquals(periodLabel(MonthRange(current.minusMonths(11), current)))
        item("trend-chart").performScrollToNode(hasTestTag("trend-bar-${current.minusMonths(11)}"))
        compose.onNodeWithTag("trend-bar-${current.minusMonths(11)}").assertIsDisplayed()
        item("trend-chart").performScrollToNode(hasTestTag("trend-bar-$current"))
        compose.onNodeWithTag("trend-bar-$current").assertIsDisplayed()
        item("cashflow-history"); screenshot("overview-trend-year")
        item("trend-window").performClick(); compose.onNodeWithTag("trend-THIS_YEAR").performClick()
        compose.onNodeWithTag("trend-period").assertTextEquals(periodLabel(MonthRange(YearMonth.of(current.year, 1), current)))
        item("trend-window").performClick(); compose.onNodeWithTag("trend-CUSTOM").performClick()
        pickRangeMonth("start-", previous)
        compose.onNodeWithTag("apply-range").performClick()
        compose.onNodeWithTag("trend-period").assertTextEquals(periodLabel(MonthRange(previous, current)))
        item("overview-single").assertIsSelected()
        item("choose-month").assertTextContains("${previous.year} 年 ${previous.monthValue} 月")
    }

    @Test fun emptyPeriodHasNoMisleadingPieAndIncludesEmptyTrendMonths() {
        show(LedgerSnapshot())
        itemText("這段期間還沒有支出").assertIsDisplayed()
        compose.onNodeWithTag("expense-donut").assertDoesNotExist()
        item("overview-summary").assert(hasAnyDescendant(hasText("NT$ 0")))
        item("cashflow-history").assertIsDisplayed()
        item("trend-collapse").performClick()
        item("trend-selected").assertTextEquals("$current · 收入 0 · 支出 0")
        screenshot("overview-empty")
    }

    @Test fun refundSummaryTracksTheSelectedPortionAndPrivacy() {
        val returned = Refunds.draft(fixture, fixture.transactions.first { it.id == "drink" }, current.atDay(1))
        show(fixture.copy(transactions = fixture.transactions + returned))
        item("expense-net").assert(hasText("退款 50 · 淨支出 200", substring = true))
        item("expense-slice-飲食").performClick()
        item("expense-net").assert(hasText("退款 50 · 淨支出 150", substring = true))
        item("expense-slice-meal").performClick()
        item("expense-net").assert(hasText("退款 0 · 淨支出 120", substring = true))
        item("expense-slice-drink").performClick()
        item("expense-net").assert(hasText("退款 50 · 淨支出 30", substring = true))
        item("overview-privacy").performClick()
        item("expense-net").assert(hasText("退款 •••• · 淨支出 ••••", substring = true))
    }

    @Test fun otherPreservesTheTotalAndExpandsCompleteCategories() {
        val categories = (1..8).map { Category("category-$it", "分類$it", "細項$it") }
        val source = fixture.copy(categories = categories, transactions = categories.mapIndexed { index, category ->
            Transaction(category.id, current.atDay(1).toString(), TransactionType.EXPENSE, category.major, (index+1)*100L, "cash", categoryId = category.id)
        })
        show(source)
        item("expense-other").assert(hasText("6"))
        item("expense-other").performClick()
        item("expense-slice-分類1").assert(hasText("1"))
        screenshot("overview-other")
        item("expense-slice-分類1").performClick()
        item("expense-transactions").performClick()
        compose.runOnIdle { assertEquals("分類1", selection?.first) }
    }

    @Test fun reviewTracksSelectedMonthAndTrendOpensItsOwnMonth() {
        val reviews = mutableListOf<MonthRange?>()
        var trend: YearMonth? = null
        restoration.setContent {
            var month by remember { mutableStateOf(current) }
            PocketFinanceTheme {
                OverviewScreen(fixture, month, { month = it }, {}, {}, { _, _, _ -> },
                    onWeekly = { reviews.add(it) }, onTrendMonth = { trend = it })
            }
        }
        item("local-tools").performClick()
        item("overview-summary").performTouchInput { swipeRight() }
        item("local-tools").performClick()
        compose.runOnIdle { assertEquals(listOf(null, MonthRange(previous)), reviews) }
        item("trend-collapse").performClick()
        item("trend-bar-$current").performClick()
        compose.runOnIdle { assertEquals(current, trend) }
    }

    @Test fun swipeRetainsCurrentAssetsAndDrillsIntoTheSelectedMonth() {
        var drill: Pair<TransactionType, MonthRange>? = null
        restoration.setContent {
            var month by remember { mutableStateOf(current) }
            PocketFinanceTheme {
                OverviewScreen(fixture, month, { month = it }, {}, {}, { _, _, _ -> },
                    onTotals = { type, range -> drill = type to range })
            }
        }
        item("overview-summary").performTouchInput { swipeRight() }
        item("overview-income").performClick()
        compose.runOnIdle { assertEquals(TransactionType.INCOME to MonthRange(previous), drill) }
        item("overview-expense").performClick()
        compose.runOnIdle { assertEquals(TransactionType.EXPENSE to MonthRange(previous), drill) }
        // Opening cash 1,000 + previous month 900 + this month 2,000 - cash 50 - repayment 90.
        item("current-assets").assert(hasAnyDescendant(hasText("NT$ 3,760")))
        item("today-worth").assertTextContains("NT$ 3,650")
        item("trend-collapse").performClick()
        item("trend-period").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        item("trend-period").assertExists()
    }

    @Test fun emptyLedgerHasDistinctNonDestructiveEntryPoints() {
        var created = false
        var restored = false
        compose.setContent {
            PocketFinanceTheme {
                OverviewScreen(LedgerSnapshot(), current, {}, { created = true }, { restored = true }, { _, _, _ -> })
            }
        }
        item("first-account").performClick()
        compose.runOnIdle { assertTrue(created); assertFalse(restored) }
        item("first-restore").performClick()
        compose.runOnIdle { assertTrue(restored) }
    }

    private fun show(source: LedgerSnapshot = fixture) {
        restoration.setContent {
            var monthText by rememberSaveable { mutableStateOf(current.toString()) }
            PocketFinanceTheme { Surface(Modifier.fillMaxSize(), color = Ink) {
                AmountPrivacy { OverviewScreen(source, YearMonth.parse(monthText), { monthText = it.toString() }, {}, {}, { major, category, period -> selection = Triple(major, category, period) }) }
            } }
        }
    }
    private fun scrollPosition() = compose.onNodeWithTag("overview-list").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].value()
    private fun pickRangeMonth(prefix: String, month: YearMonth) {
        compose.onNodeWithTag("${prefix}choose-month").performClick()
        compose.onNodeWithTag("month-year").performTextReplacement(month.year.toString())
        compose.onNodeWithTag("month-option-${month.monthValue}").performClick()
    }
    private fun item(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("overview-list").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag).performScrollTo()
    }
    private fun itemText(text: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("overview-list").performScrollToNode(hasText(text, substring = false))
        return compose.onNodeWithText(text, substring = false).performScrollTo()
    }
    private fun screenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName == "com.qbiexyz.mypocketfinance.debug")
        compose.waitForIdle()
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(context.cacheDir, "validation-v060").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
}
