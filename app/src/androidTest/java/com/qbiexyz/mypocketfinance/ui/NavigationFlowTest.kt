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
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.YearMonth
import java.time.ZoneId

/** Full navigation uses synthetic records only, in an unconfigured debug package. */
@RunWith(AndroidJUnit4::class)
class NavigationFlowTest {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var context: Context
    private lateinit var repository: LedgerRepository
    private var scenario: ActivityScenario<MainActivity>? = null
    private var safe = false
    private val current = YearMonth.now(ZoneId.of("Asia/Taipei"))
    private val previous = current.minusMonths(2)
    private val fixture = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH, 100_000), Account("card", "測試信用卡", AccountKind.CREDIT)) +
            (1..15).map { Account("bank-$it", "測試銀行$it", AccountKind.BANK, 100_000) },
        categories = listOf(Category("meal", "飲食", "餐飲")),
        transactions = (1..30).map { index ->
            val suffix = index.toString().padStart(2, '0')
            Transaction("keep-$suffix", previous.atDay(15).toString(), TransactionType.EXPENSE, "保留交易$suffix", 100, fromAccountId = "cash", categoryId = "meal")
        } + listOf(
            Transaction("income", previous.atDay(15).toString(), TransactionType.INCOME, "保留收入", 5_000, toAccountId = "cash"),
            Transaction("bank-current", current.atDay(1).toString(), TransactionType.EXPENSE, "帳戶本月支出", 1_000, fromAccountId = "bank-12", categoryId = "meal"),
            Transaction("bank-old", previous.atDay(1).toString(), TransactionType.INCOME, "帳戶歷史收入", 2_000, toAccountId = "bank-12"),
            Transaction("bank-transfer", previous.atDay(2).toString(), TransactionType.TRANSFER, "帳戶轉入", 3_000, fromAccountId = "cash", toAccountId = "bank-12"),
            Transaction("bank-repayment", current.atDay(1).toString(), TransactionType.REPAYMENT, "帳戶繳卡費", 500, fromAccountId = "bank-12", toAccountId = "card")
        )
    )

    @Before fun seed() {
        context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        assertFalse(BackupManager(context).connected())
        repository = LedgerRepository.get(context)
        safe = true
        runBlocking { repository.replace(fixture, requireEmpty = false) }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        val expected = "NT$ ${money(LedgerInsights.assets(fixture).depositsAndCashMinor)}"
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("current-assets") and hasAnyDescendant(hasText(expected, substring = false))).fetchSemanticsNodes().size == 1
        }
    }

    @After fun clean() {
        scenario?.close()
        if (safe) {
            check(context.packageName == "com.qbiexyz.mypocketfinance.debug")
            check(!BackupManager(context).connected())
            runBlocking { repository.replace(LedgerSnapshot(), requireEmpty = false) }
        }
    }

    @Test fun accountCardShowsAllMonthsAndReturnsToSamePositionWhileEditStaysSeparate() {
        nav("帳戶")
        val card = listItem("accounts-list", hasTestTag("account-card-bank-12"))
        val before = card.fetchSemanticsNode().boundsInRoot.top
        screenshot("account-navigation")
        card.performClick()
        compose.onNodeWithTag("transactions-all-period").assertExists()
        listItem("transactions-list", hasText("篩選結果 · 4 筆", substring = false)).assertIsDisplayed()
        listOf("帳戶本月支出", "帳戶歷史收入", "帳戶轉入", "帳戶繳卡費").forEach { title ->
            listItem("transactions-list", hasText(title, substring = false)).assertIsDisplayed()
        }
        listItem("transactions-list", hasTestTag("transactions-back")).performClick()
        compose.onNodeWithTag("account-card-bank-12").assertIsDisplayed()
        assertEquals(before, compose.onNodeWithTag("account-card-bank-12").fetchSemanticsNode().boundsInRoot.top, 2f)
        compose.onNodeWithTag("account-more-bank-12").performScrollTo().performClick()
        compose.onNodeWithTag("edit-account-bank-12").performClick()
        compose.onNodeWithTag("account-name").assertTextContains("測試銀行12")
        compose.onNodeWithTag("save-account").assertIsDisplayed()
        compose.onNodeWithTag("transactions-back").assertDoesNotExist()
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("尚未儲存", substring = false).assertDoesNotExist()
        assertEquals(fixture.accounts, ledger().accounts)
        assertEquals(fixture.transactions.toSet(), ledger().transactions.toSet())
    }

    @Test fun regularTransactionsRetainMonthQueryFiltersAndScrollAcrossTabsEditAndAccountDrill() {
        nav("交易")
        compose.chooseTransactionPeriod("month")
        compose.onNodeWithTag("month-year").performTextReplacement(previous.year.toString())
        compose.onNodeWithTag("month-option-${previous.monthValue}").performClick()
        listItem("transactions-list", hasTestTag("transaction-search")).performTextInput("保留")
        listItem("transactions-list", hasTestTag("transaction-filters")).performClick()
        compose.onNodeWithTag("category-filter").performScrollTo().performClick()
        compose.onNodeWithTag("filter-major-飲食").performClick()
        compose.onNodeWithTag("filter-back").performClick()
        compose.onNodeWithTag("account-filter").performScrollTo().performClick()
        compose.onNodeWithTag("filter-account-cash").performClick()
        compose.onNodeWithTag("finish-filters").performClick()
        assertActiveFilters()
        screenshot("transaction-filter-summary")
        listItem("transactions-list", hasText("篩選結果 · 30 筆", substring = false)).assertIsDisplayed()
        val row = listItem("transactions-list", hasText("保留交易08", substring = false))
        val before = row.fetchSemanticsNode().boundsInRoot.top
        nav("設定")
        nav("交易")
        compose.onNodeWithText("保留交易08", substring = false).assertIsDisplayed()
        assertEquals(before, compose.onNodeWithText("保留交易08", substring = false).fetchSemanticsNode().boundsInRoot.top, 2f)
        compose.onNodeWithText("保留交易08", substring = false).performClick()
        compose.onNodeWithTag("entry-add-note").performScrollTo().performClick()
        compose.onNodeWithTag("entry-note").performScrollTo().performTextReplacement("保留畫面測試")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.waitUntil(10_000) { ledger().transactions.single { it.id == "keep-08" }.note == "保留畫面測試" }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("save-transaction").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("保留交易08", substring = false).assertIsDisplayed()
        assertEquals(before, compose.onNodeWithText("保留交易08", substring = false).fetchSemanticsNode().boundsInRoot.top, 2f)
        nav("帳戶")
        listItem("accounts-list", hasTestTag("account-card-bank-12")).performClick()
        listItem("transactions-list", hasText("篩選結果 · 4 筆", substring = false)).assertIsDisplayed()
        nav("交易")
        compose.onNodeWithText("保留交易08", substring = false).assertIsDisplayed()
        listItem("transactions-list", hasTestTag("transaction-search")).assertTextContains("保留")
        assertActiveFilters()
        listItem("transactions-list", hasTestTag("choose-month")).assertTextContains("${previous.year} 年 ${previous.monthValue} 月")
        assertEquals(Ledger.balances(fixture), Ledger.balances(ledger()))
        assertEquals(fixture.transactions.size, ledger().transactions.size)
    }

    private fun assertActiveFilters() {
        listItem("transactions-list", hasTestTag("active-filter-summary"))
        listOf("remove-filter-type" to "支出", "remove-filter-major-飲食" to "飲食", "remove-filter-account-cash" to "現金").forEach { (tag, text) ->
            compose.onNodeWithTag("active-filter-chips").performScrollToNode(hasTestTag(tag))
            compose.onNodeWithTag(tag).assertTextContains(text)
        }
    }

    private fun nav(label: String) {
        compose.onNode(hasText(label, substring = false) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        compose.waitForIdle()
    }
    private fun listItem(list: String, matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag(list).performScrollToNode(matcher)
        return compose.onNode(matcher).performScrollTo()
    }
    private fun ledger() = runBlocking { repository.snapshot() }
    private fun screenshot(name: String) {
        check(context.packageName == "com.qbiexyz.mypocketfinance.debug")
        check(!BackupManager(context).connected())
        compose.waitForIdle()
        val image = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val directory = File(context.cacheDir, "validation-v032").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
}
