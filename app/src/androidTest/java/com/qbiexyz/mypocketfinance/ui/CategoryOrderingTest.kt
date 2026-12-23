package com.qbiexyz.mypocketfinance.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.qbiexyz.mypocketfinance.core.Category
import com.qbiexyz.mypocketfinance.core.LedgerSnapshot
import com.qbiexyz.mypocketfinance.core.TransactionType
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A deliberately interleaved, non-alphabetical list models the ledger's saved order. */
@RunWith(AndroidJUnit4::class)
class CategoryOrderingTest {
    @get:Rule val compose = createComposeRule()
    private val categories = listOf(
        Category("snack", "飲食", "點心"),
        Category("bus", "交通", "公車"),
        Category("meal", "飲食", "餐飲"),
        Category("historic", "飲食", "古早味", archived = true)
    )
    private val snapshot = LedgerSnapshot(categories = categories)

    @Test fun entryPanelKeepsLedgerMajorAndMinorOrder() {
        compose.setContent {
            PocketFinanceTheme {
                Surface { CategoryField("分類", null, categories.filterNot { it.archived }) {} }
            }
        }
        compose.onNodeWithContentDescription("分類").performClick()
        assertAbove("picker-major-飲食", "picker-major-交通")
        assertAbove("picker-minor-snack", "picker-minor-meal")
        compose.onNodeWithTag("picker-minor-historic").assertDoesNotExist()
    }

    @Test fun managementAccordionAndExistingMajorPickerUseLedgerOrder() {
        compose.setContent {
            PocketFinanceTheme { CategoryManager(snapshot, false, null, {}, {}, { _, _ -> }) }
        }
        assertAbove("category-group-飲食", "category-group-交通")
        compose.onNodeWithTag("category-group-toggle-飲食").performClick()
        assertAbove("category-row-snack", "category-row-meal")
        compose.onNodeWithTag("category-row-historic").assertDoesNotExist()
        compose.onNodeWithText("顯示已封存分類").performScrollTo().performClick()
        assertAbove("category-row-snack", "category-row-meal")
        assertAbove("category-row-meal", "category-row-historic")
        compose.onNodeWithText("新增分類", substring = false).performScrollTo().performClick()
        compose.onNodeWithContentDescription("沿用大分類").performClick()
        val first = compose.onNode(hasText("飲食", substring = false) and hasAnyAncestor(isPopup())).fetchSemanticsNode()
        val second = compose.onNode(hasText("交通", substring = false) and hasAnyAncestor(isPopup())).fetchSemanticsNode()
        assertTrue("既有大分類沿用帳本順序", first.boundsInRoot.top < second.boundsInRoot.top)
    }

    @Test fun transactionFilterKeepsLedgerOrderAndArchivedMinorsRemainSelectable() {
        compose.setContent {
            var type by remember { mutableStateOf<TransactionType?>(null) }
            var majors by remember { mutableStateOf(emptyList<String>()) }
            var excluded by remember { mutableStateOf(emptyList<String>()) }
            PocketFinanceTheme {
                Surface {
                    TransactionFilterMenu(
                        snapshot, type, majors, excluded, emptyList(),
                        onType = { type = it },
                        onMajor = { major ->
                            type = TransactionType.EXPENSE
                            majors = if (major in majors) majors - major else majors + major
                        },
                        onMinor = { category -> excluded = if (category.id in excluded) excluded - category.id else excluded + category.id },
                        amount = null, onAmount = {}, onAccount = {}, onClear = { type = null; majors = emptyList(); excluded = emptyList() },
                        query = "", onShortcut = {}
                    )
                }
            }
        }
        compose.onNodeWithTag("transaction-filters").performClick()
        compose.onNodeWithTag("category-filter").performScrollTo().performClick()
        assertAbove("filter-major-飲食", "filter-major-交通")
        compose.onNodeWithTag("filter-major-飲食").performClick()
        compose.onNodeWithTag("filter-major-交通").performClick()
        compose.onNodeWithContentDescription("選取大分類 飲食").assertIsOn()
        compose.onNodeWithContentDescription("選取大分類 交通").assertIsOn()
        compose.onNodeWithTag("filter-major-飲食").performClick()
        assertAbove("filter-minor-snack", "filter-minor-meal")
        assertAbove("filter-minor-meal", "filter-minor-historic")
        compose.onNodeWithTag("filter-minor-historic").assertTextContains("古早味（已封存）").assertIsOn().performClick()
        compose.onNodeWithTag("filter-minor-historic").assertIsOff()
        compose.onNodeWithTag("filter-minor-meal").assertIsOn()
        compose.onNodeWithTag("filter-back").performClick()
        compose.onNodeWithContentDescription("選取大分類 交通").assertIsOn()
    }

    private fun assertAbove(firstTag: String, secondTag: String) {
        val first = compose.onNodeWithTag(firstTag).fetchSemanticsNode()
        val second = compose.onNodeWithTag(secondTag).fetchSemanticsNode()
        assertTrue("$firstTag 應排在 $secondTag 前面", first.boundsInRoot.top < second.boundsInRoot.top)
    }
}
