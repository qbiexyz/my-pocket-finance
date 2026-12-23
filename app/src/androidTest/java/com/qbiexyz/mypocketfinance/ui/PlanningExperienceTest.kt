package com.qbiexyz.mypocketfinance.ui

import android.graphics.Bitmap
import android.os.Build
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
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
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** Pure UI callbacks with synthetic data; no persistence or cloud requests. */
@RunWith(AndroidJUnit4::class)
class PlanningExperienceTest {
    @get:Rule val compose = createComposeRule()
    private val date = LocalDate.now(ZoneId.of("Asia/Taipei"))
    private var busy by mutableStateOf(false)
    private val savedRules = mutableListOf<RecurringRule>()
    private val savedBudgets = mutableListOf<MonthlyBudget>()
    private val fixture: LedgerSnapshot get() {
        val snapshot = LedgerSnapshot(
        accounts = listOf(Account("cash", "合成現金", AccountKind.CASH, 500_000)),
        categories = listOf(Category("drink", "飲食", "飲料"), Category("meal", "飲食", "舊餐飲", archived = true), Category("ride", "交通", "車資")),
        planning = PlanningData(
            rules = listOf(
                RecurringRule("bill", "合成待確認支出", TransactionType.EXPENSE, 12_000, "cash", "meal", date.toString(), RecurrenceFrequency.MONTHLY),
                RecurringRule("past", "合成處理紀錄", TransactionType.INCOME, 10_000, "cash", startDate = date.toString(), frequency = RecurrenceFrequency.MONTHLY)
            ),
            goals = listOf(SavingsGoal("trip", "合成旅遊", 100_000))
        )
        )
        val skipped = Planning.skip(snapshot, "past", date.toString(), date)
        return Planning.saveRule(skipped, skipped.planning.rules.single { it.id == "past" }.copy(active = false))
    }

    @Before fun ensureDebugOnly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        assertFalse(BackupManager(context).connected())
    }

    @Test fun pendingIsFirstAndRulesAndHistoryCanBeExpandedWithoutChangingData() {
        render()
        compose.onNodeWithTag("recurring-pending-heading").assertIsDisplayed()
        compose.onNodeWithTag("confirm-bill-$date").assertIsDisplayed()
        compose.onNodeWithTag("edit-rule-bill").assertDoesNotExist()
        compose.onNodeWithTag("undo-skip-past-$date").assertDoesNotExist()
        screenshot("planning-pending")
        listItem("toggle-recurring-rules").performClick()
        listItem("edit-rule-bill").assertIsDisplayed()
        listItem("toggle-recurring-rules").performClick()
        compose.onNodeWithTag("edit-rule-bill").assertDoesNotExist()
        listItem("add-rule").assertIsDisplayed()
        listItem("toggle-recurring-history").performClick()
        listItem("undo-skip-past-$date").assertIsDisplayed()
        assertTrue(savedRules.isEmpty())
    }

    @Test fun recurringCategoryUsesEntryOrderPreservesArchivedAndCommitsOnlyMinorSelection() {
        render()
        listItem("toggle-recurring-rules").performClick()
        listItem("edit-rule-bill").performClick()
        compose.onNodeWithTag("rule-next").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("支出分類").assertTextContains("舊餐飲", substring = true).performClick()
        val food = compose.onNodeWithTag("picker-major-飲食").fetchSemanticsNode().boundsInRoot
        val transport = compose.onNodeWithTag("picker-major-交通").fetchSemanticsNode().boundsInRoot
        assertTrue(food.top < transport.top)
        val drink = compose.onNodeWithTag("picker-minor-drink").fetchSemanticsNode().boundsInRoot
        val oldMeal = compose.onNodeWithTag("picker-minor-meal").fetchSemanticsNode().boundsInRoot
        assertTrue(drink.top < oldMeal.top)
        screenshot("planning-category-panel")
        compose.onNodeWithTag("picker-major-交通").performClick()
        compose.onNodeWithTag("cancel-category-picker").performClick()
        compose.onNodeWithContentDescription("支出分類").assertTextContains("舊餐飲", substring = true)
        screenshot("planning-rule-footer")
        compose.onNodeWithContentDescription("支出分類").performClick()
        compose.onNodeWithTag("picker-major-交通").performClick()
        compose.onNodeWithTag("picker-minor-ride").performClick()
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("尚未儲存", substring = false).assertIsDisplayed()
        compose.onNodeWithText("繼續編輯", substring = false).performClick()
        compose.onNodeWithContentDescription("支出分類").assertTextContains("車資", substring = true).performClick()
        compose.onNodeWithTag("picker-major-飲食").performClick()
        compose.onNodeWithTag("picker-minor-meal").performClick()
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("尚未儲存", substring = false).assertDoesNotExist()
        compose.onNodeWithTag("rule-next").assertDoesNotExist()
        assertTrue(savedRules.isEmpty())
    }

    @Test fun goalValidationShowsFirstFieldAndCancelledCloseKeepsDraft() {
        render()
        compose.onNodeWithTag("planning-tab-2").performClick()
        compose.onNodeWithTag("goals-list").performScrollToNode(hasTestTag("add-goal"))
        compose.onNodeWithTag("add-goal").performClick()
        compose.onNodeWithTag("save-goal").assertIsDisplayed().performClick()
        compose.onNodeWithTag("planning-form-error").assertTextContains("請輸入目標名稱。")
        compose.onNodeWithTag("goal-name").assertIsDisplayed().performTextInput("保留草稿")
        compose.onNodeWithTag("goal-target").performTextInput("0")
        compose.onNodeWithTag("save-goal").assertIsDisplayed().performClick()
        compose.onNodeWithTag("planning-form-error").assertTextContains("目標金額必須大於零。")
        compose.onNodeWithTag("goal-target").assertIsDisplayed()
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("繼續編輯", substring = false).performClick()
        compose.onNodeWithTag("goal-name").assertTextContains("保留草稿")
        compose.onNodeWithTag("goal-name").performTextClearance()
        compose.onNodeWithTag("goal-target").performTextClearance()
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("尚未儲存", substring = false).assertDoesNotExist()
        compose.onNodeWithTag("save-goal").assertDoesNotExist()
        compose.onNodeWithTag("goals-list").performScrollToNode(hasTestTag("menu-goal-trip"))
        compose.onNodeWithTag("menu-goal-trip").performScrollTo().performClick()
        compose.onNodeWithTag("edit-goal-trip").performClick()
        compose.onNodeWithTag("goal-target").performTextReplacement("1000.00")
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("尚未儲存", substring = false).assertDoesNotExist()
        compose.onNodeWithTag("save-goal").assertDoesNotExist()
    }

    @Test fun budgetUsesSameMajorOrderAndActualBackProtectsDirtyDraftWhileBusyCannotClose() {
        render(lockOnSave = true)
        compose.onNodeWithTag("planning-tab-1").performClick()
        compose.onNodeWithTag("add-budget").performClick()
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.onNodeWithText("尚未儲存", substring = false).assertDoesNotExist()
        compose.onNodeWithTag("add-budget").performClick()
        compose.onNodeWithContentDescription("預算範圍").performClick()
        popup("大分類").performClick()
        pressBack()
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithText("尚未儲存", substring = false).assertIsDisplayed() }.isSuccess }
        compose.onNodeWithText("繼續編輯", substring = false).performClick()
        compose.onNodeWithContentDescription("大分類").performClick()
        assertTrue(popup("飲食").fetchSemanticsNode().boundsInRoot.top < popup("交通").fetchSemanticsNode().boundsInRoot.top)
        popup("飲食").performClick()
        compose.onNodeWithTag("budget-limit").performTextInput("100.50")
        compose.onNodeWithTag("save-budget").assertIsDisplayed().performClick()
        compose.onNodeWithTag("save-budget").assertIsNotEnabled()
        compose.onNodeWithContentDescription("關閉").assertIsNotEnabled()
        pressBack()
        compose.onNodeWithTag("save-budget").assertIsDisplayed()
        compose.onNodeWithText("尚未儲存", substring = false).assertDoesNotExist()
        assertEquals(1, savedBudgets.size)
        assertEquals(10_050L, savedBudgets.single().limitMinor)
        assertEquals("飲食", savedBudgets.single().major)
        assertEquals(YearMonth.from(date).toString(), savedBudgets.single().month)
    }

    private fun render(lockOnSave: Boolean = false) {
        compose.setContent {
            PocketFinanceTheme {
                Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = Ink) {
                    PlanningScreen(fixture, busy, null, { savedRules += it }, { _, _, _, _ -> }, { _, _ -> },
                        { savedBudgets += it; if (lockOnSave) busy = true }, {}, {}, { _, _ -> }, {}, {}, true, {})
                }
            }
        }
    }

    private fun listItem(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("recurring-list").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag).performScrollTo()
    }
    private fun popup(text: String) = compose.onNode(hasText(text, substring = false) and hasAnyAncestor(isPopup()))
    private fun pressBack() {
        compose.waitForIdle()
        if (Build.VERSION.SDK_INT >= 30) {
            compose.waitUntil(10_000) {
                var ready = false
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    val views = WindowInspector.getGlobalWindowViews()
                    ready = views.none { it.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true } && views.lastOrNull { it.isShown }?.hasWindowFocus() == true
                }
                ready
            }
        }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }
    private fun screenshot(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "com.qbiexyz.mypocketfinance.debug" && !BackupManager(context).connected())
        compose.waitForIdle()
        val bitmap = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val dir = File(context.cacheDir, "validation-v032").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
