package com.qbiexyz.mypocketfinance.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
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
class QuickAccessWorkflowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var context: Context
    private lateinit var repository: LedgerRepository
    private var scenario: ActivityScenario<MainActivity>? = null
    private val date = today().toString()
    private val expense = Transaction("expense", date, TransactionType.EXPENSE, "原消費", 10_000, "cash", categoryId = "meal", note = "朋友的生日聚餐")
    private val refund = Transaction("refund", date, TransactionType.REFUND, "第一次退款", 3_000, toAccountId = "cash", categoryId = "meal", refundedTransactionId = "expense")
    private val split = Transaction("split", date, TransactionType.EXPENSE, "拆分消費", 20_000, "cash", splits = listOf(TransactionSplit("a", "meal", 12_000, "主餐"), TransactionSplit("b", "meal", 8_000, "生日蛋糕")))
    private val fixture = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH, 100_000), Account("bank", "測試銀行", AccountKind.BANK, 100_000), Account("card", "測試信用卡", AccountKind.CREDIT, 100_000), Account("archived", "舊帳戶", AccountKind.BANK, archived = true)),
        categories = listOf(Category("meal", "飲食", "餐飲")),
        transactions = listOf(expense, refund, refund.copy(id = "refund2", title = "第二次退款", amountMinor = 2_000), split) + (1..30).map { Transaction("extra-$it", date, TransactionType.EXPENSE, "一般交易$it", 100, "cash", categoryId = "meal") },
        trash = listOf(DeletedTransaction(refund.copy(id = "old-refund", amountMinor = 500), Instant.now().minusSeconds(120).toString()))
    )
    @Before fun seed() {
        context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        check(!BackupManager(context).connected())
        repository = LedgerRepository.get(context)
        context.getSharedPreferences("display_preferences", Context.MODE_PRIVATE).edit().putBoolean("overview_hide_amounts", false).commit()
        context.getSharedPreferences("entry_preferences", Context.MODE_PRIVATE).edit().putBoolean("auto_number_keyboard", false).commit()
        runBlocking { repository.replace(fixture, false) }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("current-assets").fetchSemanticsNodes().isNotEmpty() }
    }
    @After fun clean() {
        scenario?.close()
        if (::repository.isInitialized) {
            check(!BackupManager(context).connected())
            runBlocking { repository.replace(LedgerSnapshot(), false) }
            context.getSharedPreferences("entry_preferences", Context.MODE_PRIVATE).edit().remove("auto_number_keyboard").commit()
            context.getSharedPreferences("display_preferences", Context.MODE_PRIVATE).edit().putBoolean("overview_hide_amounts", false).commit()
        }
    }

    @Test fun scrollingCollapsesEntryOnBothPagesWithoutLosingItsAction() {
        nav("交易")
        fab("展開")
        compose.onNodeWithTag("transactions-list").performTouchInput { swipeUp() }
        fab("收合"); screenshot("collapsed-entry")
        compose.onNodeWithTag("entry-fab").performClick()
        compose.onNodeWithTag("entry-amount").assertExists()
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithTag("transactions-list").performTouchInput { swipeDown() }
        fab("展開")
        compose.onNodeWithTag("transactions-list").performTouchInput { swipeUp() }
        fab("收合")
        compose.onNodeWithTag("transactions-list").performScrollToIndex(0)
        fab("展開")
        nav("總覽"); fab("展開")
        compose.onNodeWithTag("overview-list").performTouchInput { swipeUp() }
        fab("收合")
        compose.onNodeWithTag("overview-list").performScrollToIndex(0)
        fab("展開")
        assertEquals(emptyList<String>(), SnapshotChecks.compare(fixture, read()))
    }

    @Test fun searchExplainsNoteAndSplitMatchesHighlightsAndClearsWithoutChangingTotals() {
        nav("交易")
        item("transaction-search").performTextInput("生日")
        compose.onNodeWithTag("transactions-list").performScrollToNode(hasTestTag("transaction-row-expense"))
        val note = compose.onNodeWithTag("search-snippet-expense", useUnmergedTree = true)
        note.assertTextContains("備註：…生日聚餐")
        assertTrue(note.fetchSemanticsNode().config[SemanticsProperties.Text].single().spanStyles.isNotEmpty())
        item("transaction-row-split").assertTextContains("−200")
        compose.onNodeWithTag("search-snippet-split", useUnmergedTree = true).assertTextContains("拆分項目：生日蛋糕")
        screenshot("search-snippets")
        item("filtered-totals").assertExists()
        compose.onNodeWithText("篩選結果 · 2 筆").assertExists()
        item("transaction-search")
        compose.onNodeWithContentDescription("清除搜尋").performClick()
        item("transaction-row-split")
        compose.onNodeWithTag("search-snippet-split", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(emptyList<String>(), SnapshotChecks.compare(fixture, read()))
    }

    @Test fun refundListMasksAmountsAndReturnsFromEditWithQueryPeriodAndPosition() {
        nav("交易")
        item("transaction-search").performTextInput("原消費")
        compose.chooseTransactionPeriod("all")
        item("transaction-filters").performClick()
        compose.onNodeWithTag("type-EXPENSE").performClick()
        compose.onNodeWithTag("finish-filters").performClick()
        item("transactions-privacy").performClick()
        val row = item("transaction-row-expense")
        val before = row.fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithTag("refund-status-expense", useUnmergedTree = true).performClick()
        compose.onNodeWithText("原支出 NT$ ••••").assertExists()
        compose.onNodeWithText("剩餘可退 NT$ ••••").assertExists()
        compose.onNodeWithTag("refund-history-old-refund").assertDoesNotExist()
        assertEquals(emptyList<String>(), SnapshotChecks.compare(fixture, read()))
        screenshot("refund-hidden")
        compose.onNodeWithTag("refund-history-privacy").performClick()
        compose.onNodeWithText("已退款 NT$ 50").assertExists()
        compose.onNodeWithText("剩餘可退 NT$ 50").assertExists()
        screenshot("refund-history")
        compose.onNodeWithTag("refund-history-refund").performScrollTo().performClick()
        compose.onNodeWithTag("refund-amount").performTextReplacement("40")
        // Wait for the system IME resize, which is outside Compose's animation clock.
        val saveRefund = compose.onNodeWithTag("save-refund")
        var lastY = Float.NaN
        var stillSince = android.os.SystemClock.elapsedRealtime()
        compose.waitUntil(10_000) {
            val top = saveRefund.fetchSemanticsNode().boundsInRoot.top
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastY != top) { lastY = top; stillSince = now }
            now - stillSince >= 450
        }
        saveRefund.assertIsDisplayed().assertIsEnabled().performClick()
        try {
            compose.waitUntil(15_000) { read().transactions.single { it.id == "refund" }.amountMinor == 4_000L }
        } catch (failure: Throwable) {
            screenshot("refund-save-timeout")
            File(context.cacheDir, "validation-v082/refund-save-timeout.txt").writeText(compose.onAllNodes(isRoot(), useUnmergedTree = true).printToString())
            throw failure
        }
        compose.onNodeWithText("剩餘可退 NT$ 40").assertExists()
        compose.onNodeWithTag("refund-history-back").performClick()
        assertEquals(before, compose.onNodeWithTag("transaction-row-expense").fetchSemanticsNode().boundsInRoot.top, 2f)
        item("transaction-search").assertTextContains("原消費")
        item("transactions-all-period").assertExists()
        item("active-filter-summary").assert(hasAnyDescendant(hasText("支出")))
        assertEquals(expense, read().transactions.single { it.id == expense.id })
    }

    @Test fun deletingFromRefundListReturnsToVisibleUndoAndRestoresExactly() {
        nav("交易"); item("transaction-row-expense")
        compose.onNodeWithTag("refund-status-expense", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("refund-history-refund").performScrollTo().performClick()
        compose.onNodeWithText("刪除退款").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-trash-delete").performClick()
        waitRows(fixture.transactions.size - 1)
        compose.onNodeWithTag("refund-history-back").assertDoesNotExist()
        compose.onNodeWithText("撤回").assertIsDisplayed().performClick()
        waitRows(fixture.transactions.size)
        assertEquals(emptyList<String>(), SnapshotChecks.compare(fixture, read()))
    }

    @Test fun transferPrefillsOnlySourceAndRequiresDestinationBeforePostingOnce() {
        openQuick("bank")
        compose.onNodeWithTag("entry-amount").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNodeWithTag("entry-title").assertTextContains("轉帳")
        compose.onNodeWithTag("entry-amount").performTextReplacement("25")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.onNodeWithText("請選擇收款帳戶。").assertExists()
        assertEquals(fixture.transactions.size, read().transactions.size)
        compose.onNodeWithContentDescription("收款帳戶").performScrollTo().performClick()
        compose.onNodeWithTag("account-option-bank").assertDoesNotExist()
        compose.onNodeWithTag("account-option-card").assertDoesNotExist()
        compose.onNodeWithTag("account-option-cash").performClick()
        screenshot("transfer-shortcut")
        compose.onNodeWithTag("save-transaction").performClick(); waitRows(fixture.transactions.size + 1)
        compose.onNodeWithTag("entry-amount").assertDoesNotExist()
        compose.onNodeWithTag("accounts-list").assertIsDisplayed()
        val saved = read().transactions.single { it.type == TransactionType.TRANSFER }
        assertEquals("bank", saved.fromAccountId); assertEquals("cash", saved.toAccountId)
        assertEquals(2_500L, saved.amountMinor)
        assertEquals(LedgerInsights.totals(fixture.transactions).expenseMinor, LedgerInsights.totals(read().transactions).expenseMinor)
        assertEquals(Ledger.balances(fixture).getValue("bank") - 2_500, Ledger.balances(read()).getValue("bank"))
        assertEquals(Ledger.balances(fixture).getValue("cash") + 2_500, Ledger.balances(read()).getValue("cash"))
    }

    @Test fun repaymentKeepsSelectedCardAndDraftAcrossRecreationAndReducesDebtOnly() {
        openQuick("card")
        compose.onNodeWithTag("entry-amount").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(""))).performTextReplacement("20")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.onNodeWithText("請選擇付款帳戶，也可在此新增。").assertExists()
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().performClick()
        compose.onNodeWithTag("account-option-card").assertDoesNotExist()
        compose.onNodeWithTag("account-option-bank").performClick()
        scenario!!.recreate(); compose.waitForIdle()
        compose.onNodeWithTag("entry-amount").assertTextContains("20")
        compose.onNodeWithContentDescription("還款信用卡").assertTextContains("測試信用卡（信用卡）")
        screenshot("repayment-shortcut")
        compose.onNodeWithTag("save-transaction").performClick(); waitRows(fixture.transactions.size + 1)
        val saved = read().transactions.single { it.type == TransactionType.REPAYMENT }
        assertEquals("bank", saved.fromAccountId); assertEquals("card", saved.toAccountId)
        assertEquals(2_000L, saved.amountMinor)
        assertEquals(Ledger.balances(fixture).getValue("card") - 2_000, Ledger.balances(read()).getValue("card"))
        assertEquals(Ledger.balances(fixture).getValue("bank") - 2_000, Ledger.balances(read()).getValue("bank"))
        assertEquals(LedgerInsights.totals(fixture.transactions).expenseMinor, LedgerInsights.totals(read().transactions).expenseMinor)
    }

    @Test fun abandonedShortcutDoesNotWriteAndArchivedAccountsHaveNoQuickAction() {
        openQuick("cash")
        compose.onNodeWithTag("entry-amount").performTextReplacement("123")
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("繼續編輯").performClick()
        compose.onNodeWithTag("entry-amount").assertTextContains("123")
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("放棄離開").performClick()
        assertEquals(emptyList<String>(), SnapshotChecks.compare(fixture, read()))
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasText("顯示已封存帳戶"))
        compose.onNodeWithText("顯示已封存帳戶").performClick()
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("account-more-archived"))
        compose.onNodeWithTag("account-more-archived").performClick()
        compose.onNodeWithTag("account-quick-archived").assertDoesNotExist()
        compose.onNodeWithText("編輯帳戶").assertExists()
    }

    @Test fun shortcutOpensNumericKeyboardWhenEnabledAndAccountPanelDismissesIt() {
        context.getSharedPreferences("entry_preferences", Context.MODE_PRIVATE).edit().putBoolean("auto_number_keyboard", true).commit()
        scenario!!.recreate(); compose.waitForIdle()
        openQuick("bank")
        compose.onNodeWithTag("entry-amount").assertIsFocused()
        awaitKeyboard(true)
        screenshot("shortcut-keyboard")
        compose.onNodeWithTag("entry-amount").performTextInput("25")
        compose.onNodeWithContentDescription("收款帳戶").performScrollTo().performClick()
        compose.onNodeWithTag("account-option-cash").performClick()
        awaitKeyboard(false)
        compose.onNodeWithTag("entry-amount").assertTextContains("25").assertIsNotFocused()
        assertEquals(emptyList<String>(), SnapshotChecks.compare(fixture, read()))
    }

    private fun awaitKeyboard(expected: Boolean) {
        compose.waitUntil(10_000) {
            var visible = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                visible = android.view.inspector.WindowInspector.getGlobalWindowViews().any { it.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true }
            }
            visible == expected
        }
    }

    private fun read() = runBlocking { repository.snapshot() }
    private fun waitRows(n: Int) { compose.waitUntil(15_000) { read().transactions.size == n }; compose.waitForIdle() }
    private fun nav(label: String) { compose.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick(); compose.waitForIdle() }
    private fun item(tag: String): SemanticsNodeInteraction { compose.onNodeWithTag("transactions-list").performScrollToNode(hasTestTag(tag)); return compose.onNodeWithTag(tag).performScrollTo() }
    private fun fab(state: String) { compose.onNodeWithTag("entry-fab").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state)) }
    private fun openQuick(id: String) {
        nav("帳戶")
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("account-more-$id"))
        compose.onNodeWithTag("account-more-$id").performClick()
        compose.onNodeWithTag("account-quick-$id").performClick()
    }
    private fun screenshot(name: String) {
        compose.waitForIdle(); val bitmap = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val dir = File(context.cacheDir, "validation-v082").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
    }
}
