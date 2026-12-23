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
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class RefinementWorkflowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var context: Context
    private lateinit var repository: LedgerRepository
    private var scenario: ActivityScenario<MainActivity>? = null
    private val expense = Transaction("expense", today().toString(), TransactionType.EXPENSE, "測試餐飲", 10_000, "cash", categoryId = "meal", note = "原消費備註")
    private val refund = Transaction("refund", today().toString(), TransactionType.REFUND, "餐飲退款", 3_000, toAccountId = "cash", categoryId = "meal", refundedTransactionId = "expense")
    private val fixture = LedgerSnapshot(accounts = listOf(Account("cash", "現金", AccountKind.CASH, 100_000)), categories = listOf(Category("meal", "飲食", "餐飲")), transactions = listOf(expense, refund))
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
    @Test fun duplicatePreviewAndCancelRetainDraftThenChangedNameSavesWithoutWarning() {
        launch(); open("expense")
        compose.onNodeWithTag("duplicate-transaction").performScrollTo().performClick()
        compose.onNodeWithText("今天").performScrollTo().performClick()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.onNodeWithText("可能重複記帳").assertIsDisplayed()
        screenshot("duplicate-warning")
        assertEquals(2, read().transactions.size)
        compose.onNodeWithTag("duplicate-preview").performScrollTo().performClick()
        compose.onNodeWithTag("transaction-preview").assertExists()
        compose.onNode(hasText("原消費備註") and hasAnyAncestor(hasTestTag("transaction-preview"))).performScrollTo().assertIsDisplayed()
        screenshot("existing-preview")
        compose.onNodeWithTag("preview-back").performClick()
        compose.onNodeWithTag("duplicate-cancel").assertDoesNotExist()
        compose.onNodeWithTag("entry-title").assertTextContains("測試餐飲")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.onNodeWithTag("duplicate-cancel").performClick()
        compose.onNodeWithTag("entry-title").assertTextContains("測試餐飲").performTextReplacement("另一筆餐飲")
        compose.onNodeWithTag("entry-amount").assertTextContains("100.00")
        compose.onNodeWithTag("save-transaction").performClick()
        waitRows(3)
        assertEquals(expense, read().transactions.single { it.id == expense.id })
        assertEquals(1, read().transactions.count { it.title == "另一筆餐飲" })
    }
    @Test fun explicitDuplicateSaveCreatesNewIdentityWhileEditingOriginalDoesNotWarn() {
        launch(); open("expense")
        compose.onNodeWithTag("entry-note").performScrollTo().performTextReplacement("變更備註")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.waitUntil(10_000) { read().transactions.single { it.id == expense.id }.note == "變更備註" }
        compose.onNodeWithTag("duplicate-save-anyway").assertDoesNotExist()
        open("expense")
        compose.onNodeWithTag("duplicate-transaction").performScrollTo().performClick()
        compose.onNodeWithText("今天").performScrollTo().performClick()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.onNodeWithTag("duplicate-save-anyway").performClick()
        waitRows(3)
        assertEquals(2, read().transactions.count { it.title == expense.title && it.type == TransactionType.EXPENSE })
        assertEquals(83_000L, Ledger.balances(read())["cash"])
    }
    @Test fun originalPreviewPreservesRefundDraftAndBadgesTrackPartialAndFullRefund() {
        launch(); nav("交易")
        item("transaction-row-expense").assertTextContains("−100")
        compose.onNode(hasText("部分退款") and hasAnyAncestor(hasTestTag("refund-status-expense")), useUnmergedTree = true).assertExists()
        open("refund")
        compose.onNodeWithTag("refund-amount").performTextReplacement("40")
        compose.onNodeWithTag("refund-view-original").performScrollTo().performClick()
        screenshot("original-preview")
        compose.onNode(hasText("原消費備註") and hasAnyAncestor(hasTestTag("transaction-preview"))).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("preview-back").performClick()
        compose.onNodeWithTag("refund-amount").assertTextContains("40").assertIsNotFocused()
        assertEquals(refund, read().transactions.single { it.id == refund.id })
        compose.onNodeWithTag("refund-amount").performTextReplacement("100")
        compose.onNodeWithTag("save-refund").performClick()
        compose.waitUntil(10_000) { read().transactions.single { it.id == refund.id }.amountMinor == 10_000L }
        item("transaction-row-expense").assertTextContains("−100")
        compose.onNode(hasText("已全退") and hasAnyAncestor(hasTestTag("refund-status-expense")), useUnmergedTree = true).assertExists()
        screenshot("refund-status")
        assertEquals(expense, read().transactions.single { it.id == expense.id })
    }
    @Test fun undoGroupAndStandaloneRefundPreserveOriginalRowsAndEarlierTrash() {
        val before = Trash.delete(fixture.copy(transactions = fixture.transactions + refund.copy(id = "earlier", amountMinor = 1_000)), "earlier", Instant.now().minusSeconds(120))
        runBlocking { repository.replace(before, false) }
        launch(); open("expense")
        compose.onNodeWithText("刪除交易").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-trash-delete").performClick(); waitRows(0)
        compose.onNodeWithText("撤回").assertIsDisplayed()
        screenshot("undo-group")
        compose.onNodeWithText("撤回").performClick(); waitRows(2)
        assertEquals(emptyList<String>(), SnapshotChecks.compare(before, read()))
        open("refund")
        compose.onNodeWithText("刪除退款").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-trash-delete").performClick(); waitRows(1)
        assertEquals(expense, read().transactions.single())
        compose.onNodeWithText("撤回").performClick(); waitRows(2)
        assertEquals(emptyList<String>(), SnapshotChecks.compare(before, read()))
    }
    @Test fun compactPeriodAndFiltersRemainOutsidePanelAndPreserveQuery() {
        launch(); nav("交易")
        item("transaction-search").performTextInput("測試")
        compose.chooseTransactionPeriod("all")
        item("transactions-all-period").assertTextContains("全部月份")
        item("transaction-filters").performClick()
        compose.onNodeWithTag("type-EXPENSE").performClick()
        compose.onNodeWithTag("finish-filters").assertIsDisplayed()
        screenshot("filters")
        compose.onNodeWithTag("finish-filters").performClick()
        item("transaction-search").assertTextContains("測試")
        item("transactions-all-period").assertExists()
        screenshot("compact-period")
        nav("規劃"); compose.onNodeWithTag("planning-tab-1").performClick()
        screenshot("planning-tabs")
        assertEquals(fixture.transactions.toSet(), read().transactions.toSet())
    }
    private fun read() = runBlocking { repository.snapshot() }
    private fun waitRows(n: Int) { compose.waitUntil(15_000) { read().transactions.size == n }; compose.waitForIdle() }
    private fun launch() { scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java)); compose.waitUntil(15_000) { compose.onAllNodesWithTag("current-assets").fetchSemanticsNodes().isNotEmpty() } }
    private fun nav(label: String) { compose.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick(); compose.waitForIdle() }
    private fun item(tag: String): SemanticsNodeInteraction { compose.onNodeWithTag("transactions-list").performScrollToNode(hasTestTag(tag)); return compose.onNodeWithTag(tag).performScrollTo() }
    private fun open(id: String) { nav("交易"); item("transaction-row-$id").performClick() }
    private fun screenshot(name: String) {
        compose.waitForIdle(); val bitmap = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val dir = File(context.cacheDir, "validation-v081").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
    }
}
