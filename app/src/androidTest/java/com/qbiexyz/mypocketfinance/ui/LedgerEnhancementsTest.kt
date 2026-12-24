package com.qbiexyz.mypocketfinance.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.MainActivity
import com.qbiexyz.mypocketfinance.backup.BackupManager
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.data.LedgerRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.io.File

/** Synthetic ledger only; cloud credentials and the installed release are never used. */
@RunWith(AndroidJUnit4::class)
class LedgerEnhancementsTest {
    @get:Rule val defaultAccount = EntryDefaultRule("card")
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var context: Context
    private lateinit var repository: LedgerRepository
    private var scenario: ActivityScenario<MainActivity>? = null
    private var safe = false
    private val date = LocalDate.now(ZoneId.of("Asia/Taipei")).toString()

    @Before fun seed() {
        context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        assertFalse(BackupManager(context).connected())
        repository = LedgerRepository.get(context)
        safe = true
        val snapshot = LedgerSnapshot(
            accounts = listOf(Account("sh", "上海商業銀行", AccountKind.BANK, 999_000), Account("bank", "玉山銀行", AccountKind.BANK, 300_000), Account("post", "郵局", AccountKind.BANK, 0), Account("cash", "現金", AccountKind.CASH, 10_000), Account("card", "玉山Unicard", AccountKind.CREDIT, 0)),
            categories = listOf(Category("meal", "飲食", "餐飲"), Category("drink", "飲食", "飲料"), Category("ride", "交通", "車資")),
            transactions = listOf(
                Transaction("income", date, TransactionType.INCOME, "測試收入", 100_000, toAccountId = "bank"),
                Transaction("meal", date, TransactionType.EXPENSE, "測試餐飲", 10_000, fromAccountId = "card", categoryId = "meal"),
                Transaction("ride", date, TransactionType.EXPENSE, "測試車資", 5_000, fromAccountId = "cash", categoryId = "ride"),
                Transaction("transfer", date, TransactionType.TRANSFER, "測試轉帳", 20_000, fromAccountId = "bank", toAccountId = "cash"),
                Transaction("repay", date, TransactionType.REPAYMENT, "測試繳卡費", 7_000, fromAccountId = "bank", toAccountId = "card")
            ) + (1L..5L).flatMap { offset ->
                val oldDate = LocalDate.parse(date).minusMonths(offset).withDayOfMonth(1).toString()
                val amount = offset * 100_000L
                listOf(
                    Transaction("old-income-$offset", oldDate, TransactionType.INCOME, "測試歷史收入", amount, toAccountId = "bank"),
                    Transaction("old-expense-$offset", oldDate, TransactionType.EXPENSE, "測試歷史支出", amount, fromAccountId = "bank", categoryId = "meal")
                )
            },
            favorites = listOf(Favorite("fav", "常用現金餐飲", TransactionType.EXPENSE, 12_300, "cash", categoryId = "meal"))
        )
        runBlocking { repository.replace(snapshot, requireEmpty = false) }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        // A cold launch first renders FinanceViewModel's empty initial snapshot. Wait for the
        // seeded ledger to reach the UI, rather than treating Compose idleness as DB readiness.
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("current-assets") and hasAnyDescendant(hasText("NT$ 13,970")))
                .fetchSemanticsNodes().size == 1
        }
        compose.waitForIdle()
    }

    @After fun clean() {
        scenario?.close()
        if (safe) {
            check(context.packageName == "com.qbiexyz.mypocketfinance.debug")
            check(!BackupManager(context).connected())
            runBlocking { repository.replace(LedgerSnapshot(), requireEmpty = false) }
        }
    }

    @Test fun preferredDefaultAndQuickNameChangeOnlyTitleAndRetainExistingChoices() {
        compose.onNodeWithContentDescription("記一筆").performClick()
        field("金額").performTextInput("88")
        field("項目名稱").performTextInput("自行輸入")
        compose.onNodeWithContentDescription("填入常用名稱 飲料").performScrollTo().performClick()
        field("項目名稱").assertTextContains("飲料")
        field("金額").assertTextContains("88")
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().assert(hasText("玉山Unicard（信用卡）"))
        screenshot("quick-entry")
        compose.onNodeWithContentDescription("付款帳戶").performClick()
        val order = listOf("玉山Unicard（信用卡）", "現金", "上海商業銀行", "玉山銀行", "郵局")
        val positions = order.map { label -> compose.onNode(hasText(label, substring = false) and hasAnyAncestor(hasTestTag("account-options"))).fetchSemanticsNode().boundsInRoot.top }
        assertTrue("Picker must use the requested ordering", positions.zipWithNext().all { (a, b) -> a < b })
        compose.onNodeWithTag("account-option-cash").performClick()
        compose.onNodeWithContentDescription("填入常用名稱 吃").performScrollTo().performClick()
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().assert(hasText("現金"))
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("放棄離開", substring = false).performClick()
        assertEquals(15, ledger().transactions.size)

        nav("交易")
        listItem("transactions-list", hasText("測試車資", substring = false)).performClick()
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().assert(hasText("現金"))
        compose.onNodeWithContentDescription("關閉").performClick()
        nav("總覽")
        compose.onNodeWithText("常用現金餐飲", substring = false).assertDoesNotExist()
        compose.onNodeWithTag("entry-fab").performClick()
        compose.onNodeWithTag("entry-apply-favorite").performClick()
        compose.onNodeWithTag("favorite-option-fav").assert(hasText("常用現金餐飲")).performClick()
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().assert(hasText("現金"))
        field("金額").assertTextContains("123.00")
    }

    @Test fun filtersTotalsAndCategoryNavigationUseSameRowsWithoutDoubleCounting() {
        nav("交易")
        listItem("transactions-list", hasText("篩選結果 · 5 筆", substring = false)).assertIsDisplayed()
        listItem("transactions-list", hasTestTag("totals-details")).performClick()
        compose.onNodeWithTag("filtered-totals").assert(hasAnyDescendant(hasText("轉帳 200 · 繳卡費 70")))
        openFilters()
        compose.onNodeWithTag("account-filter").performScrollTo().performClick()
        compose.onNodeWithTag("filter-account-cash").performScrollTo().performClick()
        compose.onNodeWithTag("filter-account-bank").performScrollTo().performClick()
        finishFilters()
        listItem("transactions-list", hasText("篩選結果 · 4 筆", substring = false)).assertIsDisplayed()
        openFilters()
        compose.onNodeWithTag("type-TRANSFER").performClick()
        finishFilters()
        listItem("transactions-list", hasText("篩選結果 · 1 筆", substring = false)).assertIsDisplayed()
        listItem("transactions-list", hasTestTag("daily-$date")).assert(hasAnyDescendant(hasText("轉帳 200 · 繳卡費 0")))
        compose.onNodeWithTag("daily-$date").assert(hasAnyDescendant(hasText("差額", substring = true)).not())
        screenshot("filtered-transactions")
        openFilters()
        compose.onNodeWithTag("clear-filters").performScrollTo().performClick()
        compose.onNodeWithTag("category-filter").performScrollTo().performClick()
        compose.onNodeWithTag("filter-major-飲食").performScrollTo().performClick()
        finishFilters()
        listItem("transactions-list", hasText("篩選結果 · 1 筆", substring = false)).assertIsDisplayed()
        listItem("transactions-list", hasText("測試餐飲", substring = false)).assertIsDisplayed()
        openFilters()
        compose.onNodeWithTag("type-INCOME").performClick()
        finishFilters()
        listItem("transactions-list", hasText("測試收入", substring = false)).assertIsDisplayed()

        nav("總覽")
        listItem("overview-list", hasTestTag("expense-slice-飲食")).performClick()
        listItem("overview-list", hasTestTag("expense-transactions")).performClick()
        listItem("transactions-list", hasText("篩選結果 · 1 筆", substring = false)).assertIsDisplayed()
        listItem("transactions-list", hasText("測試餐飲", substring = false)).assertIsDisplayed()
        openFilters()
        compose.onNodeWithTag("category-filter").assert(hasText("飲食"))
        finishFilters()
    }

    @Test fun overviewRangeAndMinorReachTransactionsAndReturnWithoutChangingTheRegularTab() {
        val current = java.time.YearMonth.parse(date.take(7))
        val previous = current.minusMonths(1)
        runBlocking { repository.mutate { source -> source.copy(transactions = source.transactions.map {
            if (it.id == "meal") it.copy(amountMinor = 15_000, categoryId = null, splits = listOf(
                TransactionSplit("meal-part", "meal", 10_000), TransactionSplit("ride-part", "ride", 5_000)
            )) else it
        }) } }
        listItem("overview-list", hasTestTag("overview-custom")).performClick()
        compose.onNodeWithTag("start-choose-month").performClick()
        compose.onNodeWithTag("month-year").performTextReplacement(previous.year.toString())
        compose.onNodeWithTag("month-option-${previous.monthValue}").performClick()
        compose.onNodeWithTag("apply-range").performClick()
        listItem("overview-list", hasTestTag("expense-slice-飲食")).performClick()
        listItem("overview-list", hasTestTag("expense-slice-meal")).performClick()
        listItem("overview-list", hasTestTag("expense-transactions")).performClick()
        listItem("transactions-list", hasTestTag("transactions-period")).assert(hasText("$previous ～ $current"))
        listItem("transactions-list", hasText("篩選結果 · 2 筆", substring = false)).assertIsDisplayed()
        compose.onNodeWithTag("filtered-totals").assert(hasAnyDescendant(hasText("1,100")))
        listItem("transactions-list", hasText("本次分類 100", substring = false)).assertIsDisplayed()
        listItem("transactions-list", hasTestTag("transactions-back")).performClick()
        listItem("overview-list", hasTestTag("overview-period")).assert(hasText("$previous ～ $current"))
        listItem("overview-list", hasTestTag("expense-slice-meal")).assertExists()
        nav("交易")
        listItem("transactions-list", hasText("篩選結果 · 5 筆", substring = false)).assertIsDisplayed()
        compose.onNodeWithTag("transactions-period").assertDoesNotExist()
        assertEquals(15, ledger().transactions.size)
    }

    @Test fun categoryDrilldownKeepsOtherGroupsAndMonthOutsideTheMenu() {
        nav("交易")
        compose.onNodeWithTag("category-filter").assertDoesNotExist()
        compose.onNodeWithTag("type-INCOME").assertDoesNotExist()
        compose.onNodeWithContentDescription("上一個月").assertIsDisplayed()
        openFilters()
        compose.onNodeWithTag("category-filter").performScrollTo().performClick()
        compose.onNodeWithTag("filter-minor-meal").assertDoesNotExist()
        compose.onNodeWithTag("filter-major-飲食").performScrollTo().performClick()
        compose.onNodeWithTag("filter-major-交通").performScrollTo().performClick()
        compose.onNodeWithTag("filter-major-飲食").performScrollTo().performClick()
        compose.onNodeWithTag("filter-minor-meal").assertIsOn().performClick()
        compose.onNodeWithTag("filter-minor-drink").assertIsOn()
        screenshot("category-drilldown")
        finishFilters()
        listItem("transactions-list", hasText("篩選結果 · 1 筆")).assertIsDisplayed()
        listItem("transactions-list", hasText("測試車資")).assertIsDisplayed()
        openFilters()
        compose.onNodeWithTag("clear-filters").performScrollTo().performClick()
        finishFilters()
        listItem("transactions-list", hasText("篩選結果 · 5 筆")).assertIsDisplayed()
        listItem("transactions-list", hasContentDescription("上一個月")).performClick()
        listItem("transactions-list", hasText("篩選結果 · 2 筆")).assertIsDisplayed()
        screenshot("compact-transactions")
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 30)
    @Test fun pickersReleaseTextFocusAndKeepKeyboardClosedAfterSelectionAndDismissal() {
        compose.onNodeWithContentDescription("記一筆").performClick()
        field("金額").performClick().performTextInput("88")
        awaitKeyboard(true)
        field("金額").assertIsFocused()
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().performClick()
        compose.onNodeWithTag("account-option-cash").performClick()
        field("金額").assertIsNotFocused()
        awaitKeyboard(false)
        field("項目名稱").performScrollTo().performClick().performTextInput("測試焦點")
        awaitKeyboard(true)
        compose.onNodeWithContentDescription("分類").performScrollTo().performClick()
        compose.onNodeWithTag("picker-major-飲食").performScrollTo().performClick()
        field("項目名稱").assertIsNotFocused()
        awaitKeyboard(false)
        compose.onNodeWithTag("picker-minor-meal").performScrollTo().performClick()
        awaitKeyboard(false)
        field("金額").performScrollTo().performClick()
        awaitKeyboard(true)
        compose.onNodeWithContentDescription("選擇日期").performScrollTo().performClick()
        compose.onNodeWithText("取消", substring = false).performClick()
        field("金額").assertIsNotFocused()
        awaitKeyboard(false)
        field("金額").assertTextContains("88")
        field("項目名稱").assertTextContains("測試焦點")
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().assert(hasText("現金"))
        screenshot("entry-after-picker")
        assertEquals(15, ledger().transactions.size)
    }

    @Test fun currentAssetsDoNotFollowMonthAndNamesCanBeAddedReorderedRemoved() {
        compose.onNodeWithTag("current-assets").assert(hasAnyDescendant(hasText("NT$ 13,970")))
        screenshot("current-assets")
        listItem("overview-list", hasTestTag("cashflow-history")).assertIsDisplayed()
        screenshot("six-month-chart")
        listItem("overview-list", hasContentDescription("上一個月")).performClick()
        listItem("overview-list", hasTestTag("current-assets")).assert(hasAnyDescendant(hasText("NT$ 13,970")))
        nav("設定")
        listItem("settings-list", hasText("常用名稱", substring = false)).performClick()
        field("新增常用名稱").performTextInput("早餐")
        compose.onNodeWithText("加入名稱").performClick()
        compose.onNodeWithContentDescription("上移 早餐").performScrollTo().performClick()
        compose.onNodeWithContentDescription("移除名稱 飲料").performScrollTo().performClick()
        compose.onNodeWithText("儲存名稱").performScrollTo().performClick()
        compose.waitUntil(10_000) { ledger().quickNames == listOf("吃", "早餐") }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("關閉").fetchSemanticsNodes().isEmpty() }
        scenario!!.recreate()
        compose.waitForIdle()
        nav("總覽")
        compose.onNodeWithContentDescription("記一筆").performClick()
        compose.onNodeWithContentDescription("填入常用名稱 早餐").performScrollTo().performClick()
        field("項目名稱").assertTextContains("早餐")
        compose.onNodeWithContentDescription("填入常用名稱 飲料").assertDoesNotExist()
    }

    private fun ledger() = runBlocking { repository.snapshot() }
    private fun screenshot(name: String) {
        check(context.packageName == "com.qbiexyz.mypocketfinance.debug")
        compose.waitForIdle()
        val image = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val directory = File(context.cacheDir, "validation-v013").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
    private fun openFilters() = listItem("transactions-list", hasTestTag("transaction-filters")).performClick()
    private fun finishFilters() = compose.onNodeWithTag("finish-filters").performClick()
    @androidx.annotation.RequiresApi(30)
    private fun awaitKeyboard(visible: Boolean) {
        compose.waitUntil(10_000) {
            var shown = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                shown = WindowInspector.getGlobalWindowViews().any { it.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }
            }
            shown == visible
        }
    }
    private fun nav(text: String) { compose.onNode(hasText(text, substring = false) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick(); compose.waitForIdle() }
    private fun field(text: String) = compose.onNode(hasText(text, substring = false) and hasSetTextAction())
    private fun listItem(tag: String, matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag(tag).performScrollToNode(matcher)
        return compose.onNode(matcher).performScrollTo()
    }
}
