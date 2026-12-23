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
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** Synthetic debug ledger only, rendered on the same dark Surface as the real app. */
@RunWith(AndroidJUnit4::class)
class UndoSkipWorkflowTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var app: Application
    private lateinit var repository: LedgerRepository
    private lateinit var vm: FinanceViewModel
    private val viewModels = ViewModelStore()
    private var safe = false
    private val date = LocalDate.now(ZoneId.of("Asia/Taipei"))
    private val oldest get() = date.minusWeeks(24).toString()
    private val fixture: LedgerSnapshot get() {
        var snapshot = LedgerSnapshot(
            accounts = listOf(Account("cash", "合成現金", AccountKind.CASH, 100_000)),
            categories = listOf(Category("meal", "飲食", "餐飲")),
            planning = PlanningData(rules = listOf(
                RecurringRule("weekly", "合成每週支出", TransactionType.EXPENSE, 1_000, "cash", "meal", oldest, RecurrenceFrequency.WEEKLY),
                RecurringRule("paused", "合成暫停規則", TransactionType.EXPENSE, 2_000, "cash", "meal", date.toString(), RecurrenceFrequency.MONTHLY)
            ))
        )
        (0L..24L).forEach { offset -> snapshot = Planning.skip(snapshot, "weekly", date.minusWeeks(offset).toString(), date) }
        snapshot = Planning.skip(snapshot, "paused", date.toString(), date)
        return Planning.saveRule(snapshot, snapshot.planning.rules.single { it.id == "paused" }.copy(active = false))
    }

    @Before fun seed() {
        app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        assertEquals("com.qbiexyz.mypocketfinance.debug", app.packageName)
        assertFalse(BackupManager(app).connected())
        repository = LedgerRepository.get(app)
        safe = true
        runBlocking { repository.replace(fixture, requireEmpty = false) }
        compose.runOnIdle { vm = FinanceViewModel(app); viewModels.put("undo-skip", vm) }
        compose.waitUntil(10_000) { vm.snapshot.value.planning.occurrences.size == 26 }
    }

    @After fun clean() {
        if (safe) {
            compose.runOnIdle { viewModels.clear() }
            check(app.packageName == "com.qbiexyz.mypocketfinance.debug")
            check(!BackupManager(app).connected())
            runBlocking { repository.replace(LedgerSnapshot(), requireEmpty = false) }
        }
    }

    @Test fun olderSkippedHistoryCanBeReopenedWithoutPostingOrChangingBalances() {
        val before = ledger()
        renderPlanning()
        listItem("toggle-recurring-history").performClick()
        listItem("history-skipped-only").performClick()
        listItem("history-show-more").performClick()
        listItem("undo-skip-weekly-$oldest").performClick()
        compose.onNodeWithText("撤回後不會新增交易，也不會變動帳戶餘額。", substring = true).assertExists()
        screenshot("undo-skip-confirmation")
        compose.onNodeWithTag("submit-undo-skip").performClick()
        compose.waitUntil(10_000) {
            ledger().planning.occurrences.none { it.ruleId == "weekly" && it.dueDate == oldest } &&
                compose.onAllNodesWithTag("submit-undo-skip").fetchSemanticsNodes().isEmpty()
        }
        listItem("confirm-weekly-$oldest").assertIsDisplayed()
        screenshot("undo-skip-pending")
        val after = ledger()
        assertEquals(25, after.planning.occurrences.size)
        assertEquals(before.transactions, after.transactions)
        assertEquals(before.accounts, after.accounts)
        assertEquals(Ledger.balances(before), Ledger.balances(after))
        assertEquals(listOf(oldest), Planning.pending(after, date).map { it.dueDate })
    }

    @Test fun failedUndoKeepsConfirmationAndRetryDoesNotResumePausedRule() {
        val before = ledger()
        renderPlanning(failFirstUndo = true)
        listItem("toggle-recurring-history").performClick()
        listItem("undo-skip-paused-$date").performClick()
        compose.onNodeWithText("此規則仍保持暫停", substring = true).assertExists()
        compose.onNodeWithTag("submit-undo-skip").performClick()
        compose.onNodeWithTag("submit-undo-skip").assertExists()
        assertTrue(ledger().planning.occurrences.any { it.ruleId == "paused" })
        screenshot("undo-skip-failure")
        compose.onNodeWithTag("submit-undo-skip").performClick()
        compose.waitUntil(10_000) {
            ledger().planning.occurrences.none { it.ruleId == "paused" } &&
                compose.onAllNodesWithTag("submit-undo-skip").fetchSemanticsNodes().isEmpty()
        }
        val after = ledger()
        assertFalse(after.planning.rules.single { it.id == "paused" }.active)
        assertTrue(Planning.pending(after, date).none { it.rule.id == "paused" })
        assertEquals(before.transactions, after.transactions)
        assertEquals(Ledger.balances(before), Ledger.balances(after))
    }

    private fun renderPlanning(failFirstUndo: Boolean = false) {
        compose.setContent {
            val snapshot by vm.snapshot.collectAsState()
            val busy by vm.busy.collectAsState()
            val feedback by vm.message.collectAsState()
            var failNext by remember { mutableStateOf(failFirstUndo) }
            var failure by remember { mutableStateOf<String?>(null) }
            PocketFinanceTheme {
                Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = Ink) {
                    PlanningScreen(snapshot, busy, failure ?: feedback, vm::saveRule, vm::confirmRecurring, vm::skipRecurring,
                        vm::saveBudget, vm::deleteBudget, vm::saveGoal, vm::allocateGoal, vm::deleteGoal, {}, false, vm::copyBudgets,
                        onUndoSkip = { rule, due ->
                            if (failNext) { failNext = false; failure = "合成儲存失敗，請重試。" }
                            else { failure = null; vm.undoSkipped(rule, due) }
                        })
                }
            }
        }
    }
    private fun ledger() = runBlocking { repository.snapshot() }
    private fun listItem(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("recurring-list").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag).performScrollTo()
    }
    private fun screenshot(name: String) {
        check(app.packageName == "com.qbiexyz.mypocketfinance.debug")
        compose.waitForIdle()
        val bitmap = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val directory = File(app.cacheDir, "validation-v030").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
