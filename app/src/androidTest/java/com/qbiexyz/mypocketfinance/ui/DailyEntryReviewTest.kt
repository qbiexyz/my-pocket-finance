package com.qbiexyz.mypocketfinance.ui

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.data.FinancePreferences
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

/** Synthetic data, no Room writes. Seed the FX cache so corrections need no network. */
class DailyEntryReviewTest {
    @get:Rule val compose = createComposeRule()
    private val date = today()
    private val base = LedgerSnapshot(
        accounts = listOf(
            Account("test-card", "玉山信用卡", AccountKind.CREDIT),
            Account("test-other", "測試海外卡", AccountKind.CREDIT),
            Account("test-bank", "測試銀行", AccountKind.BANK),
            Account("test-cash", "現金", AccountKind.CASH),
            Account("test-archived", "停用帳戶", AccountKind.CASH, archived = true)
        ),
        categories = listOf(Category("test-food", "飲食", "測試餐點")),
        planning = PlanningData(cardSetup = CardBillingSetup("test-card", "test-bank", 15, 25)),
        quickNames = (1..20).map { "測試品項$it" }
    )
    private val manual = Transaction("manual", date.toString(), TransactionType.EXPENSE, "測試品項20",
        12_000L, "test-cash", categoryId = "test-food")
    private val preferences by lazy {
        InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("entry_preferences", Context.MODE_PRIVATE)
    }
    @get:Rule val accountDefault = EntryDefaultRule("test-card")

    @Test fun categoryFillsBlankNameAndRememberedAccountDefersToManualChoice() {
        val rules = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("entry_title_accounts", Context.MODE_PRIVATE)
        val name = "測試餐點"
        val before = rules.getString(name, null)
        var sequence by mutableIntStateOf(0)
        var finishWrite: (() -> Unit)? = null
        try {
            rules.edit().remove(name).commit()
            compose.setContent {
                PocketFinanceTheme {
                    key(sequence) {
                        TransactionEditor(base.copy(transactions = listOf(manual)), null, null, false, false, false,
                            null, { sequence++ }, { _, _ -> error("No automatic save") }, {}, {},
                            onSaveAndContinue = { _, _ -> error("Expected deferred rule change") },
                            onCommitEntry = { tx, favorite, again, afterSave ->
                                assertEquals(name, tx.title)
                                assertEquals("test-cash", tx.fromAccountId)
                                assertFalse(favorite)
                                assertTrue(again)
                                finishWrite = afterSave
                            })
                    }
                }
            }
            fun click(tag: String) {
                // A chip scrolls its LazyRow horizontally. Bring the row into the sheet vertically first.
                val row = when (tag) {
                    "quick-category-test-food" -> "entry-quick-categories"
                    "quick-account-test-cash" -> "entry-quick-accounts"
                    else -> null
                }
                if (row != null) compose.waitForInputLayout(compose.onNodeWithTag(row).performScrollTo())
                compose.tapAfterScroll(compose.onNodeWithTag(tag))
            }
            click("quick-category-test-food")
            compose.onNodeWithTag("entry-title").assertTextContains(name)
            compose.onNodeWithContentDescription("付款帳戶").assertTextContains("玉山信用卡", substring = true)
            click("quick-account-test-cash")
            click("remember-title-account")
            compose.onNodeWithTag("remember-title-account").assertIsSelected()
            compose.runOnIdle { assertNull(rules.getString(name, null)) }
            compose.onNodeWithContentDescription("關閉").performClick()
            compose.onNodeWithText("放棄離開").performClick()
            compose.runOnIdle {
                assertNull(rules.getString(name, null))
                assertNull(finishWrite)
            }
            compose.onNodeWithTag("entry-amount").performTextInput("85")
            compose.waitForInputLayout(compose.onNodeWithTag("entry-amount"))
            click("quick-category-test-food")
            compose.onNodeWithTag("entry-title").assertTextContains(name)
            compose.onNodeWithContentDescription("付款帳戶").assertTextContains("玉山信用卡", substring = true)
            click("quick-account-test-cash")
            compose.onNodeWithContentDescription("付款帳戶").assertTextContains("現金")
            click("remember-title-account")
            compose.onNodeWithTag("remember-title-account").assertIsSelected()
            compose.onNodeWithTag("save-and-continue").performClick()
            compose.runOnIdle {
                // The callback must be inert until the transaction write is confirmed.
                assertNull(rules.getString(name, null))
                requireNotNull(finishWrite).invoke()
                assertEquals("test-cash", rules.getString(name, null))
                sequence++
            }
            click("quick-category-test-food")
            compose.onNodeWithContentDescription("付款帳戶").assertTextContains("現金")
            compose.onNodeWithContentDescription("付款帳戶").performScrollTo().performClick()
            compose.onNodeWithTag("account-option-test-bank").performClick()
            compose.onNodeWithTag("entry-title").performScrollTo().performTextReplacement("另填品名")
            // Let the IME finish resizing this sheet before scrolling to the category row.
            compose.waitForInputLayout(compose.onNodeWithTag("entry-title").performScrollTo())
            click("quick-category-test-food")
            compose.onNodeWithTag("entry-title").assertTextContains("另填品名")
            compose.onNodeWithTag("entry-title").performScrollTo().performTextReplacement(name)
            compose.onNodeWithContentDescription("付款帳戶").assertTextContains("測試銀行")
            compose.runOnIdle { rules.edit().putString(name, "test-archived").commit(); sequence++ }
            click("quick-category-test-food")
            compose.onNodeWithContentDescription("付款帳戶").assertTextContains("請選擇")
        } finally { rules.edit().putString(name, before).commit() }
    }

    @Test fun unpinnedNameCanBeUpdatedAndClearedWithoutWritingAnEntry() {
        val rules = EntryTitleRules(InstrumentationRegistry.getInstrumentation().targetContext)
        val name = "未固定測試名稱"
        rules.rememberAccount(name, "test-card")
        try {
            compose.setContent { PocketFinanceTheme { EntryRuleManager(base.copy(quickNames = emptyList())) {} } }
            compose.onNodeWithText(name).performScrollTo().performClick()
            compose.onNodeWithContentDescription("帶入分類").performScrollTo().performClick()
            compose.onNodeWithText("飲食／測試餐點").performClick()
            compose.onNodeWithText("儲存規則").performScrollTo().performClick()
            compose.waitForIdle()
            assertEquals("test-food", rules.category(name, base.categories))
            assertEquals("test-card", rules.account(name, base.accounts))
            compose.onNodeWithText(name).performScrollTo().performClick()
            compose.onNodeWithText("清除兩項規則").performScrollTo().performClick()
            compose.onNodeWithText("清除").performClick()
            compose.waitForIdle()
            assertFalse(name in rules.titles())
        } finally {
            rules.rememberAccount(name, null)
            rules.rememberCategory(name, null)
        }
    }

    @Test fun onlyReturningToTheSameDraftRestoresPendingTitleRules() {
        val lunch = Favorite("lunch", "測試規則午餐", amountMinor = 12_000L,
            fromAccountId = "test-card", categoryId = "test-food")
        val saved = mutableListOf<Transaction>()
        compose.setContent {
            PocketFinanceTheme {
                TransactionEditor(base.copy(favorites = listOf(lunch)), null, null, false, false, false,
                    null, {}, { tx, _ -> saved += tx }, {}, {},
                    onCommitEntry = { _, _, _, _ -> error("The template inherited another title's rules") })
            }
        }
        fun click(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.onNodeWithTag("entry-title").performScrollTo().performTextInput("測試規則早餐")
        compose.onNodeWithTag("entry-summary-category").performClick()
        compose.onNodeWithTag("picker-minor-test-food").performClick()
        click("remember-title-category")
        click("remember-title-account")
        compose.onNodeWithTag("remember-title-category").assertIsSelected()
        compose.onNodeWithTag("remember-title-account").assertIsSelected()
        click("entry-type-INCOME")
        click("entry-type-EXPENSE")
        compose.onNodeWithTag("remember-title-category").assertIsSelected()
        compose.onNodeWithTag("remember-title-account").assertIsSelected()
        click("entry-type-INCOME")
        compose.onNodeWithTag("entry-apply-favorite").performClick()
        compose.onNodeWithTag("favorite-option-lunch").performClick()
        compose.onNodeWithTag("confirm-apply-favorite").performClick()
        compose.onNodeWithTag("remember-title-category").assertIsNotSelected()
        compose.onNodeWithTag("remember-title-account").assertIsNotSelected()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle {
            val tx = saved.single()
            assertEquals(lunch.title, tx.title)
            assertEquals(lunch.fromAccountId, tx.fromAccountId)
            assertEquals(lunch.categoryId, tx.categoryId)
        }
    }

    @Test fun titleRuleChangesAreIndependentAndNamesAreSortedWithoutDuplicates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val rules = EntryTitleRules(context)
        val names = listOf("synthetic a", "synthetic b", "synthetic c")
        val original = rules.titles()
        check(names.none { it in original })
        try {
            val tx = manual.copy(title = " Synthetic B ")
            val apply = requireNotNull(rules.afterSave(tx, true, true))
            assertEquals(original, rules.titles())
            apply()
            rules.rememberAccount(names[0], "test-bank")
            rules.rememberCategory(names[2], "test-food")
            assertEquals((original + names).sorted(), rules.titles())
            assertEquals("test-cash", rules.account(names[1], base.accounts))
            assertEquals("test-food", rules.category(names[1], base.categories))
            assertNull(rules.afterSave(tx, null, null))
            assertNull(rules.afterSave(tx.copy(type = TransactionType.INCOME), true, true))
            requireNotNull(rules.afterSave(tx, false, null)).invoke()
            assertNull(rules.category(names[1], base.categories))
            assertEquals("test-cash", rules.account(names[1], base.accounts))
            assertEquals((original + names).sorted(), rules.titles())
        } finally {
            names.forEach { rules.rememberCategory(it, null); rules.rememberAccount(it, null) }
        }
    }

    @Test fun missingAccountAndCategoryCanBeCreatedWithoutLosingTheDraft() {
        var snapshot by mutableStateOf(LedgerSnapshot())
        val saved = mutableListOf<Transaction>()
        compose.setContent {
            PocketFinanceTheme {
                TransactionEditor(snapshot, null, null, false, false, false, null,
                    {}, { tx, _ -> saved += tx }, {}, {},
                    onCreateCategory = { snapshot = snapshot.copy(categories = listOf(it)) },
                    onCreateAccount = { snapshot = snapshot.copy(accounts = listOf(it)) })
            }
        }
        compose.onNodeWithTag("entry-amount").performTextInput("80")
        compose.onNodeWithTag("entry-title").performScrollTo().performTextInput("外帶")
        compose.onNodeWithText("昨天").performScrollTo().performClick()
        compose.onNodeWithContentDescription("分類").performScrollTo().performClick()
        compose.onNodeWithText("大分類名稱").performTextInput("飲食")
        compose.onNodeWithText("小分類名稱").performTextInput("午餐")
        compose.onNodeWithText("儲存", substring = false).performClick()
        compose.onNodeWithContentDescription("分類").assertTextContains("飲食 / 午餐")
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().performClick()
        compose.onNodeWithTag("account-name").performTextInput("新帳戶")
        compose.onNodeWithTag("save-account").performClick()
        compose.onNodeWithContentDescription("付款帳戶").assertTextContains("新帳戶")
        compose.runOnIdle { assertTrue(saved.isEmpty()) }
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle {
            assertEquals("外帶", saved.single().title)
            assertEquals(8_000L, saved.single().amountMinor)
            assertEquals(date.minusDays(1).toString(), saved.single().date)
            assertEquals(snapshot.categories.single().id, saved.single().categoryId)
            assertEquals(snapshot.accounts.single().id, saved.single().fromAccountId)
        }
    }

    @Test fun onlyExplicitDefaultsSurviveChangesToAvailablePaymentAccounts() {
        val defaults = FinancePreferences(InstrumentationRegistry.getInstrumentation().targetContext)
        val cashOnly = base.copy(accounts = base.accounts.filter { it.id == "test-cash" })
        preferences.edit().remove("expense_id").commit()
        assertEquals("test-cash", defaults.expense(cashOnly))
        assertEquals("test-card", defaults.expense(base))
        assertFalse(preferences.contains("expense_id"))
        preferences.edit().putString("expense_id", "test-other").commit()
        assertEquals("test-other", defaults.expense(base))
        assertEquals("test-cash", defaults.expense(cashOnly))
        assertEquals("test-other", defaults.expense(base))
    }

    @Test fun nameSearchPreviewsTheActualManualOverrideAndNeverAppliesAnUnselectedRule() {
        val name = "測試品項12"
        val rules = EntryTitleRules(InstrumentationRegistry.getInstrumentation().targetContext)
        val saved = mutableListOf<Transaction>()
        rules.rememberAccount(name, "test-card")
        rules.rememberCategory(name, "test-food")
        try {
            compose.setContent { PocketFinanceTheme {
                TransactionEditor(base, null, null, false, false, false, null, {},
                    { tx, _ -> saved += tx }, {}, {})
            } }
            compose.onNodeWithTag("entry-amount").performTextReplacement("85")
            compose.onNodeWithTag("entry-summary-account").performClick()
            compose.onNodeWithTag("account-option-test-bank").performClick()
            compose.onNodeWithTag("entry-all-names").performScrollTo().performClick()
            compose.onNodeWithTag("entry-name-search").performTextReplacement("項12")
            compose.onNodeWithTag("entry-name-測試品項1").assertDoesNotExist()
            compose.onNodeWithTag("entry-name-$name").assertTextContains("保留 測試銀行", substring = true)
                .assertTextContains("測試餐點", substring = true).performClick()
            compose.onNodeWithTag("entry-amount").assertTextContains("85")
            compose.onNodeWithTag("entry-summary-account").assertTextContains("測試銀行")
            compose.onNodeWithTag("entry-summary-category").assertTextContains("測試餐點")
            assertTrue(saved.isEmpty())
            compose.onNodeWithTag("save-transaction").performClick()
            compose.runOnIdle {
                assertEquals("test-bank", saved.single().fromAccountId)
                assertEquals("test-card", rules.account(name, base.accounts))
            }
        } finally {
            rules.rememberCategory(name, null)
            rules.rememberAccount(name, null)
        }
    }

    @Test fun typeRoundTripRestoresForeignAccountPriceDateAndConfirmation() {
        val month = YearMonth.from(date).plusMonths(1).toString()
        val charge = ForeignCardCharge("JPY", 100_000, 200, "0.23", date.toString(), true, month)
        val original = manual.copy(fromAccountId = "test-other", foreignCard = charge)
        val saved = mutableListOf<Transaction>()
        compose.setContent { PocketFinanceTheme {
            TransactionEditor(base.copy(transactions = listOf(original)), original, null, false,
                false, false, null, {}, { tx, _ -> saved += tx }, {}, {})
        } }
        fun choose(type: String) = compose.onNodeWithTag("entry-type-$type").performScrollTo().performClick()
        choose("INCOME")
        compose.onNodeWithTag("foreign-draft-retained").assertExists()
        compose.onNodeWithTag("entry-amount").assertTextContains("").performTextReplacement("75")
        choose("EXPENSE")
        compose.onNodeWithTag("entry-amount").assertTextContains("120")
        compose.onNodeWithTag("foreign-card-more").assertExists()
        choose("INCOME")
        compose.onNodeWithTag("entry-amount").assertTextContains("75")
        choose("EXPENSE")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle {
            val tx = saved.single()
            assertEquals(original.id, tx.id)
            assertEquals(charge, tx.foreignCard)
            assertEquals("test-other", tx.fromAccountId)
            assertEquals("test-food", tx.categoryId)
            assertEquals(12_000L, tx.amountMinor)
        }
    }

    @Test fun allNamesAndPinnedPickersEditOneDraftAndNeverAutoSave() {
        val saved = mutableListOf<Transaction>()
        compose.setContent {
            PocketFinanceTheme {
                TransactionEditor(base, null, null, false, false, false, null, {},
                    { tx, _ -> saved += tx }, {}, {})
            }
        }
        compose.onNodeWithTag("entry-amount").performTextInput("85")
        compose.onNodeWithTag("entry-all-names").performScrollTo().performClick()
        compose.onNodeWithTag("entry-name-options").performScrollToNode(hasTestTag("entry-name-測試品項20"))
        compose.onNodeWithTag("entry-name-測試品項20").performClick()
        compose.onNodeWithTag("entry-summary-account").assertIsDisplayed().performClick()
        compose.onNodeWithTag("account-option-test-bank").performClick()
        compose.onNodeWithTag("entry-summary-category").assertIsDisplayed().performClick()
        compose.onNodeWithTag("picker-minor-test-food").performClick()
        compose.onNodeWithTag("entry-summary-account").assertTextContains("測試銀行")
        compose.onNodeWithTag("entry-summary-category").assertTextContains("測試餐點")
        compose.captureValidation("entry-amount-first")
        compose.runOnIdle { assertTrue(saved.isEmpty()) }
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle {
            val transaction = saved.single()
            assertEquals("測試品項20", transaction.title)
            assertEquals(8_500L, transaction.amountMinor)
            assertEquals("test-bank", transaction.fromAccountId)
            assertEquals("test-food", transaction.categoryId)
        }
    }

    @Test fun horizontalShortcutsAndDuplicateWarningKeepContinueIntent() {
        val cash = base.copy(transactions = listOf(manual, manual.copy(id = "old", fromAccountId = "test-archived")))
        val again = mutableListOf<Transaction>()
        compose.setContent {
            PocketFinanceTheme {
                TransactionEditor(cash, null, null, false, false, false, null, {},
                    { _, _ -> error("Unexpected regular save") }, {}, {}, onSaveAndContinue = { tx, _ -> again += tx })
            }
        }
        compose.onNodeWithTag("entry-amount").performTextInput("120")
        compose.onNodeWithTag("entry-quick-names").performScrollTo().performScrollToIndex(19)
        compose.onNodeWithContentDescription("填入常用名稱 測試品項20").performScrollTo().performClick()
        compose.onNodeWithTag("quick-category-test-food").performScrollTo().performClick()
        compose.onNodeWithTag("quick-account-test-archived").assertDoesNotExist()
        compose.onNodeWithTag("quick-account-test-cash").performScrollTo().performClick()
        compose.onNodeWithTag("save-and-continue").assertIsDisplayed().performClick()
        compose.onNodeWithTag("duplicate-cancel").performClick()
        assertTrue(again.isEmpty())
        compose.onNodeWithTag("save-and-continue").performClick()
        compose.onNodeWithTag("duplicate-save-anyway").performClick()
        compose.runOnIdle {
            assertEquals(manual.amountMinor, again.single().amountMinor)
            assertEquals(manual.fromAccountId, again.single().fromAccountId)
            assertEquals(manual.categoryId, again.single().categoryId)
            assertNotEquals(manual.id, again.single().id)
        }
    }

    @Test fun originalAmountCorrectionPreservesSecondCardMonthAndFeeButRequiresReconfirmation() {
        val prefs = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("reference_fx", Context.MODE_PRIVATE)
        val key = "JPY:$date"
        val previous = prefs.getString(key, null)
        val month = YearMonth.from(date).plusMonths(1).toString()
        val fx = ForeignCardCharge("JPY", 100_000, 200, "0.23", date.toString(), true, month)
        val original = manual.copy(fromAccountId = "test-other", foreignCard = fx)
        val saved = mutableListOf<Transaction>()
        try {
            assertTrue(prefs.edit().putString(key, "0.20").commit())
            compose.setContent {
                PocketFinanceTheme {
                    TransactionEditor(base.copy(transactions = listOf(original)), original, null, false, false,
                        false, null, {}, { tx, _ -> saved += tx }, {}, {}, onSaveAndContinue = { _, _ -> error("Editing") })
                }
            }
            compose.onNodeWithTag("save-and-continue").assertDoesNotExist()
            compose.onNodeWithTag("foreign-card-more").performScrollTo().performClick()
            compose.onNodeWithTag("foreign-edit-original").performScrollTo().performClick()
            compose.onNodeWithTag("foreign-original-input").performTextReplacement("2000")
            compose.onNodeWithText("估算台幣").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasTestTag("entry-amount") and hasText("408")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("save-transaction").performClick()
            compose.runOnIdle {
                val result = saved.single()
                assertEquals(original.id, result.id)
                assertEquals("test-other", result.fromAccountId)
                assertEquals(40_800L, result.amountMinor)
                val repriced = requireNotNull(result.foreignCard)
                assertEquals(month, repriced.statementMonth)
                assertEquals(200, repriced.feeBps)
                assertFalse(repriced.confirmed)
            }
        } finally {
            prefs.edit().putString(key, previous).commit()
        }
    }

    @Test fun unsavedStatementPeriodControlsBothEstimateAndForeignRows() {
        val bill = CardStatements.template(requireNotNull(base.planning.cardSetup), YearMonth.from(date))
        val purchase = manual.copy(date = bill.startDate, fromAccountId = bill.cardId,
            foreignCard = ForeignCardCharge("USD", 400))
        val snapshot = base.copy(transactions = listOf(purchase), planning = base.planning.copy(cardBills = listOf(bill)))
        compose.setContent {
            PocketFinanceTheme {
                CardStatementSheet(snapshot, bill.cardId, false, null, {}, {}, { _, _ -> }, { _, _ -> }) { draft ->
                    ForeignStatementItems(snapshot, draft) {}
                }
            }
        }
        compose.onNodeWithText("帳本估算 NT$ 120").assertExists()
        compose.onNodeWithTag("foreign-bill-lines").performScrollTo().performClick()
        compose.onNodeWithTag("foreign-bill-manual").assertExists()
        compose.onNodeWithTag("bill-dates").performScrollTo().performClick()
        compose.onNodeWithTag("bill-start").performScrollTo().performTextReplacement("2026-")
        compose.onNodeWithTag("foreign-bill-lines").assertDoesNotExist()
        compose.onNodeWithTag("bill-start").performTextReplacement(LocalDate.parse(bill.startDate).plusDays(1).toString())
        compose.onNodeWithText("帳本估算 NT$ 0").assertExists()
        compose.onNodeWithText("外幣交易 · 本期 0 筆").assertExists()
        compose.onNodeWithTag("foreign-bill-manual").assertDoesNotExist()
    }

    @Test fun nearbyPaymentShowsDifferencesCanWaitAndCanBeUnlinkedWithoutChangingMoney() {
        val due = date.minusDays(1).toString()
        val rule = RecurringRule("rent", "合成租金", manual.type, 10_000L, "test-cash", "test-food",
            due, RecurrenceFrequency.MONTHLY)
        val fixture = base.copy(transactions = listOf(manual), planning = PlanningData(rules = listOf(rule)))
        var current by mutableStateOf(fixture)
        var receipt by mutableStateOf("")
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides false) {
                    RecurringPanel(current, false, null, {}, { _, _, _, _ -> }, { _, _ -> }, {}, true, { _, _ -> }, {},
                        onLink = { item, match -> current = Planning.link(current, item, match, date) },
                        onUnlink = { current = Planning.unlink(current, it) }, onReceipt = { receipt = it })
                }
            }
        }
        fun tap(tag: String) {
            compose.onNodeWithTag("recurring-list").performScrollToNode(hasTestTag(tag))
            compose.onNodeWithTag(tag).performScrollTo().performClick()
        }
        tap("link-rent-$due")
        compose.onNodeWithTag("difference-manual", useUnmergedTree = true).assertTextEquals("晚 1 天 · 多 20 元")
        compose.onNodeWithTag("match-manual").performClick()
        compose.onNodeWithTag("link-later").performClick()
        compose.runOnIdle { assertEquals(fixture, current) }
        tap("link-rent-$due")
        compose.onNodeWithTag("submit-link").assertIsNotEnabled()
        compose.onNodeWithTag("match-manual").performClick()
        compose.onNodeWithTag("submit-link").performClick()
        compose.onNodeWithTag("submit-link").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("已連結既有交易，餘額不變", receipt)
            assertEquals(fixture.transactions, current.transactions)
            assertTrue(Planning.pending(current, date).isEmpty())
        }
        tap("toggle-recurring-history")
        tap("unlink-rent-$due")
        compose.onNodeWithTag("submit-unlink").performClick()
        compose.onNodeWithTag("submit-unlink").assertDoesNotExist()
        compose.runOnIdle { assertEquals(fixture, current) }
    }

    @Test fun aRefundedExactMatchDoesNotHideNearbyPayments() {
        val rule = RecurringRule("rule", manual.title, manual.type, manual.amountMinor, "test-cash", "test-food",
            date.toString(), RecurrenceFrequency.MONTHLY)
        val original = base.copy(transactions = listOf(manual), planning = PlanningData(rules = listOf(rule)))
        val refund = Refunds.draft(original, manual, date)
        val smaller = manual.copy(id = "under", amountMinor = manual.amountMinor - 10)
        val larger = manual.copy(id = "over", amountMinor = manual.amountMinor + 10)
        val fixture = original.copy(transactions = listOf(manual, refund, smaller, larger))
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides false) {
                    RecurringPanel(fixture, false, null, {}, { _, _, _, _ -> error("must not book") },
                        { _, _ -> }, {}, true, { _, _ -> }, {}, onLink = { _, _ -> })
                }
            }
        }
        compose.onNodeWithTag("recurring-list").performScrollToNode(hasTestTag("confirm-rule-$date"))
        compose.onNodeWithTag("confirm-rule-$date").performClick()
        compose.onNodeWithTag("submit-recurring").performClick()
        compose.onNodeWithTag("recurring-duplicate-link").performClick()
        compose.onNodeWithTag("match-${manual.id}").assertDoesNotExist()
        compose.onNodeWithTag("difference-under", useUnmergedTree = true).assertTextEquals("同一天 · 少不到 1 元")
        compose.onNodeWithTag("difference-over", useUnmergedTree = true).assertTextEquals("同一天 · 多不到 1 元")
        compose.onNodeWithTag("submit-link").assertIsNotEnabled()
    }

    @Test fun matchingManualPaymentCanBeReviewedThenLinkedWithoutChangingBalance() {
        recurringReview(link = true)
    }

    @Test fun matchingManualPaymentCanBeExplicitlyBookedAsSeparateExpense() {
        recurringReview(link = false)
    }

    private fun recurringReview(link: Boolean) {
        val rule = RecurringRule("rule", manual.title, manual.type, 10_000L, "test-cash", "test-food",
            date.toString(), RecurrenceFrequency.MONTHLY)
        val fixture = base.copy(transactions = listOf(manual), planning = PlanningData(rules = listOf(rule)))
        var current by mutableStateOf(fixture)
        compose.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides true) {
                    RecurringPanel(current, false, null, {},
                        { id, due, amount, day -> current = Planning.confirm(current, id, due, amount, day, date) },
                        { id, due -> current = Planning.skip(current, id, due, date) }, {}, true, { _, _ -> }, {},
                        onLink = { item, match -> current = Planning.link(current, item, match, date) })
                }
            }
        }
        compose.onNodeWithTag("recurring-list").performScrollToNode(hasTestTag("confirm-rule-$date"))
        compose.onNodeWithTag("confirm-rule-$date").performClick()
        compose.onNodeWithTag("recurring-amount").performTextReplacement("120")
        compose.onNodeWithTag("submit-recurring").performClick()
        compose.onNodeWithTag("recurring-duplicate-preview").performClick()
        compose.onNodeWithTag("transaction-preview").assert(hasAnyDescendant(hasText("NT$ ••••")))
        compose.onNodeWithTag("preview-back").performClick()
        compose.runOnIdle { assertEquals(fixture, current) }
        compose.onNodeWithTag(if (link) "recurring-duplicate-link" else "recurring-duplicate-continue").performClick()
        if (link) {
            compose.onNodeWithTag("submit-link").assertIsNotEnabled()
            compose.onNodeWithTag("match-${manual.id}").performScrollTo()
                .assert(hasText("NT$ ••••")).performClick()
            compose.onNodeWithTag("submit-link").performClick()
        }
        compose.onNodeWithTag("submit-recurring").assertDoesNotExist()
        compose.runOnIdle {
            if (link) {
                assertEquals(OccurrenceStatus.LINKED, current.planning.occurrences.single().status)
                assertEquals(manual.id, current.planning.occurrences.single().transactionId)
                assertEquals(fixture.transactions, current.transactions)
                assertEquals(Ledger.balances(fixture), Ledger.balances(current))
            } else {
                assertEquals(OccurrenceStatus.CONFIRMED, current.planning.occurrences.single().status)
                assertEquals(2, current.transactions.size)
                assertTrue(current.transactions.all { it.amountMinor == manual.amountMinor })
            }
        }
    }
}
