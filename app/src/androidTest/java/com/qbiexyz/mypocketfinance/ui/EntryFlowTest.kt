package com.qbiexyz.mypocketfinance.ui

import android.graphics.Bitmap
import android.os.Build
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.backup.BackupManager
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** Controlled synthetic editor: no database writes, credentials, or network requests. */
@RunWith(AndroidJUnit4::class)
class EntryFlowTest {
    @get:Rule val defaults = EntryDefaultRule()
    @get:Rule val compose = createComposeRule()
    private val restoration = StateRestorationTester(compose)
    private val today get() = LocalDate.now(ZoneId.of("Asia/Taipei"))
    private var visible by mutableStateOf(true)
    private var busy by mutableStateOf(false)
    private var feedback by mutableStateOf<String?>(null)
    private var closeCount = 0
    private val saved = mutableListOf<Transaction>()
    private val savedFavorites = mutableListOf<Favorite>()
    private val savedAsFavorite = mutableListOf<Boolean>()
    private val fixture = LedgerSnapshot(
        accounts = listOf(
            Account("card", "玉山信用卡", AccountKind.CREDIT),
            Account("cash", "現金", AccountKind.CASH, 100_000),
            Account("bank", "玉山銀行", AccountKind.BANK, 100_000)
        ),
        categories = listOf(
            Category("meal", "飲食", "餐飲"), Category("drink", "飲食", "飲料"),
            Category("ride", "交通", "車資"), Category("archived", "舊分類", "停用項目", archived = true)
        )
    )

    @Before fun isolatedDebugOnly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        assertFalse(BackupManager(context).connected())
    }

    @Test fun defaultAccountAndDateDoNotMakeANewEntryDirty() {
        render()
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().assertTextContains("玉山信用卡", substring = true)
        compose.onNodeWithTag("entry-date").performScrollTo().assert(hasAnyDescendant(hasText(today.toString(), substring = true)))
        screenshot("entry-date")
        close()
        compose.onNodeWithText("尚未儲存", substring = false).assertDoesNotExist()
        assertEquals(1, closeCount)
        assertTrue(saved.isEmpty())
    }

    @Test fun cancellingCloseKeepsDraftAndRevertingChangesClosesDirectly() {
        render()
        field("金額").performTextInput("88")
        close()
        compose.onNodeWithText("尚未儲存", substring = false).assertIsDisplayed()
        compose.onNodeWithText("繼續編輯", substring = false).performClick()
        field("金額").assertTextContains("88")
        assertEquals(0, closeCount)
        field("金額").performTextClearance()
        close()
        compose.onNodeWithText("尚未儲存", substring = false).assertDoesNotExist()
        assertEquals(1, closeCount)
        assertTrue(saved.isEmpty())
    }

    @Test fun restoredDraftStillWarnsAndDiscardDoesNotSave() {
        render()
        field("金額").performTextInput("75")
        field("項目名稱").performTextInput("尚未入帳的測試")
        chooseCategory("飲食", "drink")
        restoration.emulateSavedInstanceStateRestore()
        field("金額").performScrollTo().assertTextContains("75")
        field("項目名稱").assertTextContains("尚未入帳的測試")
        compose.onNodeWithContentDescription("分類").performScrollTo().assertTextContains("飲料", substring = true)
        close()
        compose.onNodeWithText("尚未儲存", substring = false).assertIsDisplayed()
        compose.onNodeWithText("放棄離開", substring = false).performClick()
        assertEquals(1, closeCount)
        assertTrue(saved.isEmpty())
    }

    @Test fun systemBackUsesTheSameDirtyConfirmation() {
        render()
        // Date selection changes data without focusing a text field or opening the IME.
        compose.onNodeWithText("昨天", substring = false).performScrollTo().performClick()
        awaitNativeBackReady()
        screenshot("entry-back-before")
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        try {
            compose.waitUntil(10_000) {
                runCatching { compose.onNodeWithText("尚未儲存", substring = false).assertIsDisplayed() }.isSuccess
            }
        } catch (failure: Throwable) {
            screenshot("entry-back-failure")
            throw failure
        }
        compose.onNodeWithText("尚未儲存", substring = false).assertIsDisplayed()
        screenshot("entry-unsaved-back")
        compose.onNodeWithText("繼續編輯", substring = false).performClick()
        compose.onNodeWithTag("entry-date").performScrollTo().assert(hasAnyDescendant(hasText(today.minusDays(1).toString(), substring = true)))
        assertEquals(0, closeCount)
    }

    @Test fun editingKeepsOldDateAndArchivedCategoryAndCancellingPickerDoesNotChangeEither() {
        val original = expense(date = "2025-11-09", categoryId = "archived")
        render(original)
        compose.onNodeWithContentDescription("分類").performScrollTo().assertTextContains("停用項目", substring = true).performClick()
        compose.onNodeWithTag("picker-minor-archived").assertExists()
        compose.onNodeWithTag("picker-major-交通").performScrollTo().performClick()
        awaitNativeBackReady()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(10_000) { compose.onAllNodesWithText("選擇分類", substring = false).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription("分類").assertTextContains("停用項目", substring = true)
        compose.onNodeWithTag("entry-date").performScrollTo().assert(hasAnyDescendant(hasText("2025-11-09", substring = true)))
        compose.onNodeWithContentDescription("選擇日期").performClick()
        compose.onNodeWithText("取消", substring = false).performClick()
        compose.onNodeWithTag("save-transaction").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, saved.size)
            val actual = saved.single()
            assertEquals(original.id, actual.id)
            assertEquals(original.createdAt, actual.createdAt)
            assertEquals(original.date, actual.date)
            assertEquals(original.categoryId, actual.categoryId)
            assertEquals(original.amountMinor, actual.amountMinor)
        }
        // Only the caller's confirmed write may close the editor.
        compose.onNodeWithTag("save-transaction").assertIsDisplayed()
        assertEquals(0, closeCount)
    }

    @Test fun compactDateShortcutsSaveTheSelectedDayAndHaveNoEditableDateField() {
        render(expense(date = "2025-11-09"))
        field("日期").assertDoesNotExist()
        compose.onNodeWithText("昨天", substring = false).performScrollTo().performClick()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle { assertEquals(today.minusDays(1).toString(), saved.last().date) }
        compose.onNodeWithText("今天", substring = false).performScrollTo().performClick()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle { assertEquals(today.toString(), saved.last().date) }
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test fun saveStaysVisibleAboveKeyboardAndFailedPersistenceRetainsInputs() {
        render(expense())
        field("金額").performScrollTo().performClick().performTextReplacement("125.50")
        awaitKeyboard(true)
        field("金額").assertIsFocused()
        screenshot("entry-keyboard")
        compose.onNodeWithTag("save-transaction").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(12_550L, saved.single().amountMinor)
            feedback = "測試儲存失敗，請重試。"
        }
        compose.onNodeWithText("測試儲存失敗，請重試。", substring = false).assertIsDisplayed()
        field("金額").performScrollTo().assertTextContains("125.50")
        field("項目名稱").assertTextContains("測試餐飲")
        compose.onNodeWithTag("save-transaction").assertIsDisplayed().assertIsEnabled()
        assertEquals(0, closeCount)
        close()
        compose.onNodeWithText("尚未儲存", substring = false).assertIsDisplayed()
    }

    @Test fun busyEditorCannotBeDismissedAndReenabledEditorStillWarns() {
        render(expense())
        field("項目名稱").performTextReplacement("尚未完成儲存")
        compose.runOnIdle { busy = true }
        compose.onNodeWithTag("save-transaction").assertIsNotEnabled()
        close()
        assertEquals(0, closeCount)
        compose.onNodeWithText("尚未儲存", substring = false).assertDoesNotExist()
        compose.runOnIdle { busy = false }
        close()
        compose.onNodeWithText("尚未儲存", substring = false).assertIsDisplayed()
    }

    @Test fun validationKeepsSaveVisibleAndBringsTheFirstInvalidFieldIntoView() {
        render()
        compose.onNodeWithTag("entry-date").performScrollTo()
        compose.onNodeWithTag("save-transaction").assertIsDisplayed().performClick()
        compose.onNodeWithTag("transaction-form-error").assertIsDisplayed()
        field("金額").assertIsDisplayed()
        assertTrue(saved.isEmpty())
        field("金額").performTextInput("100")
        compose.onNodeWithTag("save-transaction").performClick()
        field("項目名稱").assertIsDisplayed()
        assertTrue(saved.isEmpty())
    }

    @Test fun allTransactionTypesKeepAccountAndNoteBeforeCompactDate() {
        render()
        before(field("金額"), field("項目名稱"))
        before(compose.onNodeWithContentDescription("分類"), compose.onNodeWithContentDescription("付款帳戶"))
        before(compose.onNodeWithContentDescription("付款帳戶"), compose.onNodeWithTag("entry-note-section"))
        before(compose.onNodeWithTag("entry-note-section"), compose.onNodeWithTag("entry-date"))
        listOf("收入", "轉帳", "繳卡費").forEach { type ->
            compose.onNodeWithText(type, substring = false).performScrollTo().performClick()
            compose.onNodeWithContentDescription("分類").assertDoesNotExist()
            if (type == "收入") compose.onNodeWithContentDescription("付款帳戶").assertDoesNotExist()
            val destination = if (type == "繳卡費") "還款信用卡" else "收款帳戶"
            before(compose.onNodeWithContentDescription(destination), compose.onNodeWithTag("entry-note-section"))
            before(compose.onNodeWithTag("entry-note-section"), compose.onNodeWithTag("entry-date"))
            compose.onNodeWithTag("save-transaction").assertIsDisplayed()
        }
    }

    @Test fun favoriteEditorHasNoDateAndKeepsExistingDefaultsClean() {
        val favorite = Favorite("fav", "測試常用", TransactionType.EXPENSE, 8_800, "cash", categoryId = "meal")
        render(favorite = favorite, favoriteOnly = true)
        compose.onNodeWithTag("entry-date").assertDoesNotExist()
        compose.onNodeWithText("昨天", substring = false).assertDoesNotExist()
        before(compose.onNodeWithContentDescription("分類"), compose.onNodeWithContentDescription("付款帳戶"))
        close()
        compose.onNodeWithText("尚未儲存", substring = false).assertDoesNotExist()
        assertEquals(1, closeCount)
        assertTrue(savedFavorites.isEmpty())
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test fun newEntryKeyboardNextDoneAndQuickNamesDoNotSubmitOrResetRestoredDraft() {
        render(autoKeyboard = true)
        awaitKeyboard(true)
        field("金額").assertIsFocused().performTextInput("75")
        field("金額").performImeAction()
        field("項目名稱").assertIsFocused().performTextInput("手動名稱")
        field("項目名稱").performImeAction()
        awaitKeyboard(false)
        field("項目名稱").assertIsNotFocused()
        field("金額").performClick()
        awaitKeyboard(true)
        compose.onNodeWithContentDescription("填入常用名稱 飲料").performScrollTo().performClick()
        awaitKeyboard(false)
        field("項目名稱").assertTextContains("飲料")
        field("金額").assertTextContains("75").assertIsNotFocused()
        compose.onNodeWithContentDescription("分類").performScrollTo().assertTextContains("選擇大小分類")
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().assertTextContains("玉山信用卡", substring = true)
        restoration.emulateSavedInstanceStateRestore()
        awaitKeyboard(false)
        field("金額").assertIsNotFocused().assertTextContains("75")
        assertTrue(saved.isEmpty())
        screenshot("entry-compact")
    }

    @Test fun optionalNoteAndFavoriteMenuPreserveDataAndDraftGuard() {
        render()
        compose.onNodeWithTag("entry-note").assertDoesNotExist()
        compose.onNodeWithText("TWD · 最多兩位小數").assertDoesNotExist()
        compose.onNodeWithText("同時存為常用項目").assertDoesNotExist()
        compose.onNodeWithTag("entry-add-note").performScrollTo().performClick()
        compose.onNodeWithTag("entry-note").performTextInput("新增備註")
        compose.onNodeWithTag("entry-more").performClick()
        compose.onNodeWithTag("entry-save-favorite").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("entry-note").performScrollTo().assertTextContains("新增備註")
        compose.onNodeWithTag("entry-more").performClick()
        compose.onNodeWithContentDescription("已勾選").assertExists()
        compose.onNodeWithTag("entry-save-favorite").performClick()
        compose.onNodeWithTag("entry-more").performClick()
        compose.onNodeWithTag("entry-save-favorite").performClick()
        close()
        compose.onNodeWithText("尚未儲存", substring = false).assertIsDisplayed()
        compose.onNodeWithText("繼續編輯", substring = false).performClick()
        field("金額").performScrollTo().performTextInput("50")
        field("項目名稱").performTextInput("備註測試")
        chooseCategory("飲食", "meal")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle {
            assertEquals("新增備註", saved.single().note)
            assertEquals(listOf(true), savedAsFavorite)
        }
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test fun bottomAccountAndRecentCategorySelectionClearKeyboardAndKeepDraftUntilSave() {
        render(autoKeyboard = true, history = listOf(expense()))
        awaitKeyboard(true)
        field("金額").performTextInput("90")
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().performClick()
        awaitKeyboard(false)
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("account-option-card").assertIsDisplayed() }.isSuccess }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag("account-option-card").assertIsDisplayed().assertTextContains("玉山信用卡（信用卡）")
        screenshot("account-bottom-sheet")
        compose.onNodeWithTag("account-option-cash").performTouchInput { click() }
        awaitKeyboard(false)
        compose.onNodeWithContentDescription("付款帳戶").assertTextContains("現金")
        compose.onNodeWithContentDescription("分類").performScrollTo().performClick()
        compose.onNodeWithTag("recent-category-meal").assertTextContains("飲食 / 餐飲")
        screenshot("category-bottom-sheet")
        compose.onNodeWithTag("recent-category-meal").performClick()
        compose.onNodeWithContentDescription("分類").assertTextContains("飲食 / 餐飲")
        awaitKeyboard(false)
        field("金額").assertIsNotFocused().assertTextContains("90")
        assertTrue(saved.isEmpty())
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test fun automaticKeyboardWaitsForInitialBusyFormAndDoesNotReopenAfterDismissal() {
        busy = true
        render(autoKeyboard = true)
        compose.onNodeWithTag("entry-amount").assertIsNotEnabled()
        awaitKeyboard(false)
        compose.runOnIdle { busy = false }
        awaitKeyboard(true)
        field("金額").assertIsFocused()
        screenshot("keyboard-after-loading")
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        awaitKeyboard(false)
        compose.runOnIdle { busy = true }
        compose.runOnIdle { busy = false }
        compose.mainClock.advanceTimeBy(500)
        awaitKeyboard(false)
        restoration.emulateSavedInstanceStateRestore()
        compose.mainClock.advanceTimeBy(500)
        awaitKeyboard(false)
    }

    private fun render(original: Transaction? = null, favorite: Favorite? = null, favoriteOnly: Boolean = false, autoKeyboard: Boolean = false, history: List<Transaction> = emptyList()) {
        val snapshot = fixture.copy(transactions = listOfNotNull(original) + history, favorites = listOfNotNull(favorite))
        restoration.setContent {
            PocketFinanceTheme {
                Surface(Modifier.fillMaxSize(), color = Ink) {
                    if (visible) TransactionEditor(
                        snapshot = snapshot, original = original, favorite = favorite, favoriteOnly = favoriteOnly,
                        autoKeyboard = autoKeyboard, busy = busy, feedback = feedback,
                        onClose = { closeCount++; visible = false },
                        onSave = { transaction, asFavorite -> saved += transaction; savedAsFavorite += asFavorite },
                        onSaveFavorite = { savedFavorites += it }, onDelete = {}
                    )
                }
            }
        }
        compose.waitForIdle()
    }
    private fun expense(date: String = today.toString(), categoryId: String = "meal") = Transaction(
        "original", date, TransactionType.EXPENSE, "測試餐飲", 10_000,
        fromAccountId = "card", categoryId = categoryId, note = "既有備註",
        createdAt = "2025-11-09T00:00:00Z", updatedAt = "2025-11-09T00:00:00Z"
    )
    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label, substring = false))
    private fun close() { compose.onNodeWithContentDescription("關閉").performClick(); compose.waitForIdle() }
    private fun chooseCategory(major: String, id: String) {
        compose.onNodeWithContentDescription("分類").performScrollTo().performClick()
        compose.onNodeWithTag("picker-major-$major").performScrollTo().performClick()
        compose.onNodeWithTag("picker-minor-$id").performScrollTo().performClick()
    }
    private fun before(first: SemanticsNodeInteraction, second: SemanticsNodeInteraction) {
        first.performScrollTo()
        second.performScrollTo()
        assertTrue("Entry fields must follow the confirmed order", first.fetchSemanticsNode().boundsInRoot.top < second.fetchSemanticsNode().boundsInRoot.top)
    }
    private fun screenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext.applicationContext
        check(context.packageName == "com.qbiexyz.mypocketfinance.debug")
        check(!BackupManager(context).connected())
        compose.waitForIdle()
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(context.cacheDir, "validation-v031").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    private fun awaitNativeBackReady() {
        compose.waitForIdle()
        if (Build.VERSION.SDK_INT >= 30) awaitKeyboard(false)
        // Semantics clicks do not require Android window focus; a real Back key does.
        if (Build.VERSION.SDK_INT >= 29) {
            compose.waitUntil(10_000) {
                var topWindowFocused = false
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    topWindowFocused = WindowInspector.getGlobalWindowViews().lastOrNull { it.isShown }?.hasWindowFocus() == true
                }
                topWindowFocused
            }
        }
    }
    @androidx.annotation.RequiresApi(30)
    private fun awaitKeyboard(expected: Boolean) {
        compose.waitUntil(10_000) {
            var shown = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                shown = WindowInspector.getGlobalWindowViews().any { it.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true }
            }
            shown == expected
        }
    }
}
