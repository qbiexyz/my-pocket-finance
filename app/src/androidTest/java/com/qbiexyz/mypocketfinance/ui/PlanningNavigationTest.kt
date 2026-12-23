package com.qbiexyz.mypocketfinance.ui

import android.content.Context
import android.content.Intent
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
import com.qbiexyz.mypocketfinance.planning.AndroidReminderDelivery
import com.qbiexyz.mypocketfinance.planning.PlanningReminders
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId

/** Root navigation uses a synthetic debug ledger; no release data or cloud token. */
@RunWith(AndroidJUnit4::class)
class PlanningNavigationTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var context: Context
    private lateinit var repository: LedgerRepository
    private var scenario: ActivityScenario<MainActivity>? = null
    private var safe = false
    private val date = LocalDate.now(ZoneId.of("Asia/Taipei"))

    @Before fun seed() {
        context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        assertFalse(BackupManager(context).connected())
        repository = LedgerRepository.get(context)
        safe = true
        runBlocking { repository.replace(LedgerSnapshot(
            accounts = listOf(Account("cash", "測試現金", AccountKind.CASH, 100_000), Account("bank", "測試銀行", AccountKind.BANK, 100_000)),
            categories = listOf(Category("meal", "飲食", "餐飲")),
            transactions = listOf(
                Transaction("old", date.minusMonths(2).toString(), TransactionType.EXPENSE, "較早現金支出", 1_000, fromAccountId = "cash", categoryId = "meal"),
                Transaction("new", date.toString(), TransactionType.EXPENSE, "銀行支出", 2_000, fromAccountId = "bank", categoryId = "meal")
            )
        ), requireEmpty = false) }
    }

    @After fun clean() {
        scenario?.close()
        if (safe) {
            check(context.packageName == "com.qbiexyz.mypocketfinance.debug" && !BackupManager(context).connected())
            runBlocking { repository.replace(LedgerSnapshot(), requireEmpty = false) }
        }
    }

    @Test fun reconciliationOpensAllDatesForSelectedAccountAndSettingsRemainsAccessible() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        nav("帳戶")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("reconcile-cash").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("reconcile-cash"))
        compose.onNodeWithTag("reconcile-cash").performClick()
        compose.onNodeWithTag("reconciliation-transactions").performScrollTo().performClick()
        compose.onNodeWithTag("transactions-list").performScrollToNode(hasText("較早現金支出", substring = false))
        compose.onNodeWithText("較早現金支出", substring = false).assertIsDisplayed()
        compose.onNodeWithText("銀行支出", substring = false).assertDoesNotExist()
        nav("設定")
        compose.onNodeWithTag("settings-list").assertExists()
        assertEquals(2, runBlocking { repository.snapshot() }.transactions.size)
    }

    @Test fun reminderEntryOpensPlanningOnColdLaunchAndExistingActivity() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java).putExtra(PlanningReminders.EXTRA_OPEN_PLANNING, true))
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("recurring-list").fetchSemanticsNodes().isNotEmpty() }
        var first: MainActivity? = null
        scenario!!.onActivity { first = it }
        compose.onNodeWithTag("planning-tab-2").performClick()
        compose.onNodeWithTag("goals-list").assertExists()
        nav("設定")
        // Exercise the actual notification PendingIntent without posting a notification or requiring permission.
        AndroidReminderDelivery(context).notification().contentIntent.send()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("recurring-list").fetchSemanticsNodes().isNotEmpty() }
        scenario!!.onActivity { assertSame(first, it) }
        assertTrue(runBlocking { repository.snapshot() }.planning.occurrences.isEmpty())
    }

    private fun nav(label: String) = compose.onNode(hasText(label, substring = false) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
}
