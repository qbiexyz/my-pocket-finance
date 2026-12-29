package com.qbiexyz.mypocketfinance.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.backup.BackupManager
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.YearMonth

/** Synthetic in-memory drafts only. No credentials, repository mutations or network. */
@RunWith(AndroidJUnit4::class)
class FavoritesAndMonthTest {
    @get:Rule val compose = createComposeRule()
    private val restoration = StateRestorationTester(compose)
    private val saved = mutableListOf<Transaction>()
    private val meal = Favorite("meal", "範本餐點", amountMinor = 12_000, fromAccountId = "cash", categoryId = "meal", note = "範本備註")
    private val archived = Favorite("old", "已封存來源範本", amountMinor = 5_000, fromAccountId = "old-bank", categoryId = "old-category")
    private val transfer = Favorite("transfer", "範本轉帳", type = TransactionType.TRANSFER, fromAccountId = "bank", toAccountId = "cash")
    private val fixture = LedgerSnapshot(
        accounts = listOf(Account("card", "玉山信用卡", AccountKind.CREDIT), Account("cash", "現金", AccountKind.CASH),
            Account("bank", "玉山銀行", AccountKind.BANK), Account("old-bank", "封存帳戶", AccountKind.BANK, archived = true)),
        categories = listOf(Category("meal", "飲食", "餐點"), Category("drink", "飲食", "飲料"), Category("old-category", "舊分類", "封存項目", archived = true)),
        favorites = listOf(meal, archived, transfer) + (4..10).map {
            Favorite("extra-$it", "範本 $it", fromAccountId = "cash", categoryId = "meal")
        }
    )

    @Before fun isolatedPackageOnly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        assertFalse(BackupManager(context).connected())
    }

    @Test fun allFavoritesAreAvailableAndAnEmptyAmountRequiresEntryBeforeSaving() {
        render()
        choose("extra-10")
        compose.onNodeWithTag("confirm-apply-favorite").assertDoesNotExist()
        compose.onNodeWithTag("entry-title").assertTextContains("範本 10")
        assertTrue(saved.isEmpty())
        compose.onNodeWithTag("save-transaction").performClick()
        compose.onNodeWithTag("transaction-form-error").assertExists()
        assertTrue(saved.isEmpty())
        compose.onNodeWithTag("entry-amount").performScrollTo().performTextInput("41.25")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle {
            assertEquals(4_125L, saved.single().amountMinor)
            assertEquals("cash", saved.single().fromAccountId)
            assertEquals("meal", saved.single().categoryId)
        }
    }

    @Test fun anotherFavoriteDoesNotInheritAnAmountFromThePreviousTemplate() {
        render()
        choose("meal")
        choose("extra-7")
        compose.onNodeWithTag("confirm-apply-favorite").performClick()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.onNodeWithTag("transaction-form-error").assertExists()
        assertTrue(saved.isEmpty())
    }

    @Test fun amountFirstAcceptsAFavoriteWithoutReplacingTheEnteredAmount() {
        render()
        compose.onNodeWithTag("entry-amount").performTextInput("76.25")
        choose("meal")
        compose.onNodeWithTag("confirm-apply-favorite").assertDoesNotExist()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle {
            assertEquals(7_625L, saved.single().amountMinor)
            assertEquals(meal.title, saved.single().title)
            assertEquals(meal.categoryId, saved.single().categoryId)
        }
    }

    @Test fun previewAndConfirmationUseTheActualAmountAndManualChoicesAfterRestoration() {
        render()
        compose.onNodeWithTag("entry-amount").performTextInput("85")
        compose.waitForInputLayout(compose.onNodeWithTag("entry-summary-account")).performClick()
        compose.onNodeWithTag("account-option-bank").performClick()
        compose.onNodeWithTag("entry-summary-category").performClick()
        compose.onNodeWithTag("picker-minor-drink").performClick()
        compose.onNodeWithTag("entry-apply-favorite").performClick()
        compose.onNodeWithTag("favorite-search").performTextReplacement("餐點")
        compose.onNodeWithTag("favorite-search").performImeAction()
        compose.onNodeWithTag("favorite-option-transfer").assertDoesNotExist()
        val summary = "支出 · 沿用 85 元 · 保留 飲食 · 飲料 · 保留 玉山銀行"
        compose.waitForInputLayout(compose.onNodeWithTag("favorite-option-meal"))
            .assertTextContains(summary).performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("favorite-preview").assertTextEquals(summary)
        compose.onNodeWithTag("confirm-apply-favorite").performClick()
        compose.onNodeWithTag("entry-summary-account").assertTextContains("玉山銀行")
        compose.onNodeWithTag("entry-summary-category").assertTextContains("飲料")
        compose.runOnIdle { assertTrue(saved.isEmpty()) }
        compose.onNodeWithTag("save-transaction").assertIsDisplayed().performClick()
        compose.runOnIdle {
            val tx = saved.single()
            assertEquals(meal.title, tx.title)
            assertEquals("bank", tx.fromAccountId)
            assertEquals("drink", tx.categoryId)
            assertEquals(8_500L, tx.amountMinor)
        }
    }

    @Test fun privacyHidesBothEnteredAndPresetAmountsInThePicker() {
        render(hidden = true)
        compose.onNodeWithTag("entry-apply-favorite").performClick()
        compose.onNodeWithTag("favorite-option-meal").assertTextContains("支出 · •••• 元 · 飲食 · 餐點 · 現金")
        compose.onNodeWithTag("cancel-favorite-picker").performClick()
        compose.onNodeWithTag("entry-amount").performTextInput("85")
        compose.onNodeWithTag("entry-apply-favorite").performClick()
        compose.onNodeWithTag("favorite-option-meal").assertTextContains("支出 · 沿用 •••• 元 · 飲食 · 餐點 · 現金")
            .performClick()
        compose.onNodeWithTag("entry-amount").assertTextContains("85")
        compose.runOnIdle { assertTrue(saved.isEmpty()) }
    }

    @Test fun historyTemplateGetsAFreshIdAndKeepsTheAmountOnlyWhenRequested() {
        val history = Transaction("receipt", "2026-09-09", TransactionType.EXPENSE, "早餐", 8_500,
            fromAccountId = "cash", categoryId = "meal", note = "例行")
        val templates = mutableListOf<Favorite>()
        restoration.setContent {
            PocketFinanceTheme {
                TransactionEditor(fixture, null, null, true, false, false, null, {},
                    { _, _ -> error("Creating a favorite must not post a transaction") },
                    { templates += it }, {}, seed = history)
            }
        }
        compose.onNodeWithTag("entry-date").assertDoesNotExist()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle {
            val template = templates.single()
            assertNotEquals(history.id, template.id)
            assertNull(template.amountMinor)
            assertEquals(history.title, template.title)
            assertEquals(history.fromAccountId, template.fromAccountId)
            assertEquals(history.categoryId, template.categoryId)
            assertEquals(history.note, template.note)
        }
        compose.onNodeWithTag("template-original-amount").performScrollTo().performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle { assertEquals(templates.first().copy(amountMinor = 8_500L), templates.last()) }
    }

    @Test fun dragMovesAFavoriteAcrossSeveralRowsInOneWrite() {
        val moves = mutableListOf<Pair<String, Int>>()
        compose.setContent {
            PocketFinanceTheme {
                FavoriteManager(fixture.favorites.take(3), false, {}, {}, {}, {}) { id, delta -> moves += id to delta }
            }
        }
        compose.onNodeWithTag("favorite-sort").performClick()
        val handle = compose.onNodeWithTag("favorite-drag-meal")
        val from = handle.fetchSemanticsNode().boundsInRoot.center
        val to = compose.onNodeWithTag("favorite-drag-transfer").fetchSemanticsNode().boundsInRoot.center
        handle.performTouchInput { swipe(center, center + (to - from), durationMillis = 400) }
        compose.runOnIdle { assertEquals(listOf("meal" to 2), moves) }
    }

    @Test fun overwriteCancellationKeepsDraftAndConfirmedApplicationPreservesDateAndAmount() {
        render()
        compose.onNodeWithTag("entry-amount").performTextInput("88")
        compose.onNodeWithTag("entry-title").performTextInput("原本的草稿")
        compose.onNodeWithText("昨天", substring = false).performScrollTo().performClick()
        choose("meal")
        compose.onNodeWithTag("cancel-apply-favorite").performClick()
        compose.onNodeWithTag("entry-amount").performScrollTo().assertTextContains("88")
        compose.onNodeWithTag("entry-title").assertTextContains("原本的草稿")
        assertTrue(saved.isEmpty())
        choose("meal")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("confirm-apply-favorite").performClick()
        compose.onNodeWithTag("entry-title").performScrollTo().assertTextContains(meal.title)
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle {
            val tx = saved.single()
            assertEquals(today().minusDays(1).toString(), tx.date)
            assertEquals(8_800L, tx.amountMinor)
            assertEquals(meal.note, tx.note)
            assertEquals(meal.fromAccountId, tx.fromAccountId)
        }
    }

    @Test fun archivedTemplateReferencesStayEmptyAndCannotSilentlyChargeDefaultCard() {
        render()
        choose("old")
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().assertTextContains("請選擇")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.onNodeWithTag("transaction-form-error").assertTextContains("請選擇分類", substring = true)
        compose.onNodeWithContentDescription("分類").performScrollTo().performClick()
        compose.onNodeWithTag("picker-major-飲食").performClick()
        compose.onNodeWithTag("picker-minor-meal").performClick()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.onNodeWithTag("transaction-form-error").assertTextContains("請選擇付款帳戶", substring = true)
        assertTrue(saved.isEmpty())
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().performClick()
        compose.onNodeWithTag("account-option-cash").performClick()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle { assertEquals("cash", saved.single().fromAccountId) }
    }

    @Test fun templateOpenedFromOverviewAlsoDoesNotReplaceUnavailableAccount() {
        render(favorite = archived)
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().assertTextContains("請選擇")
        compose.onNodeWithContentDescription("分類").performScrollTo().assertTextContains("選擇大小分類")
        assertTrue(saved.isEmpty())
    }

    private fun splitCopy() = Transaction("draft", "2026-09-09", TransactionType.EXPENSE, "拆分草稿", 20_000, "card",
        splits = listOf(TransactionSplit("one", "meal", 12_000), TransactionSplit("two", "drink", 8_000)))

    @Test fun splitCopyCannotBeSavedAsAFavorite() {
        render(seed = splitCopy())
        compose.onNodeWithTag("entry-more").performClick()
        compose.onNodeWithTag("entry-save-favorite").assertIsNotEnabled()
    }

    @Test fun applyingToSplitCopyConfirmsAndDropsOnlyTheDraftParts() {
        val draft = splitCopy()
        render(seed = draft)
        compose.onNodeWithTag("entry-apply-favorite").performClick()
        compose.onNodeWithTag("favorite-option-transfer").performClick()
        compose.onNodeWithText("將以「範本轉帳」取代目前內容與拆分項目，保留已選日期。").assertExists()
        compose.onNodeWithTag("confirm-apply-favorite").performClick()
        compose.onNodeWithTag("entry-amount").performScrollTo().performTextInput("20")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle {
            val tx = saved.single()
            assertEquals(TransactionType.TRANSFER, tx.type)
            assertEquals("2026-09-09", tx.date)
            assertEquals("bank", tx.fromAccountId)
            assertEquals("cash", tx.toAccountId)
            assertEquals(2_000L, tx.amountMinor)
            assertTrue(tx.splits.isEmpty())
            assertNull(tx.categoryId)
            assertEquals(2, draft.splits.size)
        }
    }

    @Test fun monthPanelDistinguishesSelectedMonthFromCurrentMonthAndYear() {
        val current = YearMonth.from(today())
        val selected = if (current.monthValue == 1) current.plusMonths(1) else current.minusMonths(1)
        var result: YearMonth? = null
        compose.setContent { PocketFinanceTheme { MonthPickerDialog(selected, {}, { result = it }) } }
        compose.onNodeWithTag("month-option-${selected.monthValue}").assertIsSelected()
        compose.onNodeWithTag("month-option-${current.monthValue}").assertIsNotSelected()
        compose.captureValidation("month-selection")
        compose.onNodeWithTag("month-current-indicator", useUnmergedTree = true).assertTextContains("本月")
        compose.onNodeWithContentDescription("已選月份", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("month-year").performTextReplacement((current.year + 1).toString())
        compose.onNodeWithTag("month-option-${selected.monthValue}").assertIsNotSelected()
        compose.onNodeWithTag("month-current-indicator", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("month-option-3").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(YearMonth.of(current.year + 1, 3), result) }
    }

    private fun choose(id: String) {
        compose.onNodeWithTag("entry-apply-favorite").performClick()
        compose.onNodeWithTag("favorite-options").performScrollToNode(hasTestTag("favorite-option-$id"))
        compose.onNodeWithTag("favorite-option-$id").performClick()
    }

    private fun render(favorite: Favorite? = null, seed: Transaction? = null, hidden: Boolean = false) {
        restoration.setContent {
            PocketFinanceTheme {
                CompositionLocalProvider(LocalAmountsHidden provides hidden) {
                    Surface {
                        TransactionEditor(fixture, null, favorite, false, false, false, null, {},
                            { tx, _ -> saved += tx }, {}, {}, seed = seed)
                    }
                }
            }
        }
    }
}
