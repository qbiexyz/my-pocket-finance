package com.qbiexyz.mypocketfinance.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.MainActivity
import com.qbiexyz.mypocketfinance.backup.BackupManager
import com.qbiexyz.mypocketfinance.backup.BackupCrypto
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.data.LedgerRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.time.YearMonth

/** Real activity + Room + portable encrypted restore, with synthetic data and no cloud credentials. */
@RunWith(AndroidJUnit4::class)
class RefundWorkflowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var context: Context
    private lateinit var repository: LedgerRepository
    private var scenario: ActivityScenario<MainActivity>? = null
    private val month = YearMonth.from(today())
    private val previous = month.minusMonths(1)
    private val fixture = LedgerSnapshot(
        accounts = listOf(Account("card", "玉山信用卡", AccountKind.CREDIT), Account("cash", "現金", AccountKind.CASH, 100_000)),
        categories = listOf(Category("meal", "飲食", "餐飲"), Category("ride", "交通", "車資")),
        transactions = listOf(
            Transaction("expense", previous.atDay(10).toString(), TransactionType.EXPENSE, "測試原消費", 10_000, "card", categoryId = "meal"),
            Transaction("split", previous.atDay(15).toString(), TransactionType.EXPENSE, "測試拆分消費", 20_000, "card", splits = listOf(TransactionSplit("a", "meal", 12_000), TransactionSplit("b", "ride", 8_000)))
        ), planning = PlanningData(budgets = listOf(MonthlyBudget("meal", month.toString(), "飲食", 30_000)))
    )
    @Before fun seed() {
        context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        check(!BackupManager(context).connected())
        repository = LedgerRepository.get(context)
        context.getSharedPreferences("display_preferences", Context.MODE_PRIVATE).edit().putBoolean("overview_hide_amounts", false).commit()
        context.getSharedPreferences("entry_preferences", Context.MODE_PRIVATE).edit().putBoolean("auto_number_keyboard", false).commit()
        runBlocking { repository.replace(fixture, false) }
    }
    @After fun clean() {
        scenario?.close()
        if (::repository.isInitialized) {
            check(!BackupManager(context).connected())
            runBlocking { repository.replace(LedgerSnapshot(), false) }
            context.getSharedPreferences("entry_preferences", Context.MODE_PRIVATE).edit().remove("auto_number_keyboard").commit()
        }
    }
    @Test fun refundCreditsCashAndGroupDeletionRestoresThroughTrashAndEncryptedBackup() {
        launch(); openOriginal("expense")
        compose.onNodeWithTag("add-refund").performScrollTo().performClick()
        compose.onNodeWithTag("refund-amount").performTextReplacement("30")
        compose.onNodeWithContentDescription("退款帳戶").performScrollTo().performClick()
        compose.onNodeWithTag("account-option-cash").performClick()
        screenshot("refund-editor")
        compose.onNodeWithTag("save-refund").performClick()
        waitRows(3)
        val result = read()
        val refund = result.transactions.single { it.type == TransactionType.REFUND }
        assertEquals("expense", refund.refundedTransactionId)
        assertEquals(103_000L, Ledger.balances(result)["cash"])
        assertEquals(-3_000L, Planning.budgetProgress(result, fixture.planning.budgets.single()).spentMinor)
        nav("總覽")
        item("overview-list", "expense-breakdown")
        screenshot("refund-only-overview")
        item("overview-list", "cashflow-history")
        screenshot("negative-trend")
        nav("交易"); item("transactions-list", "transaction-row-expense").performClick()
        compose.onNodeWithText("刪除交易").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-trash-delete").performClick()
        waitRows(1)
        assertEquals(2, read().trash.size)
        nav("設定"); compose.onNodeWithTag("settings-list").performScrollToNode(hasText("垃圾桶", substring = false))
        compose.onNodeWithText("垃圾桶", substring = false).performClick()
        compose.onNodeWithTag("restore-expense").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-restore").performClick()
        waitRows(3)
        val restored = read()
        assertEquals(emptyList<String>(), SnapshotChecks.compare(result, restored))
        val encrypted = BackupCrypto.encrypt(LedgerJson.format.encodeToString(restored).toByteArray(), "testpass".toCharArray())
        val portable = LedgerJson.format.decodeFromString<LedgerSnapshot>(BackupCrypto.decrypt(encrypted, "testpass".toCharArray()).decodeToString())
        runBlocking { repository.replace(portable, false) }
        assertEquals(emptyList<String>(), SnapshotChecks.compare(result, read()))
    }
    @Test fun splitRefundRetainsSelectedOriginalPartAndOverRefundDoesNotWrite() {
        launch(); openOriginal("split")
        compose.onNodeWithTag("add-refund").performScrollTo().performClick()
        compose.onNodeWithTag("refund-part-a").performTextReplacement("25")
        compose.onNodeWithTag("refund-part-b").performTextReplacement("0")
        compose.onNodeWithTag("save-refund").performClick(); waitRows(3)
        val first = read().transactions.single { it.type == TransactionType.REFUND }
        assertEquals(listOf(TransactionSplit("a", "meal", 2_500)), first.splits)
        assertEquals(27_500L, Ledger.balances(read())["card"])
        // A saved refund adds its own tappable history badge inside the original row.
        // Wait for the new row content and invoke the editor action, not the badge.
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("save-refund").fetchSemanticsNodes().isEmpty()
        }
        val original = item("transactions-list", "transaction-row-split")
        compose.onNodeWithTag("refund-status-split", useUnmergedTree = true).assertExists()
        original.performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("add-refund").performScrollTo().performClick()
        compose.onNodeWithTag("refund-part-a").performTextReplacement("100")
        compose.onNodeWithTag("save-refund").performClick()
        compose.onNodeWithTag("refund-error").assertExists()
        compose.onNodeWithTag("refund-part-a").assertIsNotFocused()
        assertEquals(3, read().transactions.size)
        screenshot("split-refund-limit")
    }
    @Test fun calculatorAppliesToDraftAndCancelKeepsLedgerUntouched() {
        launch()
        compose.onNodeWithContentDescription("記一筆").performClick()
        compose.onNodeWithTag("entry-calculator").performClick()
        listOf("1", "2", "+", "3", "×", "4").forEach { compose.onNodeWithTag("calculator-key-$it").performScrollTo().performClick() }
        compose.onNodeWithTag("calculator-result").assertTextContains("= 24")
        compose.onNodeWithTag("calculator-result").performScrollTo()
        screenshot("calculator")
        compose.onNodeWithTag("calculator-apply").performScrollTo().performClick()
        compose.onNodeWithTag("entry-amount").assertTextContains("24.00")
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("放棄離開").performClick()
        assertEquals(fixture.transactions.toSet(), read().transactions.toSet())
    }
    @Test fun bottomFiltersEmptyActionsAndCompactPlanningMenuKeepMonthAndLedger() {
        launch(); nav("交易")
        item("transactions-list", "transaction-search").performTextInput("不存在")
        item("transactions-list", "transaction-filters").performClick()
        compose.onNodeWithTag("type-REFUND").performClick()
        screenshot("filters")
        compose.onNodeWithTag("finish-filters").performClick()
        item("transactions-list", "empty-clear-filters").performClick()
        item("transactions-list", "transaction-search").assertTextContains("")
        item("transactions-list", "choose-month").assertTextContains("${month.year} 年 ${month.monthValue} 月")
        nav("規劃"); compose.onNodeWithTag("planning-tab-1").performClick()
        item("budgets-list", "budget-meal")
        compose.onNodeWithTag("edit-budget-meal").assertDoesNotExist()
        compose.onNodeWithText("預計支出 0（尚未入帳）").assertDoesNotExist()
        screenshot("planning")
        compose.onNodeWithTag("menu-budget-meal").performClick()
        compose.onNodeWithTag("edit-budget-meal").performClick()
        compose.onNodeWithTag("budget-limit").assertTextContains("300.00")
        assertEquals(fixture.transactions.toSet(), read().transactions.toSet())
    }
    private fun read() = runBlocking { repository.snapshot() }
    private fun waitRows(count: Int) { compose.waitUntil(15_000) { read().transactions.size == count }; compose.waitForIdle() }
    private fun launch() { scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java)); compose.waitUntil(15_000) { compose.onAllNodesWithTag("current-assets").fetchSemanticsNodes().isNotEmpty() } }
    private fun nav(label: String) { compose.onNode(hasText(label, substring = false) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick(); compose.waitForIdle() }
    private fun item(list: String, tag: String): SemanticsNodeInteraction { compose.onNodeWithTag(list).performScrollToNode(hasTestTag(tag)); return compose.onNodeWithTag(tag).performScrollTo() }
    private fun openOriginal(id: String) { nav("交易"); compose.chooseTransactionPeriod("all"); item("transactions-list", "transaction-row-$id").performClick() }
    private fun screenshot(name: String) {
        compose.waitForIdle(); val image = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val dir = File(context.cacheDir, "validation-v080").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }; image.recycle()
    }
}
