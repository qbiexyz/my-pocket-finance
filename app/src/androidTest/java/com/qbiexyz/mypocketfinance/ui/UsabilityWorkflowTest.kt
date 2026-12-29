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

@RunWith(AndroidJUnit4::class)
class UsabilityWorkflowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var context: Context
    private lateinit var repository: LedgerRepository
    private var scenario: ActivityScenario<MainActivity>? = null
    private val day = today()
    private fun tx(id: String, order: Int, type: TransactionType, amount: Long, from: String? = null, to: String? = null, category: String? = null) =
        Transaction(id, day.toString(), type, id, amount, from, to, category, createdAt = "2026-01-01T00:00:0${order}Z")
    private val base = LedgerSnapshot(
        accounts = listOf(Account("cash", "測試現金", AccountKind.CASH, 100_000), Account("bank", "測試銀行", AccountKind.BANK, 100_000), Account("card", "測試信用卡", AccountKind.CREDIT, 10_000)),
        categories = listOf(Category("meal", "飲食", "餐點"), Category("drink", "飲食", "飲料")),
        transactions = listOf(
            tx("transfer", 1, TransactionType.TRANSFER, 20_000, "cash", "bank"),
            tx("split", 2, TransactionType.EXPENSE, 10_000, "bank").copy(splits = listOf(TransactionSplit("one", "meal", 4_000), TransactionSplit("two", "drink", 6_000))),
            tx("charge", 3, TransactionType.EXPENSE, 10_000, "card", category = "meal"),
            tx("repay", 4, TransactionType.REPAYMENT, 5_000, "bank", "card"),
            tx("refund-bank", 5, TransactionType.REFUND, 2_000, to = "bank", category = "meal").copy(refundedTransactionId = "charge"),
            tx("refund-card", 6, TransactionType.REFUND, 1_000, to = "card", category = "meal").copy(refundedTransactionId = "charge")
        ),
        planning = PlanningData(rules = listOf(
            RecurringRule("rent", "固定房租", TransactionType.EXPENSE, 2_500, "cash", "meal", day.minusMonths(1).toString(), RecurrenceFrequency.MONTHLY),
            RecurringRule("future", "未來訂閱", TransactionType.EXPENSE, 100, "cash", "meal", day.plusDays(2).toString(), RecurrenceFrequency.MONTHLY),
            RecurringRule("paused", "暫停訂閱", TransactionType.EXPENSE, 100, "cash", "meal", day.toString(), RecurrenceFrequency.MONTHLY, active = false)
        ))
    )
    private val fixture = Planning.confirm(base, "rent", day.minusMonths(1).toString(), 2_500, day.minusMonths(1).toString(), day)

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

    @Test fun entryErrorClearsOnlyAfterItsFieldIsValidAndStillValidatesOnSave() {
        compose.onNodeWithContentDescription("記一筆").performClick()
        compose.onNodeWithTag("transaction-form-error").assertDoesNotExist()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.onNodeWithTag("transaction-form-error").assertIsDisplayed()
        screenshot("entry-field-error")
        compose.onNodeWithTag("entry-title").performScrollTo().performTextReplacement("新增餐點")
        compose.onNodeWithTag("transaction-form-error").assertExists()
        compose.onNodeWithTag("entry-amount").performScrollTo().performTextReplacement("-1")
        compose.onNodeWithTag("transaction-form-error").assertExists()
        compose.onNodeWithTag("entry-amount").performTextReplacement("100")
        compose.onNodeWithTag("transaction-form-error").assertDoesNotExist()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.onNodeWithText("請選擇分類，也可在此新增。").assertExists()
        category("分類", "meal")
        compose.onNodeWithTag("transaction-form-error").assertDoesNotExist()
        assertEquals(fixture.transactions.size, read().transactions.size)
        compose.onNodeWithTag("save-transaction").performClick()
        waitRows(fixture.transactions.size + 1)
        assertEquals(10_000L, read().transactions.single { it.title == "新增餐點" }.amountMinor)
    }

    @Test fun transferAccountErrorDisappearsAfterSelectionWithoutAnotherSave() {
        nav("帳戶"); listItem("accounts-list", "account-more-bank").performClick()
        compose.onNodeWithTag("account-quick-bank").performClick()
        compose.onNodeWithTag("entry-amount").performTextReplacement("25")
        compose.waitForInputLayout(compose.onNodeWithTag("save-transaction")).assertIsEnabled().performClick()
        compose.onNodeWithText("請選擇收款帳戶。").assertExists()
        compose.onNodeWithTag("entry-title").performScrollTo().performTextReplacement("轉出測試")
        compose.onNodeWithText("請選擇收款帳戶。").assertExists()
        compose.tapAfterScroll(compose.onNodeWithContentDescription("收款帳戶"))
        compose.onNodeWithTag("account-option-cash").performClick()
        compose.onNodeWithTag("transaction-form-error").assertDoesNotExist()
        screenshot("corrected-account")
        assertEquals(emptyList<String>(), SnapshotChecks.compare(fixture, read()))
    }

    @Test fun refundLimitErrorClearsAfterAmountCorrectionAndRefundStillPostsOnce() {
        nav("交易"); listItem("transactions-list", "transaction-row-charge").performClick()
        compose.onNodeWithTag("add-refund").performScrollTo().performClick()
        compose.onNodeWithTag("refund-amount").performTextReplacement("150")
        compose.onNodeWithTag("save-refund").performClick()
        compose.onNodeWithTag("refund-error").assertTextContains("退款不可超過剩餘可退金額")
        compose.onNodeWithTag("refund-title").performScrollTo().performTextReplacement("修正退款")
        compose.onNodeWithTag("refund-error").assertExists()
        compose.onNodeWithTag("refund-amount").performScrollTo().performTextReplacement("40")
        compose.onNodeWithTag("refund-error").assertDoesNotExist()
        compose.onNodeWithTag("save-refund").performClick()
        waitRows(fixture.transactions.size + 1)
        assertEquals(4_000L, read().transactions.single { it.title == "修正退款" }.amountMinor)
        assertEquals(fixture.transactions.single { it.id == "charge" }, read().transactions.single { it.id == "charge" })
    }

    @Test fun runningBalanceSurvivesFiltersAndRecreationAndDatesShowWeekday() {
        openAccount("bank")
        listItem("transactions-list", "transaction-row-split")
        compose.onNodeWithTag("balance-after-split", useUnmergedTree = true).assertDoesNotExist()
        listItem("transactions-list", "running-balance-toggle").assertIsOff().performClick()
        listItem("transactions-list", "transaction-row-split")
        compose.onNodeWithTag("balance-after-split", useUnmergedTree = true).assertTextContains("帳本餘額 1,100")
        compose.onNodeWithTag("date-label-$day", useUnmergedTree = true).assertTextEquals(LedgerDates.transactionLabel(day.toString(), day))
        listItem("transactions-list", "transaction-search").performTextInput("split")
        listItem("transactions-list", "transaction-filters").performClick()
        compose.onNodeWithTag("type-EXPENSE").performClick()
        compose.onNodeWithTag("finish-filters").performClick()
        scenario!!.recreate(); compose.waitForIdle()
        listItem("transactions-list", "running-balance-toggle").assertIsOn()
        listItem("transactions-list", "transaction-row-split")
        compose.onNodeWithTag("balance-after-split", useUnmergedTree = true).assertTextContains("帳本餘額 1,100")
        screenshot("running-balance-filtered")
        listItem("transactions-list", "remove-filter-account-bank").performClick()
        compose.onNodeWithTag("running-balance-toggle").assertDoesNotExist()
        listItem("transactions-list", "transaction-row-split")
        compose.onNodeWithTag("balance-after-split", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(emptyList<String>(), SnapshotChecks.compare(fixture, read()))
    }

    @Test fun creditBalanceUsesDebtAndObeysGlobalAmountMasking() {
        openAccount("card")
        listItem("transactions-list", "running-balance-toggle").performClick()
        listItem("transactions-list", "transaction-row-refund-card")
        compose.onNodeWithTag("balance-after-refund-card", useUnmergedTree = true).assertTextContains("帳本未繳 140")
        listItem("transactions-list", "transactions-privacy").performClick()
        listItem("transactions-list", "transaction-row-refund-card")
        compose.onNodeWithTag("balance-after-refund-card", useUnmergedTree = true).assertTextContains("帳本未繳 ••••")
        screenshot("credit-balance-hidden")
        assertEquals(emptyList<String>(), SnapshotChecks.compare(fixture, read()))
    }

    @Test fun editingEarlierTransferRecalculatesLaterBalancesWithoutResettingView() {
        openAccount("bank")
        listItem("transactions-list", "running-balance-toggle").performClick()
        listItem("transactions-list", "transaction-row-transfer").performClick()
        compose.onNodeWithTag("entry-amount").performTextReplacement("250")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.waitUntil(15_000) { read().transactions.single { it.id == "transfer" }.amountMinor == 25_000L }
        listItem("transactions-list", "running-balance-toggle").assertIsOn()
        listItem("transactions-list", "transaction-row-repay")
        compose.onNodeWithTag("balance-after-repay", useUnmergedTree = true).assertTextContains("帳本餘額 1,100")
        assertEquals(100_000L, read().accounts.single { it.id == "bank" }.openingMinor)
    }

    @Test fun recurringDatesAndLinkedTransactionPreservePositionAndDeletedOccurrenceState() {
        nav("規劃")
        listItem("recurring-list", "toggle-recurring-rules").performClick()
        val next = Planning.nextOccurrences(fixture).getValue("rent")
        listItem("recurring-list", "rule-next-rent").assertTextEquals("${if (next <= day.toString()) "待確認" else "下次"} ${LedgerDates.transactionLabel(next, day)}")
        listItem("recurring-list", "rule-next-paused").assertTextEquals("已暫停")
        listItem("recurring-list", "rule-next-future").assertTextEquals("下次 ${LedgerDates.transactionLabel(day.plusDays(2).toString(), day)}")
        screenshot("recurring-next")
        listItem("recurring-list", "toggle-recurring-history").performClick()
        val occurrence = fixture.planning.occurrences.single()
        val link = listItem("recurring-list", "occurrence-transaction-${occurrence.id}")
        val position = link.fetchSemanticsNode().boundsInRoot.top
        link.performClick()
        compose.onNodeWithTag("entry-amount").performTextReplacement("26")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.waitUntil(15_000) { read().transactions.single { it.id == occurrence.transactionId }.amountMinor == 2_600L }
        assertEquals(position, compose.onNodeWithTag("occurrence-transaction-${occurrence.id}").fetchSemanticsNode().boundsInRoot.top, 2f)
        compose.onNodeWithTag("occurrence-transaction-${occurrence.id}").performClick()
        compose.onNodeWithText("刪除交易").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-trash-delete").performClick()
        waitRows(fixture.transactions.size - 1)
        compose.onNodeWithTag("occurrence-transaction-${occurrence.id}").assertDoesNotExist()
        compose.onNodeWithText("原交易已刪除，本期仍維持已處理。").assertExists()
        assertEquals(next, Planning.nextOccurrences(read())["rent"])
        compose.onNodeWithText("撤回").performClick(); waitRows(fixture.transactions.size)
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("occurrence-transaction-${occurrence.id}", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("occurrence-transaction-${occurrence.id}", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        screenshot("recurring-history-link")
    }

    @Test fun recurringFieldErrorsClearAsCorrectedWithoutWritingIntermediateSteps() {
        nav("規劃"); listItem("recurring-list", "add-rule").performClick()
        compose.onNodeWithTag("rule-next").performClick()
        compose.onNodeWithTag("planning-form-error").assertTextEquals("請輸入名稱。")
        compose.onNodeWithTag("rule-amount").performScrollTo().performTextReplacement("100")
        compose.onNodeWithTag("planning-form-error").assertExists()
        compose.onNodeWithTag("rule-title").performScrollTo().performTextReplacement("新提醒")
        compose.onNodeWithTag("planning-form-error").assertDoesNotExist()
        compose.onNodeWithTag("rule-next").performClick()
        compose.onNodeWithTag("rule-next").performClick()
        compose.onNodeWithTag("planning-form-error").assertTextEquals("請選擇帳戶。")
        compose.onNodeWithContentDescription("固定收支帳戶").performClick()
        compose.onNode(hasText("測試現金") and hasClickAction()).performClick()
        compose.onNodeWithTag("planning-form-error").assertDoesNotExist()
        compose.onNodeWithTag("rule-next").performClick()
        compose.onNodeWithTag("planning-form-error").assertTextEquals("請選擇支出分類。")
        category("支出分類", "meal")
        compose.onNodeWithTag("planning-form-error").assertDoesNotExist()
        compose.onNodeWithTag("rule-next").performClick()
        compose.onNodeWithTag("rule-start").performTextReplacement("2026-02-30")
        compose.onNodeWithTag("save-rule").performClick()
        compose.onNodeWithTag("planning-form-error").assertExists()
        compose.onNodeWithTag("rule-start").performTextReplacement(day.toString())
        compose.onNodeWithTag("planning-form-error").assertDoesNotExist()
        assertEquals(emptyList<String>(), SnapshotChecks.compare(fixture, read()))
        compose.onNodeWithTag("save-rule").performClick()
        compose.waitUntil(15_000) { read().planning.rules.size == 4 }
        assertEquals(fixture.transactions.sortedBy { it.id }, read().transactions.sortedBy { it.id })
    }

    private fun category(label: String, id: String) {
        compose.onNodeWithContentDescription(label).performScrollTo().performClick()
        compose.onNodeWithTag("picker-major-飲食").performScrollTo().performClick()
        compose.onNodeWithTag("picker-minor-$id").performScrollTo().performClick()
    }
    @Test fun choosingOneAccountManuallyOffersBalancesAndClearsThemWhenChangingAccounts() {
        nav("交易")
        fun choose(vararg ids: String) {
            listItem("transactions-list", "transaction-filters").performClick()
            compose.onNodeWithTag("account-filter").performScrollTo().performClick()
            ids.forEach { compose.onNodeWithTag("filter-account-$it").performScrollTo().performClick() }
            compose.onNodeWithTag("finish-filters").performClick()
        }
        choose("bank")
        listItem("transactions-list", "running-balance-toggle").assertIsOff().performClick()
        listItem("transactions-list", "transaction-row-split")
        compose.onNodeWithTag("balance-after-split", useUnmergedTree = true).assertExists()
        choose("bank", "cash")
        listItem("transactions-list", "running-balance-toggle").assertIsOff()
        choose("bank")
        compose.onNodeWithTag("running-balance-toggle").assertDoesNotExist()
        assertEquals(emptyList<String>(), SnapshotChecks.compare(fixture, read()))
    }

    @Test fun weeklyNotificationOpensTheNamedWeekWithoutExposingAmountsOrChangingTransactions() {
        val monday = com.qbiexyz.mypocketfinance.ai.FinancialAdvisor.mondayOf(
            java.time.LocalDate.now(com.qbiexyz.mypocketfinance.planning.ReviewClock.zone)).minusWeeks(1)
        val weekly = com.qbiexyz.mypocketfinance.planning.WeeklyReview(context)
        val notice = weekly.notification(monday)
        assertEquals(android.app.Notification.VISIBILITY_PRIVATE, notice.visibility)
        assertEquals("weekly-review", notice.channelId)
        for (view in listOf(notice, requireNotNull(notice.publicVersion))) {
            val text = view.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString()
            assertTrue(text.contains("回顧"))
            assertFalse(text.any { it.isDigit() })
        }
        scenario!!.onActivity { notice.contentIntent.send() }
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("review-week-period").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("review-week-period").assertTextContains("$monday ～ ${monday.plusDays(6)}", substring = true)
        compose.onNodeWithTag("weekly-settings").performClick()
        compose.onNodeWithTag("weekly-switch").assertIsDisplayed()
        assertEquals(emptyList<String>(), SnapshotChecks.compare(fixture, read()))
    }

    private fun read() = runBlocking { repository.snapshot() }
    private fun waitRows(count: Int) { compose.waitUntil(15_000) { read().transactions.size == count }; compose.waitForIdle() }
    private fun nav(label: String) { compose.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick(); compose.waitForIdle() }
    private fun listItem(list: String, tag: String): SemanticsNodeInteraction { compose.onNodeWithTag(list).performScrollToNode(hasTestTag(tag)); return compose.onNodeWithTag(tag).performScrollTo() }
    private fun openAccount(id: String) { nav("帳戶"); listItem("accounts-list", "account-card-$id").performClick() }
    private fun screenshot(name: String) {
        if (name == "running-balance-filtered" || name == "credit-balance-hidden") {
            // Show the amount above the floating entry button, as when scrolling the ledger.
            compose.onNodeWithTag("transactions-list").performTouchInput {
                swipeUp(startY = height * .65f, endY = height * .45f, durationMillis = 250)
            }
        }
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Thread.sleep(250) // Let the Android compositor present the frame before capturing it.
        val bitmap = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val dir = File(context.cacheDir, "validation-v083").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
    }
}
