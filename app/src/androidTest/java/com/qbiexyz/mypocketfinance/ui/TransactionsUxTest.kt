package com.qbiexyz.mypocketfinance.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.YearMonth

/** Pure synthetic screen host: no repository, token, or network is accessed. */
@RunWith(AndroidJUnit4::class)
class TransactionsUxTest {
    @get:Rule val compose = createComposeRule()
    private val restoration = StateRestorationTester(compose)
    private var snapshot by mutableStateOf(LedgerSnapshot(
        accounts = listOf(Account("card", "玉山信用卡", AccountKind.CREDIT), Account("cash", "現金", AccountKind.CASH), Account("bank", "玉山銀行", AccountKind.BANK)),
        categories = listOf(Category("meal", "飲食", "餐飲"), Category("drink", "飲食", "飲料"), Category("ride", "交通", "車資")),
        transactions = listOf(
            expense("drink", "2026-09-12", "相同飲料", "drink"),
            expense("meal", "2026-09-12", "相同午餐", "meal"),
            expense("ride", "2026-09-12", "相同車資", "ride", "cash"),
            Transaction("income", "2026-09-12", TransactionType.INCOME, "相同薪資", 100_000, toAccountId = "bank"),
            expense("other-month", "2026-10-12", "相同跨月", "drink")
        )
    ))
    private var backCount = 0

    @Test fun shortcutPersistsQueryAndAccountAndUsesTheCurrentMonth() {
        val label = "刷卡搜尋"
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("transaction_filter_shortcuts", android.content.Context.MODE_PRIVATE)
        preferences.edit().remove(label).commit()
        try {
            show(initialAccount = "card")
            item(hasTestTag("transaction-search")).performTextReplacement("相同")
            openFilters()
            compose.onNodeWithTag("filter-shortcuts").performClick()
            compose.onNodeWithTag("save-filter-shortcut").performClick()
            compose.onNodeWithTag("shortcut-name").performTextReplacement(label)
            compose.onNodeWithText("儲存").performClick()
            compose.onNodeWithTag("apply-shortcut-$label").assertIsEnabled()
            finishFilters()
            item(hasTestTag("clear-active-filters")).performClick()
            item(hasTestTag("transaction-search")).performTextReplacement("不存在")
            compose.chooseTransactionPeriod("month")
            compose.onNodeWithTag("month-option-10").performClick()
            restoration.emulateSavedInstanceStateRestore()
            openFilters()
            compose.onNodeWithTag("filter-shortcuts").performClick()
            compose.onNodeWithTag("apply-shortcut-$label").performClick()
            item(hasTestTag("choose-month")).assertTextContains("2026 年 10 月")
            item(hasTestTag("transaction-search")).assertTextContains("相同")
            item(hasTestTag("active-filter-summary")).assert(hasAnyDescendant(hasText("玉山信用卡")))
            item(hasTestTag("transaction-row-other-month")).assertIsDisplayed()
            item(hasTestTag("transaction-search")).performClick().performTextReplacement("不存在")
            item(hasTestTag("recent-filter-$label")).performClick()
            item(hasTestTag("transaction-search")).assertTextContains("相同")
            item(hasTestTag("transaction-row-other-month")).assertIsDisplayed()
            openFilters()
            compose.onNodeWithTag("filter-shortcuts").performClick()
            compose.onNodeWithContentDescription("刪除捷徑 $label").performClick()
            compose.onNodeWithText("取消").performClick()
            compose.onNodeWithTag("apply-shortcut-$label").assertExists()
            compose.onNodeWithContentDescription("刪除捷徑 $label").performClick()
            compose.onNodeWithText("刪除").performClick()
            compose.onNodeWithTag("apply-shortcut-$label").assertDoesNotExist()
            finishFilters()
            item(hasTestTag("transaction-row-other-month")).assertIsDisplayed()
        } finally { preferences.edit().remove(label).commit() }
    }

    @Test fun shortcutTracksSelectedCategoryIdsAndRejectsMissingReferences() {
        val range = TransactionAmount.parse(AmountMode.BETWEEN, "10", "20")
        val shortcut = FilterShortcut.capture(snapshot, TransactionType.EXPENSE, "午餐", listOf("card"),
            listOf("飲食", "交通"), listOf("drink"), range)
        val updated = snapshot.copy(accounts = snapshot.accounts.map { it.copy(archived = true) },
            categories = snapshot.categories.map { if (it.id == "meal") it.copy(major = "新飲食", archived = true) else it } +
                listOf(Category("never", "飲食", "水果"), Category("include", "交通", "火車")))
        val filter = requireNotNull(shortcut.resolve(updated))
        assertEquals(setOf("交通", "新飲食"), filter.majorCategories)
        assertEquals(setOf("meal", "ride", "include"), filter.categoryIds)
        assertEquals(range, filter.amount)
        assertNull(shortcut.resolve(updated.copy(accounts = emptyList())))
        assertNull(shortcut.resolve(updated.copy(categories = updated.categories.filter { it.id != "meal" })))
        assertNull(shortcut.resolve(updated.copy(categories = updated.categories.filter { it.major != "交通" })))
    }

    @Test fun wideningAnEmptySearchKeepsItsOtherConditionsAndCanReturnToTheDay() {
        val q = com.qbiexyz.mypocketfinance.ai.AiQuery("2026-09-11", "2026-09-11", "EXPENSE",
            accountIds = listOf("card"), categoryIds = listOf("drink"), amountMode = AmountMode.GTE, amountValue = "10")
        show(aiQuery = q)
        item(hasTestTag("transaction-search")).performTextReplacement("相同")
        compose.waitForInputLayout(compose.onNodeWithTag("transaction-search"))
        item(hasTestTag("empty-whole-month")).performClick()
        item(hasText("篩選結果 · 1 筆")).assertIsDisplayed()
        item(hasTestTag("transaction-row-drink")).assertIsDisplayed()
        item(hasTestTag("restore-search-window")).performClick()
        item(hasText("篩選結果 · 0 筆")).assertIsDisplayed()
        item(hasTestTag("empty-all-months")).performClick()
        item(hasText("篩選結果 · 2 筆")).assertIsDisplayed()
        item(hasTestTag("transaction-search")).assertTextContains("相同")
        chip("remove-filter-account-card").assertExists()
        chip("remove-filter-amount").assertExists()
        item(hasTestTag("restore-search-window")).performClick()
        item(hasText("2026-09-11～2026-09-11")).assertIsDisplayed()
    }

    @Test fun searchExplainsRoundedSplitMatchesAndKeepsTheWholeAmount() {
        snapshot = snapshot.copy(transactions = listOf(Transaction("portions", "2026-10-11",
            TransactionType.EXPENSE, "拆分", 10000L, "card", splits = listOf(
                TransactionSplit("a", "meal", 8460L, "午餐"), TransactionSplit("b", "drink", 1540L, "紅茶")))))
        show()
        item(hasTestTag("transaction-search")).performTextReplacement("85")
        item(hasTestTag("transaction-row-portions")).assertTextContains("−100")
        compose.onNodeWithTag("split-match-portions", useUnmergedTree = true).assertTextContains("午餐 85", substring = true)
    }

    @Test fun aiFilterOpensWithExactDayAccountAndAmountAndRemainsEditable() {
        val q = com.qbiexyz.mypocketfinance.ai.AiQuery("2026-09-12", "2026-09-12", "EXPENSE",
            accountIds = listOf("card"), categoryIds = listOf("drink"), amountMode = AmountMode.GTE, amountValue = "10")
        snapshot = snapshot.copy(transactions = snapshot.transactions + expense("wrong-day", "2026-09-11", "前一天", "drink"))
        show(aiQuery = q)
        item(hasText("篩選結果 · 1 筆")).assertIsDisplayed()
        item(hasTestTag("transaction-row-drink")).assertIsDisplayed()
        chip("remove-filter-amount").assertTextContains("10 元以上").performClick()
        item(hasText("篩選結果 · 1 筆")).assertIsDisplayed()
        chip("remove-filter-major-飲食").performClick()
        item(hasText("篩選結果 · 2 筆")).assertIsDisplayed()
    }

    @Test fun selectedMinorsHaveIndividualDismissActionsAndKeepThePeriod() {
        snapshot = snapshot.copy(categories = snapshot.categories + Category("other", "飲食", "其他"))
        show(aiQuery = com.qbiexyz.mypocketfinance.ai.AiQuery("2026-09-12", "2026-09-12", "EXPENSE",
            categoryIds = listOf("meal", "drink")))
        item(hasText("篩選結果 · 2 筆")).assertIsDisplayed()
        chip("remove-filter-minor-meal").assertTextContains("飲食／餐飲").performClick()
        chip("remove-filter-major-飲食").assertTextContains("飲食／飲料")
        item(hasText("篩選結果 · 1 筆")).assertIsDisplayed()
        item(hasTestTag("transaction-row-drink")).assertIsDisplayed()
    }

    @Test fun exactAmountUsesWholeRowsAndCanBeRemoved() {
        show()
        openFilters()
        compose.onNodeWithTag("amount-filter").performScrollTo().performClick()
        compose.onNodeWithTag("amount-first").performTextInput("10")
        compose.captureValidation("whole-amount-filter")
        compose.onNodeWithTag("apply-amount").performScrollTo().performClick()
        finishFilters()
        item(hasText("篩選結果 · 1 筆")).assertIsDisplayed()
        chip("remove-filter-amount").assertTextContains("等於 10 元").performClick()
        compose.onNodeWithTag("active-filter-summary").assertDoesNotExist()
    }

    @Test fun summaryAndBothClearActionsKeepSearchAndMonthMode() {
        show()
        compose.onNodeWithTag("active-filter-summary").assertDoesNotExist()
        item(hasContentDescription("上一個月")).performClick()
        item(hasTestTag("choose-month")).assertTextContains("2026 年 9 月")
        item(hasTestTag("transaction-search")).performTextInput("相同")
        openFilters()
        compose.onNodeWithTag("category-filter").performScrollTo().performClick()
        compose.onNodeWithTag("filter-major-飲食").performScrollTo().performClick()
        compose.onNodeWithTag("filter-major-飲食").performScrollTo().performClick()
        compose.onNodeWithTag("filter-minor-meal").performClick()
        compose.onNodeWithTag("filter-back").performClick()
        compose.onNodeWithTag("filter-back").performClick()
        compose.onNodeWithTag("account-filter").performScrollTo().performClick()
        compose.onNodeWithTag("filter-account-card").performScrollTo().performClick()
        finishFilters()
        item(hasTestTag("active-filter-summary"))
        compose.onNodeWithTag("remove-filter-type").assertTextContains("支出")
        chip("remove-filter-major-飲食").assertTextContains("飲食／飲料")
        chip("remove-filter-account-card").assertTextContains("玉山信用卡")
        item(hasText("篩選結果 · 1 筆", substring = false)).assertIsDisplayed()
        item(hasTestTag("clear-active-filters")).performClick()
        compose.onNodeWithTag("active-filter-summary").assertDoesNotExist()
        item(hasTestTag("transaction-search")).assertTextContains("相同")
        item(hasTestTag("choose-month")).assertTextContains("2026 年 9 月")
        item(hasTestTag("choose-month")).assertExists()
        item(hasText("篩選結果 · 4 筆", substring = false)).assertIsDisplayed()

        compose.chooseTransactionPeriod("all")
        openFilters()
        compose.onNodeWithTag("type-INCOME").performClick()
        compose.onNodeWithTag("clear-filters").performScrollTo().performClick()
        finishFilters()
        compose.onNodeWithTag("active-filter-summary").assertDoesNotExist()
        item(hasTestTag("transactions-all-period")).assertExists()
        item(hasTestTag("transaction-search")).assertTextContains("相同")
        item(hasText("篩選結果 · 5 筆", substring = false)).assertIsDisplayed()
        compose.chooseTransactionPeriod("month")
        compose.onNodeWithTag("month-option-9").performClick()
        item(hasTestTag("choose-month")).assertTextContains("2026 年 9 月")
        item(hasText("篩選結果 · 4 筆", substring = false)).assertIsDisplayed()
    }

    @Test fun editingAndSavedStateRestoreKeepFilterQueryAndScrollPosition() {
        snapshot = snapshot.copy(transactions = (1..60).map { index ->
            expense("tx-${index.toString().padStart(2, '0')}", "2026-10-12", "測試記錄 ${index.toString().padStart(2, '0')}", "meal")
        })
        show()
        item(hasTestTag("transaction-search")).performTextInput("測試記錄")
        openFilters()
        compose.onNodeWithTag("type-EXPENSE").performClick()
        finishFilters()
        val title = "測試記錄 30"
        val target = item(hasText(title, substring = false))
        val originalTop = target.fetchSemanticsNode().boundsInRoot.top
        target.performClick()
        compose.onNode(hasText("金額", substring = false) and hasSetTextAction()).performTextReplacement("99")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("save-transaction").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText(title, substring = false).assertIsDisplayed()
        assertEquals(originalTop, compose.onNodeWithText(title, substring = false).fetchSemanticsNode().boundsInRoot.top, 2f)
        assertEquals(9_900L, snapshot.transactions.single { it.id == "tx-30" }.amountMinor)

        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText(title, substring = false).assertIsDisplayed()
        assertEquals(originalTop, compose.onNodeWithText(title, substring = false).fetchSemanticsNode().boundsInRoot.top, 2f)
        item(hasTestTag("transaction-search")).assertTextContains("測試記錄")
        item(hasTestTag("active-filter-summary")).assert(hasAnyDescendant(hasText("支出", substring = false)))
        item(hasTestTag("choose-month")).assertTextContains("2026 年 10 月")
    }

    @Test fun accountDrilldownHasBackAndDoesNotShowStaleAccountAfterClearing() {
        show(initialAccount = "card")
        compose.onNodeWithContentDescription("返回帳戶").assertIsDisplayed()
        item(hasTestTag("active-filter-summary")).assert(hasAnyDescendant(hasText("玉山信用卡", substring = false)))
        item(hasTestTag("transactions-all-period")).assertExists()
        item(hasTestTag("clear-active-filters")).performClick()
        compose.onNodeWithTag("active-filter-summary").assertDoesNotExist()
        compose.onNodeWithText("玉山信用卡", substring = false).assertDoesNotExist()
        item(hasTestTag("transactions-back")).performClick()
        assertEquals(1, backCount)
    }

    @Test fun individualChipsKeepOtherConditionsSearchAndPeriod() {
        show()
        compose.chooseTransactionPeriod("all")
        item(hasTestTag("transaction-search")).performTextInput("相同")
        openFilters()
        compose.onNodeWithTag("category-filter").performScrollTo().performClick()
        compose.onNodeWithTag("filter-major-飲食").performScrollTo().performClick()
        compose.onNodeWithTag("filter-major-飲食").performScrollTo().performClick()
        compose.onNodeWithTag("filter-minor-meal").performClick()
        compose.onNodeWithTag("filter-back").performClick()
        compose.onNodeWithTag("filter-major-交通").performScrollTo().performClick()
        compose.onNodeWithTag("filter-back").performClick()
        compose.onNodeWithTag("account-filter").performScrollTo().performClick()
        compose.onNodeWithTag("filter-account-card").performScrollTo().performClick()
        finishFilters()
        item(hasText("篩選結果 · 2 筆", substring = false)).assertIsDisplayed()
        item(hasTestTag("active-filter-summary"))
        screenshot("filter-chips")
        chip("remove-filter-major-交通").performClick()
        chip("remove-filter-major-飲食").assertTextContains("飲食／飲料")
        chip("remove-filter-type").performClick()
        item(hasText("篩選結果 · 2 筆", substring = false)).assertIsDisplayed()
        chip("remove-filter-major-飲食").performClick()
        item(hasText("篩選結果 · 3 筆", substring = false)).assertIsDisplayed()
        chip("remove-filter-account-card").performClick()
        compose.onNodeWithTag("active-filter-summary").assertDoesNotExist()
        item(hasText("篩選結果 · 5 筆", substring = false)).assertIsDisplayed()
        item(hasTestTag("transaction-search")).assertTextContains("相同")
        item(hasTestTag("transactions-all-period")).assertExists()
    }

    @Test fun customRangeAppliesOnlyOnConfirmationAndSurvivesRestoration() {
        show()
        compose.chooseTransactionPeriod("all")
        compose.chooseTransactionPeriod("range")
        compose.onNodeWithText("取消", substring = false).performClick()
        item(hasTestTag("transactions-all-period")).assertExists()
        compose.chooseTransactionPeriod("range")
        compose.onNode(hasContentDescription("上一個月") and hasAnyAncestor(hasTestTag("range-end"))).performClick()
        compose.onNodeWithTag("apply-range").assertIsNotEnabled()
        compose.onNodeWithTag("range-error").assertIsDisplayed()
        compose.onNode(hasContentDescription("下一個月") and hasAnyAncestor(hasTestTag("range-end"))).performClick()
        compose.onNode(hasContentDescription("上一個月") and hasAnyAncestor(hasTestTag("range-start"))).performClick()
        compose.onNodeWithTag("apply-range").performClick()
        item(hasTestTag("transactions-period")).assertTextContains("2026-09 ～ 2026-10")
        item(hasText("篩選結果 · 5 筆", substring = false)).assertIsDisplayed()
        screenshot("custom-period")
        restoration.emulateSavedInstanceStateRestore()
        item(hasTestTag("transactions-period")).assertExists()
        compose.chooseTransactionPeriod("range")
        compose.onNode(hasContentDescription("下一個月") and hasAnyAncestor(hasTestTag("range-start"))).performClick()
        compose.onNodeWithText("取消", substring = false).performClick()
        item(hasTestTag("transactions-period")).assertTextContains("2026-09 ～ 2026-10")
        compose.chooseTransactionPeriod("month")
        compose.onNodeWithTag("month-option-10").performClick()
        item(hasTestTag("choose-month")).assertTextContains("2026 年 10 月")
        item(hasText("篩選結果 · 1 筆", substring = false)).assertIsDisplayed()
    }

    @Test fun dailyHeaderStaysVisibleChangesWithDayAndRowsOmitRepeatedDate() {
        snapshot = snapshot.copy(transactions = listOf("2026-10-12", "2026-10-11").flatMap { day ->
            (1..30).map { index -> expense("$day-$index", day, "$day 記錄 $index", "meal") }
        })
        show()
        item(hasTestTag("transaction-row-2026-10-12-20"))
        compose.onNodeWithTag("daily-2026-10-12").assertIsDisplayed().assert(hasAnyDescendant(hasText("收入 0 · 支出 300")))
        val top = compose.onNodeWithTag("daily-2026-10-12").fetchSemanticsNode().boundsInRoot.top
        item(hasTestTag("transaction-row-2026-10-11-20"))
        compose.onNodeWithTag("daily-2026-10-11").assertIsDisplayed().assert(hasAnyDescendant(hasText("收入 0 · 支出 300")))
        assertEquals(top, compose.onNodeWithTag("daily-2026-10-11").fetchSemanticsNode().boundsInRoot.top, 2f)
        compose.onNodeWithText("10/11", substring = false).assertDoesNotExist()
        screenshot("sticky-day")
    }

    private fun chip(tag: String): SemanticsNodeInteraction {
        item(hasTestTag("active-filter-summary"))
        compose.onNodeWithTag("active-filter-chips").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag)
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val file = java.io.File(instrumentation.targetContext.cacheDir, "validation-v063/$name.png")
        file.parentFile!!.mkdirs()
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun show(initialAccount: String? = null, aiQuery: com.qbiexyz.mypocketfinance.ai.AiQuery? = null) {
        restoration.setContent {
            PocketFinanceTheme {
                var month by rememberSaveable { mutableStateOf("2026-10") }
                var editing by remember { mutableStateOf<Transaction?>(null) }
                Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = Ink) {
                    TransactionsScreen(snapshot, YearMonth.parse(month), { month = it.toString() }, null,
                        initialQuery = aiQuery, initialPeriod = aiQuery?.let { MonthRange(YearMonth.parse(it.startDate.take(7)), YearMonth.parse(it.endDate.take(7))) },
                          initialAccount = initialAccount, onBack = if (initialAccount == null) null else ({ backCount++ })) {
                        editing = it
                    }
                    editing?.let { original ->
                        TransactionEditor(snapshot, original, null, false, false, false, null,
                            onClose = { editing = null }, onSave = { saved, _ ->
                                snapshot = snapshot.copy(transactions = snapshot.transactions.map { if (it.id == saved.id) saved else it })
                                editing = null
                            }, onSaveFavorite = {}, onDelete = {})
                    }
                }
            }
        }
    }

    @Test fun overviewExpenseDrillKeepsRefundsAndSplitsButExcludesFutureEntries() {
        val now = today()
        val month = YearMonth.from(now)
        val tomorrow = now.plusDays(1)
        val period = MonthRange(month, YearMonth.from(tomorrow))
        val source = Transaction("source", now.toString(), TransactionType.EXPENSE, "餐費", 10_000, "cash",
            splits = listOf(TransactionSplit("p1", "meal", 6_000), TransactionSplit("p2", "drink", 4_000)))
        val returned = Transaction("returned", now.toString(), TransactionType.REFUND, "退餐費", 2_000,
            toAccountId = "cash", refundedTransactionId = "source", categoryId = "meal")
        val future = expense("future", tomorrow.toString(), "明天餐費", "meal")
        val ledger = snapshot.copy(transactions = listOf(source, returned, future))
        val route = TransactionRoute(0, month.toString(), start = month.toString(), end = period.end.toString(),
            totalsType = TransactionType.EXPENSE)
        compose.setContent {
            PocketFinanceTheme {
                TransactionsScreen(ledger, month, {}, null, initialPeriod = route.period, initialType = route.totalsType,
                    recordedOnly = route.recordedOnly, onTransaction = {})
            }
        }
        item(hasTestTag("filtered-totals")).assert(hasAnyDescendant(hasText("篩選結果 · 2 筆")))
            .assert(hasAnyDescendant(hasText("80")))
        item(hasTestTag("transaction-row-returned")).assertExists()
        item(hasTestTag("transaction-search")).performTextReplacement("明天餐費")
        item(hasTestTag("empty-all-months")).performClick()
        item(hasTestTag("remove-cutoff")).performClick()
        item(hasTestTag("transaction-row-future")).assertExists()
        item(hasTestTag("restore-search-window")).performClick()
        item(hasTestTag("remove-cutoff")).assertExists()
        item(hasTestTag("transaction-search")).performTextClearance()
        item(hasTestTag("remove-cutoff")).performClick()
        item(hasTestTag("filtered-totals")).assert(hasAnyDescendant(hasText("篩選結果 · 3 筆")))
        item(hasTestTag("transaction-row-future")).assertExists()
    }

    @Test fun calendarUsesCurrentFiltersAndDayCanBeCleared() {
        snapshot = snapshot.copy(transactions = snapshot.transactions + expense("extra", "2026-10-13", "早餐", "meal"))
        show()
        item(hasTestTag("transaction-calendar")).performClick()
        compose.onNodeWithTag("calendar-2026-10-12").assertContentDescriptionContains("淨支出", substring = true)
        compose.captureValidation("transaction-calendar")
        compose.onNodeWithTag("calendar-2026-10-12").performClick()
        item(hasText("篩選結果 · 1 筆")).assertIsDisplayed()
        item(hasTestTag("transaction-row-other-month")).assertIsDisplayed()
        item(hasTestTag("remove-calendar-day")).performClick()
        item(hasText("篩選結果 · 2 筆")).assertIsDisplayed()
        item(hasTestTag("transaction-search")).performTextInput("早餐")
        item(hasTestTag("transaction-calendar")).performClick()
        compose.onNodeWithTag("calendar-2026-10-12").assertContentDescriptionContains("沒有符合交易", substring = true)
    }

    private fun openFilters() = item(hasTestTag("transaction-filters")).performClick()
    private fun finishFilters() = compose.onNodeWithTag("finish-filters").performClick()
    private fun item(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag("transactions-list").performScrollToNode(matcher)
        return compose.onNode(matcher).performScrollTo()
    }
    private fun expense(id: String, date: String, title: String, category: String, account: String = "card") =
        Transaction(id, date, TransactionType.EXPENSE, title, 1_000, fromAccountId = account, categoryId = category)
}
