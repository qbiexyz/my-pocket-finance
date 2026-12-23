package com.qbiexyz.mypocketfinance.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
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
import java.time.YearMonth
import java.time.ZoneId

/** All mutations are confined to an unconnected debug installation and synthetic ledger. */
@RunWith(AndroidJUnit4::class)
class TrashWorkflowTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var app: Application
    private lateinit var repository: LedgerRepository
    private lateinit var vm: FinanceViewModel
    private val viewModels = ViewModelStore()
    private var safe = false
    private val date = LocalDate.now(ZoneId.of("Asia/Taipei")).minusMonths(1).withDayOfMonth(1)
    private val fixture = LedgerSnapshot(
        accounts = listOf(Account("cash", "測試現金", AccountKind.CASH, 100_000), Account("card", "測試信用卡", AccountKind.CREDIT)),
        categories = listOf(Category("meal", "飲食", "餐飲"), Category("ride", "交通", "車資")),
        transactions = listOf(
            Transaction("normal", date.toString(), TransactionType.EXPENSE, "原日期餐飲", 12_300, fromAccountId = "cash", categoryId = "meal", note = "保留原備註", source = mapOf("fixture" to "normal")),
            Transaction("split", date.toString(), TransactionType.EXPENSE, "刷卡合併消費", 50_000, fromAccountId = "card", note = "整筆復原", source = mapOf("fixture" to "split"), splits = listOf(
                TransactionSplit("p1", "meal", 20_000, "餐點"), TransactionSplit("p2", "ride", 30_000, "車票")
            ))
        ),
        planning = PlanningData(budgets = listOf(MonthlyBudget("meal-limit", YearMonth.from(date).toString(), "飲食", 50_000)))
    )

    @Before fun seed() {
        app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        assertEquals("com.qbiexyz.mypocketfinance.debug", app.packageName)
        assertFalse(BackupManager(app).connected())
        repository = LedgerRepository.get(app)
        safe = true
        runBlocking { repository.replace(fixture, requireEmpty = false) }
        compose.runOnIdle { vm = FinanceViewModel(app); viewModels.put("trash", vm) }
        compose.waitUntil(10_000) { vm.snapshot.value.transactions.size == 2 }
    }

    @After fun clean() {
        if (safe) {
            compose.runOnIdle { viewModels.clear() }
            check(app.packageName == "com.qbiexyz.mypocketfinance.debug" && !BackupManager(app).connected())
            runBlocking { repository.replace(LedgerSnapshot(), requireEmpty = false) }
        }
    }

    @Test fun deleteAndRestorePreserveAllFieldsAndOriginalMonthIncludingSplitCredit() {
        val before = ledger()
        compose.runOnIdle { vm.deleteTransaction("normal"); vm.deleteTransaction("split") }
        compose.waitUntil(10_000) { vm.snapshot.value.trash.size == 2 && !vm.busy.value }
        assertEquals(0, ledger().transactions.size)
        assertEquals(100_000L, Ledger.balances(ledger()).getValue("cash"))
        assertEquals(0L, Ledger.balances(ledger()).getValue("card"))
        renderTrash()
        screenshot("trash")
        compose.onNodeWithTag("restore-split").performScrollTo().performClick()
        compose.onNodeWithText("所有拆分子項會一起復原。", substring = true).assertExists()
        screenshot("trash-restore")
        compose.onNodeWithTag("confirm-restore").performScrollTo().performClick()
        compose.waitUntil(10_000) { vm.snapshot.value.transactions.any { it.id == "split" } && !vm.busy.value }
        compose.onNodeWithTag("confirm-restore").assertDoesNotExist()
        assertEquals(before.transactions.single { it.id == "split" }, ledger().transactions.single())
        assertEquals(50_000L, Ledger.balances(ledger()).getValue("card"))
        compose.onNodeWithTag("restore-normal").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-restore").performScrollTo().performClick()
        compose.waitUntil(10_000) { vm.snapshot.value.trash.isEmpty() && !vm.busy.value }
        compose.onNodeWithTag("trash-empty").assertExists()
        val restored = ledger()
        assertEquals(before.transactions.sortedBy { it.id }, restored.transactions.sortedBy { it.id })
        assertEquals(before.accounts, restored.accounts)
        assertEquals(before.planning, restored.planning)
        assertEquals(Ledger.balances(before), Ledger.balances(restored))
        assertEquals(Ledger.monthSummary(before, YearMonth.from(date).toString()), Ledger.monthSummary(restored, YearMonth.from(date).toString()))
    }

    @Test fun restoreFailureKeepsConfirmationAndOriginalRecord() {
        compose.runOnIdle { vm.deleteTransaction("split") }
        compose.waitUntil(10_000) { vm.snapshot.value.trash.size == 1 && !vm.busy.value }
        val before = ledger()
        renderTrash(failRestore = true)
        compose.onNodeWithTag("restore-split").performScrollTo().performClick()
        compose.onNodeWithTag("confirm-restore").performScrollTo().performClick()
        compose.onNodeWithTag("restore-feedback").performScrollTo().assertTextContains("測試復原失敗，請重試。")
        compose.onNodeWithTag("confirm-restore").assertExists()
        assertEquals(before.transactions, ledger().transactions)
        assertEquals(before.trash, ledger().trash)
    }

    @Test fun trashedTransactionsPreventAccountKindChangeThatWouldCorruptRestore() {
        compose.runOnIdle { vm.deleteTransaction("split") }
        compose.waitUntil(10_000) { vm.snapshot.value.trash.size == 1 && !vm.busy.value }
        val account = ledger().accounts.single { it.id == "card" }
        compose.runOnIdle { vm.saveAccount(account.copy(kind = AccountKind.BANK)) }
        compose.waitUntil(10_000) { vm.message.value?.contains("垃圾桶") == true && !vm.busy.value }
        assertEquals(account, ledger().accounts.single { it.id == "card" })
        assertEquals(1, ledger().trash.size)
    }

    private fun renderTrash(failRestore: Boolean = false) {
        compose.setContent {
            val snapshot by vm.snapshot.collectAsState()
            val busy by vm.busy.collectAsState()
            val feedback by vm.message.collectAsState()
            var forcedFailure by remember { mutableStateOf<String?>(null) }
            PocketFinanceTheme {
                Surface(color = Ink) {
                    TrashSheet(snapshot, busy, forcedFailure ?: feedback, {}, {
                        if (failRestore) forcedFailure = "測試復原失敗，請重試。" else vm.restoreTransaction(it)
                    })
                }
            }
        }
        compose.waitForIdle()
    }

    private fun ledger() = runBlocking { repository.snapshot() }
    private fun screenshot(name: String) {
        compose.waitForIdle()
        val image = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val directory = File(app.cacheDir, "validation-v030").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
}
