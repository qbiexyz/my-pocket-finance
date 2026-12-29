package com.qbiexyz.mypocketfinance.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.FinanceViewModel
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
import java.time.YearMonth
import java.time.ZoneId
import java.io.File

/** Synthetic debug ledger only; the release package and GitHub credentials are never used. */
@RunWith(AndroidJUnit4::class)
class PlanningWorkflowTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var app: Application
    private lateinit var repository: LedgerRepository
    private lateinit var vm: FinanceViewModel
    private val viewModels = ViewModelStore()
    private var safe = false
    private val date = LocalDate.now(ZoneId.of("Asia/Taipei"))
    private val month = YearMonth.from(date)
    private val fixture get() = LedgerSnapshot(
        accounts = listOf(Account("bank", "測試銀行", AccountKind.BANK, 1_000_000), Account("cash", "測試現金", AccountKind.CASH, 20_000), Account("card", "測試信用卡", AccountKind.CREDIT, 10_000)),
        categories = listOf(Category("meal", "飲食", "餐飲"), Category("ride", "交通", "車資")),
        transactions = listOf(
            Transaction("expense", date.toString(), TransactionType.EXPENSE, "合成餐飲支出", 10_000, fromAccountId = "cash", categoryId = "meal"),
            Transaction("repay", date.toString(), TransactionType.REPAYMENT, "合成繳卡費", 5_000, fromAccountId = "bank", toAccountId = "card"),
            Transaction("transfer", date.toString(), TransactionType.TRANSFER, "合成轉帳", 20_000, fromAccountId = "bank", toAccountId = "cash")
        ),
        planning = PlanningData(
            rules = listOf(
                RecurringRule("bill", "測試固定支出", TransactionType.EXPENSE, 12_000, "bank", "meal", date.toString(), RecurrenceFrequency.MONTHLY),
                RecurringRule("salary", "測試固定收入", TransactionType.INCOME, 50_000, "bank", startDate = date.toString(), frequency = RecurrenceFrequency.WEEKLY)
            ),
            budgets = listOf(MonthlyBudget("total", month.toString(), limitMinor = 200_000), MonthlyBudget("old-total", month.minusMonths(1).toString(), limitMinor = 300_000), MonthlyBudget("old-ride", month.minusMonths(1).toString(), "交通", 50_000)),
            goals = listOf(SavingsGoal("trip", "測試旅行", 500_000, date.plusMonths(6).toString()))
        )
    )

    @Before fun seed() {
        app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        assertEquals("com.qbiexyz.mypocketfinance.debug", app.packageName)
        assertFalse(BackupManager(app).connected())
        repository = LedgerRepository.get(app)
        safe = true
        runBlocking { repository.replace(fixture, requireEmpty = false) }
        compose.runOnIdle { vm = FinanceViewModel(app); viewModels.put("planning", vm) }
        compose.waitUntil(10_000) { vm.snapshot.value.accounts.any { it.id == "bank" } }
    }

    @After fun clean() {
        if (safe) {
            compose.runOnIdle { viewModels.clear() }
            check(app.packageName == "com.qbiexyz.mypocketfinance.debug")
            check(!BackupManager(app).connected())
            runBlocking { repository.replace(LedgerSnapshot(), requireEmpty = false) }
        }
    }

    @Test fun confirmationCreatesExactlyOneTransactionAndSkipCreatesNone() {
        val before = ledger()
        renderPlanning()
        listItem("recurring-list", "confirm-bill-$date").performClick()
        compose.onNodeWithTag("recurring-amount").performTextReplacement("15.55")
        compose.onNodeWithTag("recurring-date").performTextReplacement(date.plusDays(1).toString())
        compose.waitForInputLayout(compose.onNodeWithTag("submit-recurring")).assertIsEnabled().performClick()
        compose.onNodeWithTag("planning-form-error").assertExists()
        assertEquals(before.transactions, ledger().transactions)
        compose.onNodeWithTag("recurring-date").performScrollTo().performTextReplacement(date.toString())
        compose.waitForInputLayout(compose.onNodeWithTag("submit-recurring")).assertIsEnabled().performClick()
        awaitClosed { ledger().planning.occurrences.any { it.ruleId == "bill" } }
        val confirmed = ledger()
        assertEquals(before.transactions.size + 1, confirmed.transactions.size)
        val occurrence = confirmed.planning.occurrences.single { it.ruleId == "bill" }
        assertEquals(OccurrenceStatus.CONFIRMED, occurrence.status)
        assertEquals(1_555L, confirmed.transactions.single { it.id == occurrence.transactionId }.amountMinor)
        assertEquals(before.accounts, confirmed.accounts)
        listItem("recurring-list", "skip-salary-$date").performClick()
        compose.onNodeWithTag("submit-skip").performClick()
        awaitClosed { ledger().planning.occurrences.size == 2 }
        val skipped = ledger()
        assertEquals(confirmed.transactions, skipped.transactions)
        assertEquals(Ledger.balances(confirmed), Ledger.balances(skipped))
        compose.onNodeWithTag("confirm-bill-$date").assertDoesNotExist()
        compose.onNodeWithTag("skip-salary-$date").assertDoesNotExist()
        listItem("recurring-list", "toggle-recurring-history").performClick()
        listItem("recurring-list", "occurrence-${occurrence.id}").assert(hasAnyDescendant(hasText("$date · 已確認入帳")))
        screenshot("recurring-history")
    }

    @Test fun ruleCreationPauseAndEditingPreserveFinancialRows() {
        val before = ledger()
        renderPlanning()
        listItem("recurring-list", "add-rule").performClick()
        compose.onNodeWithTag("rule-title").performTextInput("測試新訂閱")
        compose.onNodeWithTag("rule-amount").performTextInput("99")
        compose.onNodeWithTag("rule-next").performClick()
        compose.onNodeWithContentDescription("固定收支帳戶").performClick()
        popup("測試銀行").performClick()
        compose.onNodeWithContentDescription("支出分類").performClick()
        compose.onNodeWithTag("picker-minor-meal").performClick()
        compose.onNodeWithTag("rule-next").performClick()
        compose.onNodeWithTag("rule-start").performTextReplacement(date.plusDays(1).toString())
        compose.onNodeWithTag("save-rule").performClick()
        awaitClosed { ledger().planning.rules.size == 3 }
        val rule = ledger().planning.rules.single { it.title == "測試新訂閱" }
        listItem("recurring-list", "toggle-recurring-rules").performClick()
        listItem("recurring-list", "toggle-rule-${rule.id}").performClick()
        compose.waitUntil(10_000) { ledger().planning.rules.single { it.id == rule.id }.active.not() }
        listItem("recurring-list", "edit-rule-${rule.id}").performClick()
        compose.onNodeWithTag("rule-amount").performTextReplacement("199")
        compose.onNodeWithTag("rule-next").performClick()
        compose.onNodeWithTag("rule-next").performClick()
        compose.onNodeWithTag("save-rule").performClick()
        awaitClosed { ledger().planning.rules.single { it.id == rule.id }.amountMinor == 19_900L }
        assertFalse(ledger().planning.rules.single { it.id == rule.id }.active)
        assertMoneyUnchanged(before, ledger())
    }

    @Test fun budgetCopyPreservesExistingLimitAndTotalsExcludeRepaymentsAndTransfers() {
        val before = ledger()
        renderPlanning()
        compose.onNodeWithTag("planning-tab-1").performClick()
        listItem("budgets-list", "budget-total").assert(hasAnyDescendant(hasText("已支出 100") and hasText("剩餘 1,900")))
        compose.onNodeWithTag("budget-total").assert(hasAnyDescendant(hasText("預計支出 120（尚未入帳）")))
        compose.onNodeWithTag("budget-projected-total").assertTextEquals("預計剩餘 1,780")
        listItem("budgets-list", "copy-budgets").performClick()
        compose.onNodeWithTag("submit-copy-budgets").performClick()
        awaitClosed { ledger().planning.budgets.any { it.month == month.toString() && it.major == "交通" } }
        assertEquals(200_000L, ledger().planning.budgets.single { it.id == "total" }.limitMinor)
        val copied = ledger().planning.budgets.single { it.month == month.toString() && it.major == "交通" }
        listItem("budgets-list", "edit-budget-${copied.id}").performClick()
        compose.onNodeWithTag("budget-limit").performTextReplacement("650")
        compose.onNodeWithTag("save-budget").performClick()
        awaitClosed { ledger().planning.budgets.single { it.id == copied.id }.limitMinor == 65_000L }
        listItem("budgets-list", "budget-total").assertExists()
        screenshot("budgets")
        listItem("budgets-list", "delete-budget-${copied.id}").performClick()
        compose.onNodeWithTag("submit-delete-budget").performClick()
        awaitClosed { ledger().planning.budgets.none { it.id == copied.id } }
        assertMoneyUnchanged(before, ledger())
    }

    @Test fun allocationAndReturnChangeOnlyPlanningAndRejectInsufficientFunds() {
        val before = ledger()
        renderPlanning()
        compose.onNodeWithTag("planning-tab-2").performClick()
        listItem("goals-list", "allocate-goal-trip").performClick()
        compose.onNodeWithTag("allocation-amount").performTextInput("999999")
        compose.onNodeWithTag("save-allocation").performClick()
        compose.onNodeWithTag("planning-form-error").assertExists()
        assertEquals(0L, ledger().planning.goals.single().allocatedMinor)
        compose.onNodeWithTag("allocation-amount").performScrollTo().performTextReplacement("1000")
        compose.onNodeWithTag("save-allocation").performClick()
        awaitClosed { ledger().planning.goals.single().allocatedMinor == 100_000L }
        assertMoneyUnchanged(before, ledger())
        listItem("goals-list", "allocate-goal-trip").performClick()
        compose.onNodeWithContentDescription("操作").performClick()
        popup("歸還分配").performClick()
        compose.onNodeWithTag("allocation-amount").performTextInput("400")
        compose.onNodeWithTag("save-allocation").performClick()
        awaitClosed { ledger().planning.goals.single().allocatedMinor == 60_000L }
        assertMoneyUnchanged(before, ledger())
        listItem("goals-list", "allocation-summary").assertExists()
        screenshot("goals")
        listItem("goals-list", "delete-goal-trip").performClick()
        compose.onNodeWithTag("submit-delete-goal").performClick()
        awaitClosed { ledger().planning.goals.isEmpty() }
        assertEquals(LedgerInsights.assets(before).depositsAndCashMinor, Planning.availableToAllocate(ledger()))
        assertMoneyUnchanged(before, ledger())
    }

    @Test fun failedGoalSaveKeepsEnteredValuesAndVisibleFeedback() {
        renderPlanning(failGoalSave = true)
        compose.onNodeWithTag("planning-tab-2").performClick()
        listItem("goals-list", "add-goal").performClick()
        compose.onNodeWithTag("goal-name").performTextInput("尚未保存的目標")
        compose.onNodeWithTag("goal-target").performTextInput("3000")
        compose.onNodeWithTag("save-goal").performClick()
        compose.onNodeWithTag("goal-name").performScrollTo().assertTextContains("尚未保存的目標")
        compose.onNodeWithTag("goal-target").assertTextContains("3000")
        compose.onNodeWithTag("planning-form-feedback").assertTextContains("測試儲存失敗，請重試。")
        assertEquals(1, ledger().planning.goals.size)
    }

    @Test fun goalCreationAndEditDoNotAllocateMoneyAndShortfallRemainsVisible() {
        val before = ledger()
        renderPlanning()
        compose.onNodeWithTag("planning-tab-2").performClick()
        listItem("goals-list", "add-goal").performClick()
        compose.onNodeWithTag("goal-name").performTextInput("測試備用金")
        compose.onNodeWithTag("goal-target").performTextInput("8000")
        compose.onNodeWithTag("save-goal").performClick()
        awaitClosed { ledger().planning.goals.size == 2 }
        val created = ledger().planning.goals.single { it.name == "測試備用金" }
        assertEquals(0L, created.allocatedMinor)
        listItem("goals-list", "edit-goal-${created.id}").performClick()
        compose.onNodeWithTag("goal-target").performTextReplacement("9000")
        compose.onNodeWithTag("save-goal").performClick()
        awaitClosed { ledger().planning.goals.single { it.id == created.id }.targetMinor == 900_000L }
        val shortfall = ledger().let { it.copy(planning = it.planning.copy(goals = it.planning.goals.map { goal -> if (goal.id == created.id) goal.copy(allocatedMinor = 2_000_000) else goal })) }
        runBlocking { repository.replace(shortfall, requireEmpty = false) }
        compose.waitUntil(10_000) { vm.snapshot.value.planning.goals.any { it.allocatedMinor == 2_000_000L } }
        listItem("goals-list", "allocation-shortfall").assertIsDisplayed()
        assertMoneyUnchanged(before, ledger())
    }

    @Test fun reconciliationFreezesBaselineUntilRefreshAndSavesMismatchWithoutAdjustingMoney() {
        var closed = false
        compose.setContent {
            val snapshot by vm.snapshot.collectAsState()
            val busy by vm.busy.collectAsState()
            val feedback by vm.message.collectAsState()
            var visible by remember { mutableStateOf(true) }
            PocketFinanceTheme {
                if (visible) ReconciliationSheet(snapshot, "bank", busy, feedback, { visible = false; closed = true }, vm::reconcileAccount, {})
            }
        }
        compose.onNodeWithTag("reconciliation-actual").performTextInput("123")
        val changed = ledger().let { it.copy(transactions = it.transactions + Transaction("late", date.toString(), TransactionType.INCOME, "合成核對中新增", 2_000, toAccountId = "bank")) }
        runBlocking { repository.replace(changed, requireEmpty = false) }
        compose.waitUntil(10_000) { vm.snapshot.value.transactions.any { it.id == "late" } }
        compose.onNodeWithTag("reconciliation-stale").assertExists()
        compose.onNodeWithTag("save-reconciliation").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("refresh-reconciliation").performScrollTo().performClick()
        compose.onNodeWithTag("reconciliation-actual").assertTextContains("123")
        screenshot("reconciliation")
        compose.onNodeWithTag("save-reconciliation").performScrollTo().performClick()
        compose.waitUntil(10_000) { closed && ledger().planning.reconciliations.size == 1 }
        val result = ledger()
        val record = result.planning.reconciliations.single()
        assertEquals(12_300L, record.actualBalanceMinor)
        assertEquals(Ledger.balances(changed).getValue("bank"), record.ledgerBalanceMinor)
        assertTrue(Planning.isCurrent(result, record))
        assertMoneyUnchanged(changed, result)
    }

    private fun renderPlanning(failGoalSave: Boolean = false) {
        compose.setContent {
            val snapshot by vm.snapshot.collectAsState()
            val busy by vm.busy.collectAsState()
            val feedback by vm.message.collectAsState()
            var forcedFailure by remember { mutableStateOf<String?>(null) }
            PocketFinanceTheme {
                // Match the real Scaffold's dark Surface and system insets in this standalone harness.
                Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = Ink) {
                    PlanningScreen(snapshot, busy, forcedFailure ?: feedback, vm::saveRule, vm::confirmRecurring, vm::skipRecurring,
                        vm::saveBudget, vm::deleteBudget, { if (failGoalSave) forcedFailure = "測試儲存失敗，請重試。" else vm.saveGoal(it) },
                        vm::allocateGoal, vm::deleteGoal, {}, false, vm::copyBudgets)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun ledger() = runBlocking { repository.snapshot() }
    private fun awaitClosed(condition: () -> Boolean) {
        compose.waitUntil(10_000) { condition() && compose.onAllNodesWithContentDescription("關閉").fetchSemanticsNodes().isEmpty() }
    }
    private fun popup(text: String) = compose.onNode(hasText(text, substring = false) and hasAnyAncestor(isPopup()))
    private fun listItem(list: String, tag: String): SemanticsNodeInteraction {
        if ((tag.startsWith("edit-budget-") || tag.startsWith("delete-budget-") || tag.startsWith("edit-goal-") || tag.startsWith("delete-goal-"))) {
            val menu = "menu-" + tag.substringAfter('-')
            compose.onNodeWithTag(list).performScrollToNode(hasTestTag(menu))
            compose.onNodeWithTag(menu).performClick()
            return compose.onNodeWithTag(tag)
        }
        compose.onNodeWithTag(list).performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag).performScrollTo()
    }
    private fun assertMoneyUnchanged(before: LedgerSnapshot, after: LedgerSnapshot) {
        // Room orders rows independently of an in-memory snapshot's append order.
        // Compare complete records by stable ID while retaining every field check.
        assertEquals(before.accounts.sortedBy { it.id }, after.accounts.sortedBy { it.id })
        assertEquals(before.categories.sortedBy { it.id }, after.categories.sortedBy { it.id })
        assertEquals(before.transactions.sortedBy { it.id }, after.transactions.sortedBy { it.id })
        assertEquals(Ledger.balances(before), Ledger.balances(after))
    }
    private fun screenshot(name: String) {
        check(app.packageName == "com.qbiexyz.mypocketfinance.debug")
        compose.waitForIdle()
        val image = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val directory = File(app.cacheDir, "validation-v020").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
}
