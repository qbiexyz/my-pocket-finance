package com.qbiexyz.mypocketfinance.ui

import android.content.Intent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.MainActivity
import com.qbiexyz.mypocketfinance.backup.BackupManager
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.data.LedgerRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ReconciliationReturnTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun accountDraftSurvivesTransactionLookupAndRequiresExplicitRefreshAfterChanges() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        check(context.packageName == "com.qbiexyz.mypocketfinance.debug" && !BackupManager(context).connected())
        val repository = LedgerRepository.get(context)
        val day = today().toString()
        val initial = LedgerSnapshot(
            accounts = listOf(Account("bank", "合成帳戶", AccountKind.BANK, 10_000)),
            transactions = listOf(Transaction("one", day, TransactionType.INCOME, "測試收入", 1_000, toAccountId = "bank"))
        )
        val changed = initial.copy(transactions = initial.transactions +
            Transaction("two", day, TransactionType.INCOME, "補記收入", 500, toAccountId = "bank"))
        fun waitForTag(tag: String) = compose.waitUntil(15_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
        runBlocking { repository.replace(initial, requireEmpty = false) }
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                waitForTag("current-assets")
                compose.onNode(hasText("帳戶") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
                waitForTag("accounts-list")
                compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("reconcile-bank"))
                compose.onNodeWithTag("reconcile-bank").performClick()
                compose.onNodeWithTag("reconciliation-actual").performScrollTo().performTextReplacement("115")
                Espresso.closeSoftKeyboard()
                compose.onNodeWithTag("reconciliation-transactions").performScrollTo().performClick()
                waitForTag("transactions-list")
                runBlocking { repository.replace(changed, requireEmpty = false) }
                scenario.recreate()
                waitForTag("transactions-list")
                Espresso.pressBack()
                waitForTag("reconciliation-stale")
                compose.onNodeWithTag("reconciliation-actual").assertTextContains("115")
                compose.onNodeWithTag("save-reconciliation").performScrollTo().assertIsNotEnabled()
                compose.onNodeWithTag("refresh-reconciliation").performScrollTo().performClick()
                compose.onNodeWithText("金額相符").assertExists()
                compose.onNodeWithTag("save-reconciliation").assertIsEnabled()
                assertTrue(runBlocking { repository.snapshot() }.planning.reconciliations.isEmpty())
            }
        } finally {
            check(!BackupManager(context).connected())
            runBlocking { repository.replace(LedgerSnapshot(), requireEmpty = false) }
        }
    }
}
