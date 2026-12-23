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
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** Runs the real dark Scaffold with a synthetic debug ledger and no cloud credentials. */
@RunWith(AndroidJUnit4::class)
class SplitWorkflowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var context: Context
    private lateinit var repository: LedgerRepository
    private var scenario: ActivityScenario<MainActivity>? = null
    private var safe = false
    private val date = LocalDate.now(ZoneId.of("Asia/Taipei")).toString()
    private val fixture get() = LedgerSnapshot(
        accounts = listOf(Account("cash", "測試現金", AccountKind.CASH, 1_000_000), Account("card", "測試信用卡", AccountKind.CREDIT)),
        categories = listOf(Category("meal", "飲食", "餐飲"), Category("ride", "交通", "車資"))
    )

    @Before fun seed() {
        context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        assertFalse(BackupManager(context).connected())
        repository = LedgerRepository.get(context)
        safe = true
        runBlocking { repository.replace(fixture, requireEmpty = false) }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("current-assets") and hasAnyDescendant(hasText("NT$ 10,000"))).fetchSemanticsNodes().size == 1 }
    }

    @After fun clean() {
        scenario?.close()
        if (safe) {
            check(context.packageName == "com.qbiexyz.mypocketfinance.debug")
            check(!BackupManager(context).connected())
            runBlocking { repository.replace(LedgerSnapshot(), requireEmpty = false) }
        }
    }

    @Test fun cashSplitRejectsWrongSumSurvivesRecreationAndEditsWithoutDoubleCounting() {
        newSplit("合成現金拆分", "測試現金")
        fillPart(0, "200", "飲食", "餐飲", "合成餐點")
        fillPart(1, "200", "交通", "車資", "合成車票")
        compose.onNodeWithTag("save-transaction").assertIsDisplayed().performClick()
        compose.onNodeWithTag("transaction-form-error").assertTextContains("拆分合計必須等於整筆金額", substring = true)
        assertTrue(ledger().transactions.isEmpty())
        compose.onNodeWithTag("fill-split-1").performScrollTo().performClick()
        compose.onNodeWithTag("split-amount-1").assertTextContains("300.00")
        compose.onNodeWithText("同時存為常用項目", substring = false).assertDoesNotExist()
        compose.onNodeWithTag("toggle-split-0").performScrollTo().performClick()
        compose.onNodeWithTag("split-title-0").assertDoesNotExist()
        compose.onNodeWithTag("toggle-split-0").assertTextContains("合成餐點")
        scenario!!.recreate()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("split-amount-1").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag("split-amount-1").performScrollTo().assertTextContains("300.00")
        compose.onNodeWithTag("split-title-0").assertDoesNotExist()
        compose.onNodeWithTag("toggle-split-0").performScrollTo().performClick()
        compose.onNodeWithTag("split-title-0").performScrollTo().assertTextContains("合成餐點")
        compose.onNodeWithTag("split-sum").performScrollTo().assert(hasAnyDescendant(hasText("金額相符 · 2 筆拆分")))
        screenshot("split-editor")
        saveAndWait(1)
        val original = ledger().transactions.single()
        assertEquals("cash", original.fromAccountId)
        assertEquals(950_000L, Ledger.balances(ledger()).getValue("cash"))
        assertEquals(0L, Ledger.balances(ledger()).getValue("card"))
        assertNull(original.categoryId)
        assertEquals(listOf(20_000L, 30_000L), original.splits.map { it.amountMinor })

        nav("交易")
        listItem("transactions-list", hasText("合成現金拆分", substring = false)).performClick()
        compose.onNodeWithTag("split-amount-0").assertDoesNotExist()
        compose.onNodeWithTag("split-amount-1").assertDoesNotExist()
        compose.onNodeWithTag("toggle-split-0").performScrollTo().performClick()
        compose.onNodeWithTag("split-amount-0").performScrollTo().performTextReplacement("150")
        compose.onNodeWithTag("toggle-split-1").performScrollTo().performClick()
        compose.onNodeWithTag("fill-split-1").performScrollTo().performClick()
        compose.onNodeWithTag("split-title-0").performScrollTo().performTextReplacement("更新餐點")
        saveAndWait(1)
        val updated = ledger().transactions.single()
        assertEquals(original.splits.map { it.id }, updated.splits.map { it.id })
        assertEquals(original.createdAt, updated.createdAt)
        assertEquals(listOf(15_000L, 35_000L), updated.splits.map { it.amountMinor })
        assertEquals(950_000L, Ledger.balances(ledger()).getValue("cash"))

        nav("總覽")
        // Set the chart range explicitly: the ledger day and device month can differ at midnight.
        listItem("overview-list", hasTestTag("trend-window")).performClick()
        compose.onNodeWithTag("trend-CUSTOM").performClick()
        val transactionMonth = YearMonth.parse(date.take(7))
        for (prefix in listOf("start-", "end-")) {
            compose.onNodeWithTag("${prefix}choose-month").performScrollTo().performClick()
            compose.onNodeWithTag("month-year").performTextReplacement(transactionMonth.year.toString())
            compose.onNodeWithTag("month-option-${transactionMonth.monthValue}").performClick()
        }
        compose.onNodeWithTag("apply-range").performClick()
        listItem("overview-list", hasContentDescription("${YearMonth.parse(date.take(7))}，收入 0，支出 500")).assertIsDisplayed()
        screenshot("split-month-chart")
        listItem("overview-list", hasTestTag("expense-slice-飲食")).assert(hasText("150")).performClick()
        listItem("overview-list", hasTestTag("expense-transactions")).performClick()
        listItem("transactions-list", hasText("篩選結果 · 1 筆", substring = false)).assertIsDisplayed()
        compose.onNodeWithTag("filtered-totals").assert(hasAnyDescendant(hasText("150")))
        listItem("transactions-list", hasTestTag("daily-$date")).assert(hasAnyDescendant(hasText("收入 0 · 支出 150")))
        listItem("transactions-list", hasText("本次分類 150", substring = false)).assertIsDisplayed()
        compose.onNodeWithText("整筆 500", substring = false).assertIsDisplayed()
        screenshot("split-filtered-totals")
        val summary = Ledger.monthSummary(ledger(), date.take(7))
        assertEquals(50_000L, summary.expenseMinor)
        assertEquals(15_000L, summary.categoryTotals["meal"])
        assertEquals(35_000L, summary.categoryTotals["ride"])
    }

    @Test fun invalidCollapsedPartReopensOnEverySaveAttemptWithoutDiscardingOtherParts() {
        newSplit("合成拆分驗證", "測試現金")
        fillPart(0, "0", "飲食", "餐飲", "待修正餐點")
        fillPart(1, "300", "交通", "車資", "保留車票")
        compose.onNodeWithTag("toggle-split-0").performScrollTo().performClick()
        compose.onNodeWithTag("split-amount-0").assertDoesNotExist()
        repeat(2) { attempt ->
            compose.onNodeWithTag("save-transaction").assertIsDisplayed().performClick()
            compose.onNodeWithTag("split-amount-0").assertExists().assertTextContains("0")
            compose.onNodeWithTag("transaction-form-error").assertTextContains("第 1 筆拆分金額必須大於 0", substring = true)
            assertTrue(ledger().transactions.isEmpty())
            if (attempt == 0) compose.onNodeWithTag("toggle-split-0").performScrollTo().performClick()
        }
        compose.onNodeWithTag("split-amount-0").performScrollTo().performTextReplacement("200")
        compose.onNodeWithTag("split-title-1").performScrollTo().assertTextContains("保留車票")
        saveAndWait(1)
        assertEquals(listOf("待修正餐點", "保留車票"), ledger().transactions.single().splits.map { it.title })
        assertEquals(listOf(20_000L, 30_000L), ledger().transactions.single().splits.map { it.amountMinor })
    }

    @Test fun creditSplitPostsOnceAndDeleteMovesEveryPartTogether() {
        newSplit("合成刷卡拆分", "測試信用卡（信用卡）")
        fillPart(0, "125", "飲食", "餐飲", "刷卡餐點")
        fillPart(1, "375", "交通", "車資", "刷卡車票")
        saveAndWait(1)
        val tx = ledger().transactions.single()
        assertEquals(50_000L, Ledger.balances(ledger()).getValue("card"))
        assertEquals(1_000_000L, Ledger.balances(ledger()).getValue("cash"))
        assertEquals(50_000L, LedgerInsights.totals(ledger().transactions).expenseMinor)
        nav("交易")
        listItem("transactions-list", hasText("合成刷卡拆分", substring = false)).performClick()
        compose.onNodeWithText("刪除交易", substring = false).performScrollTo().performClick()
        compose.onNodeWithText("整筆交易與 2 筆拆分會一起移入垃圾桶。", substring = true).assertExists()
        screenshot("split-delete-confirmation")
        compose.onNodeWithTag("confirm-trash-delete").performClick()
        // Both the confirmation and editor must close. The undo snackbar can still be visible.
        compose.waitUntil(10_000) {
            ledger().transactions.isEmpty() && ledger().trash.size == 1 &&
                compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(tx, ledger().trash.single().transaction)
        assertEquals(0L, Ledger.balances(ledger()).getValue("card"))
        nav("設定")
        listItem("settings-list", hasText("垃圾桶", substring = false)).performClick()
        compose.onNodeWithTag("trash-${tx.id}").performScrollTo().assertExists()
        screenshot("split-trash")
        compose.onNodeWithTag("restore-${tx.id}").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-restore").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            ledger().trash.isEmpty() && ledger().transactions.singleOrNull() == tx &&
                compose.onAllNodesWithTag("trash-empty").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("trash-empty").assertExists()
        assertEquals(50_000L, Ledger.balances(ledger()).getValue("card"))
    }

    private fun newSplit(title: String, account: String) {
        compose.onNodeWithContentDescription("記一筆").performClick()
        field("金額").performTextInput("500")
        field("項目名稱").performTextInput(title)
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().performClick()
        compose.onNode(hasText(account, substring = false) and hasAnyAncestor(hasTestTag("account-options"))).performClick()
        compose.onNodeWithTag("split-category").performScrollTo().performClick()
        compose.onNode(hasText("支出", substring = false) and isSelected()).performScrollTo().performClick()
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().assertTextContains(account)
    }
    private fun fillPart(index: Int, amount: String, major: String, minor: String, title: String) {
        compose.onNodeWithTag("split-amount-$index").performScrollTo().performTextReplacement(amount)
        compose.onNodeWithContentDescription("第 ${index + 1} 筆分類").performScrollTo().performClick()
        compose.onNodeWithTag("picker-major-$major").performScrollTo().performClick()
        compose.onNodeWithTag("picker-minor-${fixture.categories.single { it.major == major && it.minor == minor }.id}").performScrollTo().performClick()
        compose.onNodeWithTag("split-title-$index").performScrollTo().performTextReplacement(title)
    }
    private fun saveAndWait(count: Int) {
        compose.onNodeWithTag("save-transaction").assertIsDisplayed().performClick()
        compose.waitUntil(10_000) { ledger().transactions.size == count && compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
    }
    private fun ledger() = runBlocking { repository.snapshot() }
    private fun field(text: String) = compose.onNode(hasText(text, substring = false) and hasSetTextAction())
    private fun nav(text: String) { compose.onNode(hasText(text, substring = false) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick(); compose.waitForIdle() }
    private fun listItem(list: String, matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag(list).performScrollToNode(matcher)
        return compose.onNode(matcher).performScrollTo()
    }
    private fun screenshot(name: String) {
        check(context.packageName == "com.qbiexyz.mypocketfinance.debug")
        compose.waitForIdle()
        val bitmap = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val directory = File(context.cacheDir, "validation-v031").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
