package com.qbiexyz.mypocketfinance.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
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
import java.io.File
import java.time.YearMonth

/** Controlled form callbacks only; no credentials or production database mutations. */
@RunWith(AndroidJUnit4::class)
class AccountAndMonthFlowTest {
    @get:Rule val compose = createComposeRule()
    private var visible by mutableStateOf(true)
    private var busy by mutableStateOf(false)
    private var feedback by mutableStateOf<String?>(null)
    private var closed = 0
    private val saved = mutableListOf<Account>()
    private val original = Account("cash", "現金", AccountKind.CASH, 10_000)

    @Before fun debugOnly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        assertFalse(BackupManager(context).connected())
    }

    @Test fun monthPickerCancelsWithoutApplyingAndSupportsBothYearBoundariesAndCurrentMonth() {
        var month by mutableStateOf(YearMonth.of(2024, 6))
        var changes = 0
        compose.setContent { PocketFinanceTheme { Surface { MonthSelector(month) { month = it; changes++ } } } }
        compose.onNodeWithTag("choose-month").performClick()
        screenshot("month-picker")
        compose.onNodeWithTag("month-year").performTextReplacement("0000")
        compose.onNodeWithTag("month-option-1").assertIsNotEnabled()
        compose.onNodeWithContentDescription("上一年").assertIsNotEnabled()
        compose.onNodeWithContentDescription("下一年").assertIsNotEnabled()
        compose.onNodeWithText("取消", substring = false).performClick()
        compose.runOnIdle { assertEquals(YearMonth.of(2024, 6), month); assertEquals(0, changes) }
        compose.onNodeWithTag("choose-month").performClick()
        compose.onNodeWithTag("month-year").assertTextContains("2024").performTextReplacement("9999")
        compose.onNodeWithContentDescription("下一年").assertIsNotEnabled()
        compose.onNodeWithTag("month-option-12").performClick()
        compose.onNodeWithContentDescription("下一個月").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(YearMonth.of(9999, 12), month) }
        compose.onNodeWithTag("choose-month").performClick()
        compose.onNodeWithTag("month-year").performTextReplacement("1")
        compose.onNodeWithContentDescription("上一年").assertIsNotEnabled()
        compose.onNodeWithTag("month-option-1").performClick()
        compose.onNodeWithContentDescription("上一個月").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(YearMonth.of(1, 1), month) }
        compose.onNodeWithTag("current-month").performClick()
        // Month shortcuts follow the device calendar, including when it differs from Taipei.
        compose.runOnIdle { assertEquals(YearMonth.from(today()), month); assertEquals(3, changes) }
        compose.onNodeWithTag("current-month").assertDoesNotExist()
    }

    @Test fun accountDraftCanContinueAndRevertWithoutWarningIncludingEquivalentAmount() {
        renderAccount()
        compose.onNodeWithTag("account-name").performTextReplacement("新的現金名稱")
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("尚未儲存", substring = false).assertIsDisplayed()
        screenshot("account-unsaved")
        compose.onNodeWithText("繼續編輯", substring = false).performClick()
        compose.onNodeWithTag("account-name").assertTextContains("新的現金名稱").performTextReplacement("現金")
        compose.onNodeWithTag("account-opening").performTextReplacement("100")
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("尚未儲存", substring = false).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, closed); assertTrue(saved.isEmpty()) }
    }

    @Test fun accountValidationBusyAndFailedSaveKeepDraftAndOpeningChangeNeedsConfirmation() {
        renderAccount()
        compose.onNodeWithTag("account-name").performTextClearance()
        compose.onNodeWithTag("account-opening").performScrollTo()
        compose.onNodeWithTag("save-account").assertIsDisplayed().performClick()
        compose.onNodeWithText("請輸入帳戶名稱。", substring = false).assertIsDisplayed()
        compose.onNodeWithTag("account-name").assertIsDisplayed().performTextReplacement("新的現金名稱")
        compose.onNodeWithTag("save-account").performClick()
        compose.runOnIdle {
            assertEquals(original.copy(name = "新的現金名稱"), saved.single())
            busy = true
        }
        compose.onNodeWithTag("save-account").assertIsNotEnabled()
        compose.onNodeWithContentDescription("關閉").assertIsNotEnabled()
        compose.runOnIdle { busy = false; feedback = "測試儲存失敗，請重試。" }
        compose.onNodeWithText("測試儲存失敗，請重試。", substring = false).assertIsDisplayed()
        compose.onNodeWithTag("account-name").assertTextContains("新的現金名稱")
        compose.onNodeWithTag("save-account").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("account-opening").performScrollTo().performTextReplacement("200")
        compose.onNodeWithTag("save-account").performClick()
        compose.onNodeWithText("確認更改期初金額？", substring = false).assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, saved.size) }
        compose.onNodeWithText("取消", substring = false).performClick()
        compose.onNodeWithTag("account-opening").assertTextContains("200")
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("尚未儲存", substring = false).assertIsDisplayed()
        compose.onNodeWithText("放棄離開", substring = false).performClick()
        compose.runOnIdle { assertEquals(1, closed); assertEquals(1, saved.size) }
    }

    private fun renderAccount() {
        compose.setContent {
            PocketFinanceTheme {
                Surface(Modifier.fillMaxSize(), color = Ink) {
                    if (visible) AccountEditor(LedgerSnapshot(accounts = listOf(original)), original, busy, feedback,
                        onClose = { closed++; visible = false }, onSave = { saved += it })
                }
            }
        }
    }
    private fun screenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName == "com.qbiexyz.mypocketfinance.debug")
        check(!BackupManager(context).connected())
        compose.waitForIdle()
        val image = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(context.cacheDir, "validation-v032").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }
}
