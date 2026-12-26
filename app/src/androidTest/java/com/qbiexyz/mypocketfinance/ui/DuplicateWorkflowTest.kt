package com.qbiexyz.mypocketfinance.ui

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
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

@RunWith(AndroidJUnit4::class)
class DuplicateWorkflowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var context: Context
    private lateinit var repository: LedgerRepository
    private var scenario: ActivityScenario<MainActivity>? = null
    private var safe = false
    private val date = today().minusMonths(1).toString()
    private val fixture = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH, 100_000), Account("bank", "銀行", AccountKind.BANK, 200_000), Account("card", "信用卡", AccountKind.CREDIT)),
        categories = listOf(Category("meal", "飲食", "餐飲"), Category("drink", "飲食", "飲料")),
        transactions = listOf(
            Transaction("expense", date, TransactionType.EXPENSE, "舊餐飲", 12_300, "card", categoryId = "meal", note = "保留備註", source = mapOf("sheet" to "synthetic")),
            Transaction("split", date, TransactionType.EXPENSE, "舊拆分", 10_000, "cash", splits = listOf(TransactionSplit("a", "meal", 7_000, "主餐"), TransactionSplit("b", "drink", 3_000, "飲料"))),
            Transaction("income", date, TransactionType.INCOME, "舊收入", 50_000, toAccountId = "bank"),
            Transaction("transfer", date, TransactionType.TRANSFER, "舊轉帳", 1_000, "bank", "cash"),
            Transaction("repay", date, TransactionType.REPAYMENT, "舊繳卡費", 2_000, "bank", "card")
        )
    )
    @Before fun seed() {
        context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        assertFalse(BackupManager(context).connected())
        repository = LedgerRepository.get(context); safe = true
        runBlocking { repository.replace(fixture, requireEmpty = false) }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        nav("交易")
        compose.chooseTransactionPeriod("all")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("篩選結果 · 5 筆").fetchSemanticsNodes().size == 1 }
    }
    @After fun clean() {
        scenario?.close()
        if (safe) { check(context.packageName.endsWith(".debug")); runBlocking { repository.replace(LedgerSnapshot(), requireEmpty = false) } }
    }

    @Test fun duplicateUsesCurrentFieldsWithoutSavingOriginalAndPersistsOnlyAfterConfirmation() {
        open("舊餐飲")
        compose.onNodeWithTag("entry-title").performTextReplacement("複製餐飲")
        compose.onNodeWithTag("entry-title").performImeAction()
        waitForKeyboardToClose()
        copy()
        screenshot("duplicate-draft")
        compose.onNodeWithTag("entry-title").assertTextContains("複製餐飲")
        compose.onNodeWithTag("entry-amount").assertTextContains("123")
        compose.onNodeWithTag("entry-date").performScrollTo().assert(hasAnyDescendant(hasText(today().toString())))
        compose.onNodeWithTag("entry-note").assertTextContains("保留備註")
        assertEquals(fixture.transactions.toSet(), ledger().transactions.toSet())
        save(6)
        val draft = ledger().transactions.single { it.id !in fixture.transactions.map { tx -> tx.id } }
        assertEquals("複製餐飲", draft.title); assertEquals("card", draft.fromAccountId); assertEquals("meal", draft.categoryId)
        assertEquals(today().toString(), draft.date); assertTrue(draft.source.isEmpty())
        assertEquals(fixture.transactions.first(), ledger().transactions.single { it.id == "expense" })
    }

    @Test fun duplicateDraftSurvivesRecreationAndDiscardDoesNotWriteAnything() {
        open("舊餐飲"); copy()
        scenario!!.recreate(); compose.waitForIdle()
        compose.onNodeWithTag("entry-title").assertTextContains("舊餐飲")
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("尚未儲存", substring = false).assertIsDisplayed()
        compose.onNodeWithText("放棄離開", substring = false).performClick()
        assertEquals(fixture.transactions.toSet(), ledger().transactions.toSet())
    }

    @Test fun splitCopiesKeepThePartsButUseIndependentIdsAndOneAccountMovement() {
        open("舊拆分"); copy()
        compose.onNodeWithTag("split-category").performScrollTo().assertIsSelected()
        save(6)
        val draft = ledger().transactions.single { it.id !in fixture.transactions.map { tx -> tx.id } }
        val source = fixture.transactions.single { it.id == "split" }
        assertEquals(source.splits.map { it.copy(id = "") }, draft.splits.map { it.copy(id = "") })
        assertTrue(draft.splits.none { it.id in source.splits.map { part -> part.id } })
        assertEquals(Ledger.balances(fixture).getValue("cash") - 10_000, Ledger.balances(ledger()).getValue("cash"))
    }

    @Test fun incomeTransferAndRepaymentCopiesPreserveBothEndpointsAndTypes() {
        listOf("舊收入", "舊轉帳", "舊繳卡費").forEachIndexed { index, title ->
            open(title); copy(); save(6 + index)
            val source = fixture.transactions.single { it.title == title }
            val draft = ledger().transactions.single { it.title == title && it.id != source.id }
            assertEquals(source.type, draft.type); assertEquals(source.fromAccountId, draft.fromAccountId); assertEquals(source.toAccountId, draft.toAccountId)
            assertEquals(today().toString(), draft.date)
            // The short-lived Edit action can cover the next row at the bottom of the list.
            if (index < 2) compose.waitUntil(10_000) {
                compose.onAllNodesWithText("已記帳", substring = true).fetchSemanticsNodes().isEmpty()
            }
        }
    }

    private fun waitForKeyboardToClose() {
        if (android.os.Build.VERSION.SDK_INT >= 30) compose.waitUntil(10_000) {
            var shown = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                shown = android.view.inspector.WindowInspector.getGlobalWindowViews().any { it.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true }
            }
            !shown
        }
    }

    @Test fun editingPreviousEntryPreservesTheUnsubmittedDraftAndDoesNotDuplicateIt() {
        compose.onNodeWithTag("entry-fab").performClick()
        fun enter(name: String, amount: String) {
            compose.onNodeWithTag("entry-amount").performTextReplacement(amount)
            compose.onNodeWithTag("entry-title").performScrollTo().performTextInput(name)
            compose.onNodeWithTag("entry-title").performImeAction()
            waitForKeyboardToClose()
            compose.onNodeWithTag("quick-category-meal").performScrollTo().performClick()
        }
        enter("前筆早餐", "60")
        compose.onNodeWithTag("save-and-continue").performClick()
        compose.waitUntil(15_000) {
            ledger().transactions.size == 6 && compose.onAllNodesWithTag("edit-previous-entry").fetchSemanticsNodes().isNotEmpty()
        }
        enter("後筆午餐", "95")
        compose.onNodeWithTag("entry-summary-account").performClick()
        compose.onNodeWithTag("account-option-cash").performScrollTo().performClick()
        compose.onNodeWithTag("edit-previous-entry").performClick()
        compose.onNodeWithTag("previous-entry-amount").assertTextContains("60").performTextReplacement("65")
        scenario!!.recreate()
        compose.onNodeWithTag("previous-entry-amount").assertTextContains("65")
        compose.onNodeWithTag("save-previous-entry").performClick()
        compose.waitUntil(15_000) {
            ledger().transactions.any { it.title == "前筆早餐" && it.amountMinor == 6500L } &&
                compose.onAllNodesWithTag("save-previous-entry").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(6, ledger().transactions.size)
        compose.onNodeWithTag("entry-title").performScrollTo().assertTextContains("後筆午餐")
        compose.onNodeWithTag("entry-amount").performScrollTo().assertTextContains("95")
        compose.onNodeWithTag("entry-summary-account").assertTextContains("現金")
        compose.onNodeWithTag("entry-summary-category").assertTextContains("餐飲")
        save(7)
        val lunch = ledger().transactions.single { it.title == "後筆午餐" }
        assertEquals(9500L, lunch.amountMinor)
        assertEquals("cash", lunch.fromAccountId)
        assertEquals("meal", lunch.categoryId)
    }

    @Test fun saveAndContinueOpensEmptyDraftAndEditTargetsTheSecondSave() {
        compose.onNodeWithTag("entry-fab").performClick()
        fun fill(title: String, amount: String) {
            compose.onNodeWithTag("entry-amount").performTextInput(amount)
            compose.onNodeWithTag("entry-title").performTextInput(title)
            compose.onNodeWithTag("entry-title").performImeAction()
            waitForKeyboardToClose()
            compose.onNodeWithTag("quick-category-meal").performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithTag("quick-category-meal").assertIsSelected()
            compose.onNodeWithTag("entry-summary-category").assertExists()
        }
        fill("早餐", "40")
        compose.onNodeWithTag("save-and-continue").performClick()
        compose.waitUntil(10_000) {
            ledger().transactions.size == 6 &&
                compose.onAllNodesWithTag("entry-title").fetchSemanticsNodes().singleOrNull()
                    ?.config?.get(SemanticsProperties.EditableText)?.text == ""
        }
        assertEquals("", compose.onNodeWithTag("entry-amount").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        compose.onNodeWithTag("previous-entry-saved").assertExists()
        fill("午餐", "90")
        save(7)
        compose.onNodeWithText("修改").performClick()
        compose.onNodeWithTag("entry-title").assertTextContains("午餐")
        compose.onNodeWithTag("entry-amount").performTextReplacement("95")
        save(7)
        val saved = ledger().transactions
        assertEquals(4_000L, saved.single { it.title == "早餐" }.amountMinor)
        assertEquals(9_500L, saved.single { it.title == "午餐" }.amountMinor)
    }

    @Test fun longPressCopyCreatesDraftAndCancellingMenuDoesNotOpenEditor() {
        longPress("expense")
        compose.onNodeWithTag("quick-copy-transaction").assertIsDisplayed()
        compose.onNodeWithTag("save-transaction").assertDoesNotExist()
        screenshot("quick-actions")
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("quick-copy-transaction").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("save-transaction").assertDoesNotExist()
        longPress("expense")
        compose.onNodeWithTag("quick-copy-transaction").performClick()
        compose.onNodeWithTag("entry-title").assertTextContains("舊餐飲")
        assertEquals(fixture.transactions.toSet(), ledger().transactions.toSet())
        save(6)
        assertEquals(fixture.transactions.first(), ledger().transactions.single { it.id == "expense" })
        assertEquals(today().toString(), ledger().transactions.single { it.id !in fixture.transactions.map { tx -> tx.id } }.date)
    }

    @Test fun swipeOffersAReusableTemplateWithoutPostingOrChangingBalances() {
        compose.onNodeWithTag("transactions-list").performScrollToNode(hasTestTag("transaction-row-expense"))
        // Stay inside the row, away from Android's edge-back gesture and the floating button.
        compose.onNodeWithTag("transaction-row-expense").performScrollTo().assertIsDisplayed().performTouchInput {
            swipeLeft(startX = width * 0.72f, endX = width * 0.15f)
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("quick-template-transaction").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("quick-template-transaction").performClick()
        compose.onNodeWithTag("entry-title").assertTextContains("舊餐飲")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.waitUntil(10_000) { ledger().favorites.size == 1 && compose.onAllNodesWithTag("save-transaction").fetchSemanticsNodes().isEmpty() }
        val data = ledger()
        assertEquals(null, data.favorites.single().amountMinor)
        assertEquals("card", data.favorites.single().fromAccountId)
        assertEquals(fixture.transactions.toSet(), data.transactions.toSet())
        assertEquals(Ledger.balances(fixture), Ledger.balances(data))
        longPress("split")
        compose.onNodeWithTag("quick-template-transaction").assertDoesNotExist()
    }

    @Test fun longPressRefundStartsFromOriginalPortionsWithoutWriting() {
        longPress("split")
        compose.onNodeWithTag("quick-refund-transaction").performClick()
        compose.onNodeWithTag("refund-view-original").assertTextContains("舊拆分", substring = true)
        compose.onNodeWithTag("refund-part-a").assertTextContains("70")
        compose.onNodeWithTag("refund-part-b").assertTextContains("30")
        assertEquals(fixture.transactions.toSet(), ledger().transactions.toSet())
    }

    @Test fun longPressSplitDeleteRequiresConfirmationAndCanBeRestored() {
        val source = fixture.transactions.single { it.id == "split" }
        val before = Ledger.balances(fixture)
        longPress("split")
        compose.onNodeWithTag("quick-trash-transaction").performClick()
        compose.onNodeWithText("整筆交易與 2 筆拆分會一起移入垃圾桶。", substring = true).assertIsDisplayed()
        compose.onNodeWithText("保留", substring = false).performClick()
        assertEquals(fixture.transactions.toSet(), ledger().transactions.toSet())
        compose.onNodeWithTag("save-transaction").assertDoesNotExist()
        longPress("split")
        compose.onNodeWithTag("quick-trash-transaction").performClick()
        compose.onNodeWithTag("confirm-trash-delete").performClick()
        compose.waitUntil(10_000) { ledger().trash.size == 1 && compose.onAllNodesWithTag("confirm-trash-delete").fetchSemanticsNodes().isEmpty() }
        assertEquals(source, ledger().trash.single().transaction)
        assertEquals(before.getValue("cash") + source.amountMinor, Ledger.balances(ledger()).getValue("cash"))
        nav("設定")
        compose.onNodeWithText("撤回", substring = false).assertDoesNotExist()
        compose.onNodeWithTag("settings-list").performScrollToNode(hasText("垃圾桶", substring = false))
        screenshot("trash-entry-after-delete")
        compose.onNodeWithText("垃圾桶", substring = false).performClick()
        screenshot("trash-open-after-delete")
        compose.onNodeWithTag("restore-split").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-restore").performScrollTo().performClick()
        compose.waitUntil(10_000) { ledger().trash.isEmpty() }
        assertEquals(fixture.transactions.toSet(), ledger().transactions.toSet())
        assertEquals(before, Ledger.balances(ledger()))
    }

    private fun nav(text: String) { compose.onNode(hasText(text, substring = false) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick() }
    private fun open(title: String) = listItem(hasText(title, substring = false) and hasAnyAncestor(hasTestTag("transactions-list")) and hasClickAction()).performClick()
    private fun copy() {
        compose.onNodeWithTag("duplicate-transaction").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("複製一筆", substring = false).fetchSemanticsNodes().size == 1 && compose.onAllNodesWithTag("duplicate-transaction").fetchSemanticsNodes().isEmpty() }
    }
    private fun longPress(id: String) {
        val row = listItem(hasTestTag("transaction-row-$id"))
        val headerBottom = compose.onNodeWithTag("daily-$date").fetchSemanticsNode().boundsInRoot.bottom
        val rowTop = row.fetchSemanticsNode().boundsInRoot.top
        if (rowTop < headerBottom) {
            compose.onNodeWithTag("transactions-list").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, rowTop - headerBottom - 24f) }
        }
        row.assertIsDisplayed().performTouchInput { longClick() }
    }
    private fun save(count: Int) {
        compose.onNodeWithTag("save-transaction").performClick()
        compose.waitUntil(10_000) { ledger().transactions.size == count && compose.onAllNodesWithTag("save-transaction").fetchSemanticsNodes().isEmpty() }
    }
    private fun listItem(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag("transactions-list").performScrollToNode(matcher)
        return compose.onNode(matcher).performScrollTo()
    }
    private fun ledger() = runBlocking { repository.snapshot() }
    private fun screenshot(name: String) {
        compose.waitForIdle()
        val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val file = java.io.File(context.cacheDir, "validation-v063/$name.png")
        file.parentFile!!.mkdirs()
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
