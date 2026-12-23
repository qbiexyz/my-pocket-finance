package com.qbiexyz.mypocketfinance.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.backup.BackupManager
import com.qbiexyz.mypocketfinance.core.Category
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The category panel changes a local draft only; no repository or credentials are written. */
@RunWith(AndroidJUnit4::class)
class CategoryPickerTest {
    @get:Rule val compose = createComposeRule()
    private val categories = listOf(
        Category("meal", "飲食", "餐飲"),
        Category("snack", "飲食", "點心", archived = true),
        Category("ride", "交通", "車資")
    )

    @Before fun verifyIsolatedPackage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        assertFalse(BackupManager(context).connected())
    }

    @Test fun selectingMajorAndCancellingKeepsArchivedSelectionUntilMinorIsChosen() {
        var commits = 0
        compose.setContent {
            var selected by rememberSaveable { mutableStateOf<String?>("snack") }
            PocketFinanceTheme {
                Surface {
                    CategoryField("分類", selected, categories) { selected = it.id; commits++ }
                }
            }
        }
        compose.onNodeWithContentDescription("分類").assertTextContains("飲食 / 點心（已封存）").performClick()
        compose.onNodeWithTag("picker-major-飲食").assertIsSelected()
        compose.onNodeWithTag("picker-minor-snack").assertTextContains("點心（已封存）")
        compose.onNodeWithTag("picker-major-交通").performClick()
        compose.runOnIdle { assertEquals(0, commits) }
        compose.onNodeWithTag("cancel-category-picker").performClick()
        compose.onNodeWithContentDescription("分類").assertTextContains("飲食 / 點心（已封存）").performClick()
        compose.onNodeWithTag("picker-major-飲食").assertIsSelected()
        compose.onNodeWithTag("picker-major-交通").performClick()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithContentDescription("分類").assertTextContains("飲食 / 點心（已封存）").performClick()
        compose.onNodeWithTag("picker-major-交通").performClick()
        compose.onNodeWithTag("picker-minor-ride").performClick()
        compose.onNodeWithTag("picker-major-交通").assertDoesNotExist()
        compose.onNodeWithContentDescription("分類").assertTextContains("交通 / 車資")
        compose.runOnIdle { assertEquals(1, commits) }
    }

    @Test fun openPanelRestoresBrowsingPositionWithoutCommittingCategory() {
        val restoration = StateRestorationTester(compose)
        var commits = 0
        restoration.setContent {
            var selected by rememberSaveable { mutableStateOf<String?>("meal") }
            PocketFinanceTheme {
                Surface {
                    CategoryField("分類", selected, categories) { selected = it.id; commits++ }
                }
            }
        }
        compose.onNodeWithContentDescription("分類").performClick()
        compose.onNodeWithTag("picker-major-交通").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("picker-major-交通").assertIsSelected()
        compose.onNodeWithTag("picker-minor-ride").assertIsDisplayed()
        compose.onNodeWithTag("cancel-category-picker").performClick()
        compose.onNodeWithContentDescription("分類").assertTextContains("飲食 / 餐飲")
        compose.runOnIdle { assertEquals(0, commits) }
    }

    @Test fun recentShortcutsRespectAvailabilityDoNotPreselectAndChooseTheExactMinor() {
        val extra = Category("shop", "購物", "日用品")
        val all = categories + extra
        var commits = 0
        compose.setContent {
            var selected by rememberSaveable { mutableStateOf<String?>(null) }
            PocketFinanceTheme {
                Surface {
                    CategoryField("分類", selected, all, recentCategories = listOf(categories[1], categories[0], categories[0], categories[2], extra)) {
                        selected = it.id; commits++
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("分類").assertTextContains("選擇大小分類").performClick()
        compose.onNodeWithTag("recent-category-snack").assertDoesNotExist()
        compose.onNodeWithTag("recent-category-meal").assertExists()
        compose.onNodeWithTag("recent-category-ride").assertExists()
        compose.runOnIdle { assertEquals(0, commits) }
        compose.onNodeWithTag("recent-category-shop").performScrollTo().performClick()
        compose.onNodeWithContentDescription("分類").assertTextContains("購物 / 日用品")
        compose.onNodeWithTag("recent-categories").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, commits) }
    }
}
