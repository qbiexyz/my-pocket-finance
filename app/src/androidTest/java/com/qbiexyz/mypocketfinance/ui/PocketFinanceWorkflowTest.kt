package com.qbiexyz.mypocketfinance.ui

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.MainActivity
import com.qbiexyz.mypocketfinance.backup.BackupManager
import com.qbiexyz.mypocketfinance.widget.QuickEntryWidget
import com.qbiexyz.mypocketfinance.core.Ledger
import com.qbiexyz.mypocketfinance.core.LedgerSnapshot
import com.qbiexyz.mypocketfinance.core.TransactionType
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.data.LedgerRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** End-to-end checks use only an unconfigured, separately installed debug application. */
@RunWith(AndroidJUnit4::class)
class PocketFinanceWorkflowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var context: Context
    private lateinit var repository: LedgerRepository
    private var scenario: ActivityScenario<MainActivity>? = null
    private var safeToClean = false

    @Before
    fun startWithIsolatedEmptyLedger() {
        context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("Tests must never operate on the release ledger", "com.qbiexyz.mypocketfinance.debug", context.packageName)
        assertFalse("Use a fresh debug install without GitHub credentials; tests must not upload synthetic transactions", BackupManager(context).connected())
        repository = LedgerRepository.get(context)
        safeToClean = true
        context.getSharedPreferences("entry_preferences", Context.MODE_PRIVATE).edit().clear().commit()
        runBlocking { repository.replace(LedgerSnapshot(), requireEmpty = false) }
    }

    @After
    fun clearOnlyTheGuardedDebugLedger() {
        scenario?.close()
        scenario = null
        if (safeToClean) {
            check(context.packageName == "com.qbiexyz.mypocketfinance.debug")
            check(!BackupManager(context).connected())
            runBlocking { repository.replace(LedgerSnapshot(), requireEmpty = false) }
            context.getSharedPreferences("entry_preferences", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test
    fun firstImportAndExpenseCreateEditDeleteKeepBalancesConsistent() {
        launch()
        nav("設定")
        settingsItem("檔案匯入與匯出").performClick()
        settingsItem("首次匯入帳本", "settings-files-list").assertIsEnabled()
        compose.onNodeWithContentDescription("返回設定").performClick()

        nav("帳戶")
        compose.onNodeWithContentDescription("新增帳戶").performClick()
        field("帳戶名稱").performTextInput("測試錢包")
        compose.onNodeWithContentDescription("帳戶類型").performClick()
        compose.onNodeWithText("現金").performClick()
        field("期初餘額").performTextReplacement("1000")
        compose.onNodeWithText("儲存帳戶").assertIsDisplayed().performClick()
        waitForLedger { it.accounts.size == 1 }
        waitForEditorToClose()
        ledgerItem("accounts-list", "NT$ 1,000").assertIsDisplayed()

        nav("設定")
        settingsItem("大小分類").performClick()
        compose.onNodeWithText("新增分類").performClick()
        field("大分類名稱").performTextInput("飲食")
        field("小分類名稱").performTextInput("午餐")
        compose.onNodeWithText("儲存", substring = false).performClick()
        waitForLedger { it.categories.size == 1 }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("儲存", substring = false).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription("關閉").performClick()

        nav("總覽")
        compose.onNodeWithContentDescription("記一筆").assertHasClickAction().performClick()
        field("金額").performTextInput("100")
        field("項目名稱").performTextInput("測試午餐")
        compose.onNodeWithContentDescription("分類").performScrollTo().performClick()
        compose.onNodeWithTag("picker-major-飲食").performScrollTo().performClick()
        compose.onNodeWithTag("picker-minor-${currentLedger().categories.single().id}").performScrollTo().performClick()
        compose.onNodeWithTag("save-transaction").assertIsDisplayed().performClick()
        waitForLedger { it.transactions.size == 1 }
        waitForEditorToClose()
        var ledger = currentLedger()
        val accountId = ledger.accounts.single().id
        val originalId = ledger.transactions.single().id
        assertEquals(TransactionType.EXPENSE, ledger.transactions.single().type)
        assertEquals(10_000L, ledger.transactions.single().amountMinor)
        assertEquals(90_000L, Ledger.balances(ledger).getValue(accountId))
        ledgerItem("overview-list", "NT$ -100").assertIsDisplayed()

        nav("帳戶")
        ledgerItem("accounts-list", "NT$ 900").assertIsDisplayed()
        nav("交易")
        ledgerItem("transactions-list", "測試午餐").performClick()
        field("金額").performTextReplacement("125")
        compose.onNodeWithTag("save-transaction").assertIsDisplayed().performClick()
        waitForLedger { it.transactions.singleOrNull()?.amountMinor == 12_500L }
        waitForEditorToClose()
        ledger = currentLedger()
        assertEquals("Editing must preserve transaction identity", originalId, ledger.transactions.single().id)
        assertEquals("Editing must preserve opening amount", 100_000L, ledger.accounts.single().openingMinor)
        assertEquals(87_500L, Ledger.balances(ledger).getValue(accountId))
        nav("總覽")
        ledgerItem("overview-list", "NT$ -125").assertIsDisplayed()
        nav("帳戶")
        ledgerItem("accounts-list", "NT$ 875").assertIsDisplayed()

        nav("交易")
        ledgerItem("transactions-list", "測試午餐").performClick()
        compose.onNodeWithText("刪除交易").performScrollTo().performClick()
        compose.onNodeWithText("移至垃圾桶？").assertIsDisplayed()
        compose.onNodeWithText("保留", substring = false).performClick()
        assertEquals(1, currentLedger().transactions.size)
        compose.onNodeWithText("刪除交易").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-trash-delete").performClick()
        waitForLedger { it.transactions.isEmpty() }
        waitForEditorToClose()
        assertEquals(originalId, currentLedger().trash.single().transaction.id)
        nav("帳戶")
        ledgerItem("accounts-list", "NT$ 1,000").assertIsDisplayed()
        nav("總覽")
        ledgerItem("overview-list", "NT$ 0").assertIsDisplayed()
        assertEquals(100_000L, Ledger.balances(currentLedger()).getValue(accountId))
    }

    @Test
    fun widgetIntentOpensQuickEntryAndFocusesAmount() {
        launch(quickEntry = true)
        compose.onNodeWithContentDescription("關閉").assertIsDisplayed()
        compose.waitUntil(timeoutMillis = 10_000) {
            field("金額").fetchSemanticsNode().config[SemanticsProperties.Focused]
        }
        field("金額").assertIsFocused()
        awaitKeyboard(true)
        screenshot("widget-number-keyboard")
        field("金額").performTextInput("75")
        field("金額").assertTextContains("75")
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("尚未儲存", substring = false).assertIsDisplayed()
        compose.onNodeWithText("放棄離開", substring = false).performClick()
        scenario!!.recreate()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("關閉").assertDoesNotExist()
        assertTrue("Opening or dismissing the widget must not create a transaction", currentLedger().transactions.isEmpty())
    }

    @Test fun inAppNewEntryFocusesAmountAndOnlySuccessfulSaveClosesIt() {
        val categoryId = "meal"
        runBlocking { repository.replace(LedgerSnapshot(
            accounts = listOf(com.qbiexyz.mypocketfinance.core.Account("cash", "測試現金", com.qbiexyz.mypocketfinance.core.AccountKind.CASH)),
            categories = listOf(com.qbiexyz.mypocketfinance.core.Category(categoryId, "飲食", "餐飲"))
        ), requireEmpty = false) }
        launch()
        compose.onNodeWithContentDescription("記一筆").performClick()
        compose.waitUntil(10_000) { field("金額").fetchSemanticsNode().config[SemanticsProperties.Focused] }
        field("金額").assertIsFocused()
        awaitKeyboard(true)
        field("金額").performTextInput("60")
        field("項目名稱").performTextInput("新記帳流程")
        compose.onNodeWithContentDescription("分類").performScrollTo().performClick()
        compose.onNodeWithTag("picker-minor-$categoryId").performScrollTo().performClick()
        assertTrue(currentLedger().transactions.isEmpty())
        compose.onNodeWithTag("save-transaction").performClick()
        compose.waitUntil(10_000) { currentLedger().transactions.size == 1 && compose.onAllNodesWithTag("save-transaction").fetchSemanticsNodes().isEmpty() }
        assertEquals(6_000L, currentLedger().transactions.single().amountMinor)
    }

    @Test fun widgetReopensFromHomeRepeatedlyWithoutCreatingAnotherActivityOrTransaction() {
        launch(quickEntry = true)
        var activityIdentity = 0
        scenario!!.onActivity { activityIdentity = System.identityHashCode(it) }
        compose.onNodeWithContentDescription("關閉").performClick()
        returnFromHomeWithWidget()
        compose.onNodeWithContentDescription("關閉").assertIsDisplayed()
        compose.waitUntil(10_000) { field("金額").fetchSemanticsNode().config[SemanticsProperties.Focused] }
        field("金額").assertIsFocused()
        awaitKeyboard(true)
        scenario!!.onActivity { assertEquals(activityIdentity,System.identityHashCode(it)) }
        compose.onNodeWithContentDescription("關閉").performClick()
        returnFromHomeWithWidget()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { context.startActivity(QuickEntryWidget.entryIntent(context)) }
        compose.waitForIdle()
        assertEquals(1,compose.onAllNodesWithContentDescription("關閉").fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithContentDescription("關閉").assertDoesNotExist()
        assertTrue(currentLedger().transactions.isEmpty())
    }

    @Test fun autoKeyboardSettingPersistsAndControlsBothEntrypointsWhileManualInputStillWorks() {
        launch()
        nav("設定")
        settingsItem("自動開啟數字鍵盤")
        compose.onNodeWithTag("settings-auto-keyboard").assertIsOn().performClick().assertIsOff()
        scenario!!.recreate()
        compose.waitForIdle()
        settingsItem("自動開啟數字鍵盤")
        compose.onNodeWithTag("settings-auto-keyboard").assertIsOff()
        screenshot("keyboard-setting")
        nav("交易")
        compose.onNodeWithContentDescription("記一筆").performClick()
        awaitKeyboard(false)
        field("金額").assertIsNotFocused().performTouchInput { click() }
        awaitKeyboard(true)
        compose.onNodeWithContentDescription("關閉").performClick()
        awaitKeyboard(false)
        returnFromHomeWithWidget()
        field("金額").assertIsNotFocused()
        awaitKeyboard(false)
        compose.onNodeWithContentDescription("關閉").performClick()
        nav("設定")
        settingsItem("自動開啟數字鍵盤")
        compose.onNodeWithTag("settings-auto-keyboard").performClick().assertIsOn()
        scenario!!.close()
        launch(quickEntry = true)
        awaitKeyboard(true)
        field("金額").assertIsFocused()
        assertTrue(currentLedger().transactions.isEmpty())
    }

    @Test fun accountKeepsLastReconciliationDateAcrossChangesAndDifferences() {
        val base = LedgerSnapshot(accounts = listOf(Account("cash", "測試現金", AccountKind.CASH, 100_000)),
            categories = listOf(Category("meal", "飲食", "餐飲")))
        runBlocking { repository.replace(base, requireEmpty = false) }
        launch()
        nav("帳戶")
        ledgerItem("accounts-list", "尚未對帳").assertIsDisplayed()
        compose.onNodeWithTag("reconciliation-date-cash", useUnmergedTree = true).assertDoesNotExist()
        val reconciled = Planning.reconcile(base, "cash", 100_000, Planning.fingerprint(base, "cash"))
        val matched = reconciled.copy(planning = reconciled.planning.copy(reconciliations = reconciled.planning.reconciliations.map {
            it.copy(checkedAt = "2026-10-20T18:00:00Z")
        }))
        runBlocking { repository.replace(matched, requireEmpty = false) }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("已核對相符", substring = false).fetchSemanticsNodes().isNotEmpty() }
        ledgerItem("accounts-list", "已核對相符").assertIsDisplayed()
        compose.onNodeWithTag("reconciliation-date-cash", useUnmergedTree = true).assertTextEquals("最後核對：2026-10-21")
        val changed = matched.copy(transactions = listOf(Transaction("expense", "2026-10-22", TransactionType.EXPENSE,
            "測試支出", 1_000, fromAccountId = "cash", categoryId = "meal")))
        runBlocking { repository.replace(changed, requireEmpty = false) }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("帳本已變更，待核對", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("reconciliation-date-cash", useUnmergedTree = true).assertTextEquals("最後核對：2026-10-21")
        screenshot("account-changed-date")
        val checkedAgain = Planning.reconcile(changed, "cash", 98_000, Planning.fingerprint(changed, "cash"))
        val different = checkedAgain.copy(planning = checkedAgain.planning.copy(reconciliations = checkedAgain.planning.reconciliations.mapIndexed { index, record ->
            if (index == checkedAgain.planning.reconciliations.lastIndex) record.copy(checkedAt = "2026-10-21T18:00:00Z") else record
        }))
        runBlocking { repository.replace(different, requireEmpty = false) }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("上次核對有差異，待查明", substring = false).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("reconciliation-date-cash", useUnmergedTree = true).assertTextEquals("最後核對：2026-10-22")
        assertEquals(99_000L, Ledger.balances(currentLedger()).getValue("cash"))
        assertEquals(100_000L, currentLedger().accounts.single().openingMinor)
        screenshot("account-difference-date")
    }

    private fun awaitKeyboard(expected: Boolean) {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        compose.waitUntil(10_000) {
            var visible = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                visible = android.view.inspector.WindowInspector.getGlobalWindowViews().any { it.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true }
            }
            visible == expected
        }
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val target = java.io.File(context.cacheDir, "validation-v064/$name.png")
        target.parentFile!!.mkdirs()
        target.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun widgetReturnsToUnsavedDraftAndRotationDoesNotResetIt() {
        launch(quickEntry = true)
        field("金額").performTextInput("75")
        field("項目名稱").performTextInput("測試草稿")
        returnFromHomeWithWidget()
        field("金額").assertTextContains("75")
        field("項目名稱").assertTextContains("測試草稿")
        scenario!!.recreate()
        compose.waitForIdle()
        field("金額").assertTextContains("75")
        field("項目名稱").assertTextContains("測試草稿")
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("尚未儲存",substring=false).assertIsDisplayed()
        compose.onNodeWithText("放棄離開",substring=false).performClick()
        assertTrue(currentLedger().transactions.isEmpty())
    }

    private fun returnFromHomeWithWidget() {
        // ActivityScenario.state throws while the activity is between STARTED and RESUMED.
        // Watch this exact activity through both transitions so a new instance cannot pass.
        lateinit var lifecycle: androidx.lifecycle.Lifecycle
        scenario!!.onActivity { lifecycle = it.lifecycle }
        val state = lifecycle.currentStateFlow
        assertTrue(InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
        compose.waitUntil(10_000) { state.value == androidx.lifecycle.Lifecycle.State.CREATED }
        InstrumentationRegistry.getInstrumentation().runOnMainSync { context.startActivity(QuickEntryWidget.entryIntent(context)) }
        compose.waitUntil(10_000) { state.value == androidx.lifecycle.Lifecycle.State.RESUMED }
        compose.waitForIdle()
    }

    @Test
    fun cloudSignInWaitsForBrowserConsentAndKeepsLedgerUntouched() {
        launch()
        nav("設定")
        settingsItem("pCloud 備份與還原").performClick()
        settingsItem("連線 pCloud", "settings-cloud-list").performClick()
        val passwordSemantics = SemanticsMatcher.keyIsDefined(SemanticsProperties.Password)
        compose.onNodeWithTag("oauth-authorize").assertIsNotEnabled()
        compose.onNodeWithTag("oauth-consent").assertIsOff()
        compose.onAllNodes(passwordSemantics).assertCountEquals(0)
        assertFalse(BackupManager(context).connected())
        compose.onNodeWithContentDescription("關閉").performClick()
        assertTrue(currentLedger().transactions.isEmpty())
        assertFalse("Dismissing setup must not persist test credentials", BackupManager(context).connected())
    }

    private fun launch(quickEntry: Boolean = false) {
        scenario = ActivityScenario.launch(if (quickEntry) QuickEntryWidget.entryIntent(context) else Intent(context, MainActivity::class.java))
        compose.waitForIdle()
    }

    private fun nav(label: String) {
        compose.onNode(hasText(label, substring = false) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        compose.waitForIdle()
    }

    private fun field(label: String): SemanticsNodeInteraction = compose.onNode(hasSetTextAction() and hasText(label, substring = false))

    private fun settingsItem(label: String, listTag: String = "settings-list"): SemanticsNodeInteraction {
        // LazyColumn does not compose offscreen items: scroll its container until the target exists.
        compose.onNodeWithTag(listTag).performScrollToNode(hasText(label, substring = false))
        return compose.onNodeWithText(label, substring = false).performScrollTo()
    }

    private fun ledgerItem(listTag: String, text: String): SemanticsNodeInteraction {
        val target = if (listTag == "accounts-list" && text.startsWith("NT$")) hasTestTag("account-card-${currentLedger().accounts.single().id}") else if (listTag == "overview-list" && text.startsWith("NT$")) hasTestTag("overview-summary") else hasText(text, substring = false)
        compose.onNodeWithTag(listTag).performScrollToNode(target)
        return if (text.startsWith("NT$")) compose.onNode(target).assert(hasAnyDescendant(hasText(text)) or hasText(text)) else compose.onNodeWithText(text, substring = false).performScrollTo()
    }

    private fun currentLedger(): LedgerSnapshot = runBlocking { repository.snapshot() }

    private fun waitForLedger(condition: (LedgerSnapshot) -> Boolean) {
        compose.waitUntil(timeoutMillis = 10_000) { condition(currentLedger()) }
        compose.waitForIdle()
    }

    // The zh-TW undo snackbar also exposes a "關閉" button for its full duration.
    private fun waitForEditorToClose() {
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
    }
}
