package com.qbiexyz.mypocketfinance.ui

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.After
import org.junit.runner.RunWith
import java.io.File
import java.time.YearMonth

/** Synthetic data only. Larger text and narrow content exercise actual layout and actions. */
@RunWith(AndroidJUnit4::class)
class VisualQualityTest {
    @get:Rule val compose = createComposeRule()
    private val longName = "日常生活與家庭共同支出專用帳戶"
    private var priorFontScale: String? = null

    @After fun restoreDeviceTextSize() {
        priorFontScale?.let { shell("settings put system font_scale $it") }
    }
    private val fixture = LedgerSnapshot(
        accounts = listOf(Account("cash", longName, AccountKind.CASH, 123_456_789_00)),
        categories = listOf(Category("meal", "飲食與日常生活採買", "早餐午餐晚餐與其他外食"), Category("ride", "交通", "車資")),
        transactions = listOf(Transaction("a", "2026-10-01", TransactionType.EXPENSE, "本月家庭生活用品與餐飲共同採買", 123_456_78, "cash", categoryId = "meal"),
            Transaction("b", "2026-10-02", TransactionType.EXPENSE, "車資", 500_00, "cash", categoryId = "ride")))

    @Test fun overviewAtLargeTextKeepsWholeAmountsAndCategoryDrilldownReachable() {
        var selected: String? = null
        show(1.6f) { OverviewScreen(fixture, YearMonth.of(2026, 10), {}, {}, {}, { major, _, _ -> selected = major }) }
        compose.onNodeWithTag("overview-list").performScrollToNode(hasTestTag("overview-summary"))
        compose.onNodeWithText("NT$ -123,957", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("overview-list").performScrollToNode(hasTestTag("expense-slice-飲食與日常生活採買"))
        compose.onNodeWithTag("expense-slice-飲食與日常生活採買").assertIsDisplayed().performClick()
        compose.onNodeWithTag("overview-list").performScrollToNode(hasTestTag("donut-amount"))
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText("123,457") and hasAnyAncestor(hasTestTag("donut-amount")), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue(layouts.isNotEmpty() && layouts.none { it.hasVisualOverflow })
        compose.onNodeWithTag("overview-list").performScrollToNode(hasTestTag("expense-transactions"))
        compose.onNodeWithTag("expense-transactions").assertIsDisplayed().performClick()
        assertEquals("飲食與日常生活採買", selected)
        screenshot("large-overview")
    }

    @Test fun narrowLegendCentersMarkerOnNameAtBothFontScales() {
        var scale by mutableFloatStateOf(1f)
        val model = fixture.copy(categories = listOf(Category("meal", "家用", "日常"), Category("ride", "旅遊", "旅費")))
        show(1f) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                Box(Modifier.width(375.dp)) {
                    OverviewScreen(model, YearMonth.of(2026, 10), {}, {}, {}, { _, _, _ -> })
                }
            }
        }
        for (size in listOf(1f, 1.6f)) {
            compose.runOnIdle { scale = size }
            compose.onNodeWithTag("overview-list").performScrollToNode(hasTestTag("expense-slice-家用"))
            fun bounds(part: String) = compose.onNodeWithTag("expense-slice-家用-$part", useUnmergedTree = true)
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val dot = bounds("dot")
            val name = bounds("name")
            assertTrue(dot.right < name.left)
            assertEquals(name.center.y, dot.center.y, 1.5f)
            screenshot(if (size == 1f) "aligned-donut" else "aligned-donut-large")
        }
    }

    @Test fun accountAtLargeTextKeepsLongNameAndBothActions() {
        var edited = false; var reconciled = false
        show(2f) { AccountsScreen(fixture, { edited = true }, { reconciled = true }, {}) }
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("account-card-cash"))
        compose.onNodeWithText(longName, useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("accounts-list").performScrollToNode(hasTestTag("reconcile-cash"))
        compose.onNodeWithTag("account-more-cash").assertIsDisplayed().performClick()
        compose.onNodeWithTag("edit-account-cash").assertIsDisplayed().performClick()
        compose.onNodeWithTag("reconcile-cash").assertIsDisplayed().performClick()
        assertTrue(edited && reconciled)
        screenshot("large-account")
    }

    @Test fun largeTextEntryStillSelectsCategoryAccountDateAndSaves() {
        var saved: Transaction? = null
        // Dialog windows read Android configuration, not the test host's LocalDensity override.
        val current = shell("settings get system font_scale").trim()
        priorFontScale = current.toFloatOrNull()?.toString() ?: "1.0"
        shell("settings put system font_scale 1.6")
        Thread.sleep(600)
        show(1.6f) { TransactionEditor(fixture, null, null, false, false, false, null, {}, { tx, _ -> saved = tx }, {}, {}) }
        compose.onNodeWithTag("entry-amount").performTextInput("123456.78")
        compose.onNodeWithTag("entry-title").performTextInput("長文字與大金額測試")
        compose.onNodeWithContentDescription("分類").performScrollTo().performClick()
        compose.onNodeWithTag("picker-minor-meal").performClick()
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().performClick()
        compose.onNodeWithTag("account-option-cash").performClick()
        compose.onNodeWithTag("entry-date").performScrollTo()
        compose.onNodeWithText("昨天").assertIsDisplayed().performClick()
        screenshot("large-entry")
        compose.onNodeWithTag("save-transaction").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(12_345_678L, saved?.amountMinor)
            assertEquals("meal", saved?.categoryId)
            assertEquals(today().minusDays(1).toString(), saved?.date)
        }
    }

    @Test fun normalOverviewAndAccountsUseTheSameHeadingAndPalette() {
        var page by mutableStateOf(false)
        show(1f) { if (page) AccountsScreen(fixture, {}, {}, {}) else OverviewScreen(fixture, YearMonth.of(2026, 10), {}, {}, {}, { _, _, _ -> }) }
        compose.onNodeWithText("總覽").assertIsDisplayed()
        screenshot("overview")
        compose.runOnIdle { page = true }
        compose.onNodeWithText("ACCOUNTS").assertDoesNotExist()
        compose.onNodeWithText("我的帳戶").assertIsDisplayed()
        screenshot("accounts")
    }

    private fun show(fontScale: Float, content: @Composable () -> Unit) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                PocketFinanceTheme { Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = Ink) {
                    Box(Modifier.widthIn(max = 360.dp)) { content() }
                } }
            }
        }
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Thread.sleep(200)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "validation-v070").apply { mkdirs() }
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { bitmap ->
            File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
}
