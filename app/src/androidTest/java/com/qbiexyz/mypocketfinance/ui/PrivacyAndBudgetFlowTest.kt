package com.qbiexyz.mypocketfinance.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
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
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.time.YearMonth

/** Full activity flows with synthetic data; never configures or calls cloud backup. */
@RunWith(AndroidJUnit4::class)
class PrivacyAndBudgetFlowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var context: Context
    private lateinit var repository: LedgerRepository
    private var scenario: ActivityScenario<MainActivity>? = null
    private var safe = false
    private val month = YearMonth.from(today())
    private val previous = month.minusMonths(1)
    private val fixture = LedgerSnapshot(
        accounts = listOf(Account("cash", "測試現金", AccountKind.CASH, 100_000), Account("bank", "測試銀行", AccountKind.BANK), Account("card", "測試信用卡", AccountKind.CREDIT)),
        categories = listOf(Category("meal", "飲食", "餐飲"), Category("ride", "交通", "車資")),
        transactions = listOf(
            Transaction("split", previous.atDay(10).toString(), TransactionType.EXPENSE, "拆分刷卡", 20_000, "card", splits = listOf(TransactionSplit("s1", "meal", 12_345), TransactionSplit("s2", "ride", 7_655))),
            Transaction("expense", previous.atDay(9).toString(), TransactionType.EXPENSE, "現金餐飲", 3_000, "cash", categoryId = "meal"),
            Transaction("income", previous.atDay(9).toString(), TransactionType.INCOME, "測試收入", 50_000, toAccountId = "bank"),
            Transaction("transfer", previous.atDay(8).toString(), TransactionType.TRANSFER, "測試轉帳", 5_000, "bank", "cash"),
            Transaction("repayment", previous.atDay(8).toString(), TransactionType.REPAYMENT, "測試還款", 10_000, "bank", "card"),
            Transaction("current", month.atDay(1).toString(), TransactionType.EXPENSE, "當月餐飲", 456, "cash", categoryId = "meal")
        ),
        planning = PlanningData(
            rules = listOf(RecurringRule("rule", "測試訂閱", TransactionType.EXPENSE, 789, "cash", "meal", month.atDay(1).toString(), RecurrenceFrequency.MONTHLY)),
            budgets = listOf(MonthlyBudget("current", month.toString(), null, 100_000), MonthlyBudget("total", previous.toString(), null, 100_000), MonthlyBudget("meal", previous.toString(), "飲食", 30_000)),
            goals = listOf(SavingsGoal("goal", "測試目標", 50_000, month.plusMonths(4).atEndOfMonth().toString(), 12_300))
        )
    )

    @Before fun seed() {
        context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        assertFalse(BackupManager(context).connected())
        repository = LedgerRepository.get(context)
        safe = true
        preferences().edit().remove("overview_hide_amounts").commit()
        runBlocking { repository.replace(fixture, requireEmpty = false) }
    }

    @After fun clean() {
        scenario?.close()
        if (safe) {
            check(context.packageName == "com.qbiexyz.mypocketfinance.debug" && !BackupManager(context).connected())
            preferences().edit().remove("overview_hide_amounts").commit()
            runBlocking { repository.replace(LedgerSnapshot(), requireEmpty = false) }
        }
    }

    @Test fun existingHiddenPreferenceAppliesAcrossPagesAndEditorsDoNotResetIt() {
        preferences().edit().putBoolean("overview_hide_amounts", true).commit()
        launch()
        item("overview-list", "current-assets").assert(hasAnyDescendant(hasText("NT$ ••••")))
        nav("交易")
        item("transactions-list", "filtered-totals").assert(hasAnyDescendant(hasText("••••")))
        item("transactions-list", "totals-details").performClick()
        compose.onNodeWithText("轉帳 •••• · 繳卡費 ••••").assertExists()
        item("transactions-list", "transaction-row-current").assert(hasText("−••••"))
        compose.onNodeWithText("收入 •••• · 支出 ••••").assertExists()
        screenshot("transactions-hidden")
        compose.onNodeWithTag("transaction-row-current").performClick()
        compose.onNodeWithTag("entry-amount").assertTextContains("4.56")
        compose.onNodeWithContentDescription("關閉").performClick()
        item("transactions-list", "transaction-row-current").assert(hasText("−••••"))
        nav("帳戶")
        item("accounts-list", "assets-details").performClick()
        compose.onNodeWithText("扣除卡債後").assertExists()
        item("accounts-list", "account-card-cash").assert(hasText("NT$ ••••"))
        item("accounts-list", "account-more-cash").performClick()
        compose.onNodeWithTag("edit-account-cash").performClick()
        compose.onNodeWithTag("account-opening").assertTextContains("1000.00")
        compose.onNodeWithContentDescription("關閉").performClick()
        item("accounts-list", "account-card-cash").assert(hasText("NT$ ••••"))
        nav("規劃")
        item("recurring-list", "due-rule-${month.atDay(1)}").assert(hasAnyDescendant(hasText("${month.atDay(1)} · 支出 NT$ ••••")))
        compose.onNodeWithTag("planning-tab-1").performClick()
        item("budgets-list", "budget-current").assert(hasAnyDescendant(hasText("上限 NT$ ••••")))
        compose.onNodeWithTag("menu-budget-current").performScrollTo().performClick()
        compose.onNodeWithTag("edit-budget-current").performScrollTo().performClick()
        compose.onNodeWithTag("budget-limit").assertTextContains("1000.00")
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithTag("planning-tab-2").performClick()
        item("goals-list", "goal-goal").assert(hasAnyDescendant(hasText("已分配 •••• / 目標 ••••")))
        screenshot("goals-hidden")
        compose.onNodeWithTag("planning-privacy").performClick()
        compose.onNodeWithTag("goal-goal").assert(hasAnyDescendant(hasText("已分配 123 / 目標 500")))
        nav("帳戶")
        item("accounts-list", "account-card-cash").assert(hasText("NT$ 1,015.44"))
        nav("總覽")
        item("overview-list", "current-assets").assert(hasAnyDescendant(hasText("NT$ 1,365.44")))
        assertFalse(preferences().getBoolean("overview_hide_amounts", true))
        scenario!!.recreate()
        item("overview-list", "current-assets").assert(hasAnyDescendant(hasText("NT$ 1,365.44")))
        assertUnchanged()
    }

    @Test fun budgetDrillUsesItsMonthExpenseTypeAndSplitPortionsThenReturnsToSamePosition() {
        launch()
        nav("交易")
        item("transactions-list", "transaction-search").performTextInput("當月")
        nav("規劃")
        compose.onNodeWithTag("planning-tab-1").performClick()
        item("budgets-list", "choose-month").performClick()
        compose.onNodeWithTag("month-year").performTextReplacement(previous.year.toString())
        compose.onNodeWithTag("month-option-${previous.monthValue}").performClick()
        listOf("total" to "230", "meal" to "153.45").forEach { (id, expected) ->
            val entry = item("budgets-list", "budget-transactions-$id")
            entry.assert(hasText("已支出 $expected"))
            val before = entry.fetchSemanticsNode().boundsInRoot.top
            screenshot("budget-$id")
            entry.performClick()
            item("transactions-list", "choose-month").assertTextContains("${previous.year} 年 ${previous.monthValue} 月")
            item("transactions-list", "filtered-totals").assert(hasAnyDescendant(hasText(expected)))
            compose.onNodeWithText("篩選結果 · 2 筆").assertExists()
            item("transactions-list", "remove-filter-type").assertTextContains("支出")
            item("transactions-list", "totals-details").performClick()
            compose.onNodeWithText("轉帳 0 · 繳卡費 0").assertExists()
            item("transactions-list", "transaction-row-split").assert(hasText(if (id == "meal") "−123.45" else "−200"))
            if (id == "meal") compose.onNodeWithTag("transaction-row-split").assert(hasText("整筆 200"))
            screenshot("budget-$id-transactions")
            if (id == "total") item("transactions-list", "transactions-back").performClick()
            else InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.onNodeWithTag("planning-tab-1").assertIsSelected()
            compose.onNodeWithTag("budget-transactions-$id").assertIsDisplayed()
            assertEquals(before, compose.onNodeWithTag("budget-transactions-$id").fetchSemanticsNode().boundsInRoot.top, 2f)
        }
        nav("交易")
        item("transactions-list", "transaction-search").assertTextContains("當月")
        item("transactions-list", "choose-month").assertTextContains("${month.year} 年 ${month.monthValue} 月")
        item("transactions-list", "filtered-totals").assert(hasAnyDescendant(hasText("4.56")))
        compose.onNodeWithText("轉帳及繳卡費各自加總，不重複計入支出。").assertDoesNotExist()
        item("transactions-list", "totals-details").performClick()
        compose.onNodeWithText("轉帳及繳卡費各自加總，不重複計入支出。").assertExists()
        nav("帳戶")
        item("accounts-list", "current-assets")
        compose.onNodeWithText("扣除卡債後").assertDoesNotExist()
        item("accounts-list", "assets-details").performClick()
        compose.onNodeWithText("扣除卡債後").assertExists()
        item("accounts-list", "assets-details").performClick()
        screenshot("accounts-compact")
        nav("交易")
        item("transactions-list", "totals-details").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已展開"))
        compose.onNodeWithTag("totals-details").performClick()
        screenshot("transactions-compact")
        assertUnchanged()
    }

    private fun preferences() = context.getSharedPreferences("display_preferences", Context.MODE_PRIVATE)
    private fun launch() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("current-assets").fetchSemanticsNodes().isNotEmpty() }
    }
    private fun nav(label: String) {
        compose.onNode(hasText(label, substring = false) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        compose.waitForIdle()
    }
    private fun item(list: String, tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag(list).performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag).performScrollTo()
    }
    private fun assertUnchanged() {
        val actual = runBlocking { repository.snapshot() }
        assertEquals(fixture.accounts, actual.accounts)
        assertEquals(fixture.transactions.toSet(), actual.transactions.toSet())
        assertEquals(fixture.planning, actual.planning)
        assertEquals(Ledger.balances(fixture), Ledger.balances(actual))
    }
    private fun screenshot(name: String) {
        compose.waitForIdle()
        val image = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val directory = File(context.cacheDir, "validation-v071").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
}
