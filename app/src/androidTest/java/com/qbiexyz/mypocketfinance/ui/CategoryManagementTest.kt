package com.qbiexyz.mypocketfinance.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.FinanceViewModel
import com.qbiexyz.mypocketfinance.backup.BackupManager
import com.qbiexyz.mypocketfinance.backup.BackupCrypto
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.data.LedgerRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** All mutations use a synthetic ledger in an unconfigured debug package. */
@RunWith(AndroidJUnit4::class)
class CategoryManagementTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var app: Application
    private lateinit var repository: LedgerRepository
    private lateinit var vm: FinanceViewModel
    private val viewModels = ViewModelStore()
    private var safe = false
    private val fixture = LedgerSnapshot(
        accounts = listOf(Account("cash", "測試現金", AccountKind.CASH, 100_000)),
        categories = listOf(Category("meal", "飲食", "餐飲"), Category("snack", "飲食", "點心", archived = true), Category("bus", "交通", "公車")),
        transactions = listOf(
            Transaction("tx-meal", "2026-10-14", TransactionType.EXPENSE, "測試餐飲", 12_300, fromAccountId = "cash", categoryId = "meal"),
            Transaction("tx-snack", "2026-10-13", TransactionType.EXPENSE, "測試點心", 4_500, fromAccountId = "cash", categoryId = "snack")
        ),
        favorites = listOf(Favorite("fav-meal", "測試常用餐飲", categoryId = "meal", fromAccountId = "cash"))
    )

    @Before fun seed() {
        app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        assertEquals("com.qbiexyz.mypocketfinance.debug", app.packageName)
        assertFalse(BackupManager(app).connected())
        repository = LedgerRepository.get(app)
        safe = true
        runBlocking { repository.replace(fixture, requireEmpty = false) }
        compose.runOnIdle { vm = FinanceViewModel(app); viewModels.put("categories", vm) }
        compose.setContent {
            val snapshot by vm.snapshot.collectAsState()
            val busy by vm.busy.collectAsState()
            val feedback by vm.message.collectAsState()
            PocketFinanceTheme { CategoryManager(snapshot, busy, feedback, {}, vm::saveCategory, vm::renameMajorCategory) }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("category-group-飲食").fetchSemanticsNodes().size == 1 }
    }

    @After fun clean() {
        if (safe) {
            compose.runOnIdle { viewModels.clear() }
            check(app.packageName == "com.qbiexyz.mypocketfinance.debug")
            check(!BackupManager(app).connected())
            runBlocking { repository.replace(LedgerSnapshot(), requireEmpty = false) }
        }
    }

    @Test fun wholeGroupRenameIncludesArchivedChildrenWithoutChangingFinancialRowsAndRejectsMerge() {
        compose.onNodeWithTag("category-row-meal").assertDoesNotExist()
        screenshot("category-manager-collapsed")
        compose.onNodeWithContentDescription("大分類選項 飲食").performScrollTo().performClick()
        compose.onNodeWithText("整組改名", substring = false).performClick()
        field("新的大分類名稱").performTextReplacement("交通")
        compose.onNodeWithText("儲存名稱", substring = false).performClick()
        compose.onNodeWithText("這個大分類名稱已存在，請使用其他名稱。").assertIsDisplayed()
        assertUnchanged(fixture, ledger())

        field("新的大分類名稱").performTextReplacement("飲食生活")
        compose.onNodeWithText("儲存名稱", substring = false).performClick()
        compose.waitUntil(10_000) { ledger().categories.filter { it.id in listOf("meal", "snack") }.all { it.major == "飲食生活" } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("大分類整組改名", substring = false).fetchSemanticsNodes().isEmpty() }
        val renamed = ledger()
        assertEquals(fixture.categories.map { it.id }.toSet(), renamed.categories.map { it.id }.toSet())
        assertTrue(renamed.categories.single { it.id == "snack" }.archived)
        assertFinancialRowsUnchanged(fixture, renamed)
        compose.onNodeWithTag("category-row-meal").assertIsDisplayed()
        compose.onNodeWithTag("category-row-snack").assertDoesNotExist()
        compose.onNodeWithText("顯示已封存分類").performScrollTo().performClick()
        compose.onNodeWithTag("category-row-snack").performScrollTo().assertIsDisplayed()
        screenshot("category-manager-expanded")

        // Enforce the same collision and blank-name checks at the persistence boundary,
        // independently of the dialog's pre-validation.
        compose.runOnIdle { vm.dismissMessage(); vm.renameMajorCategory("飲食生活", "交通") }
        compose.waitUntil(10_000) { vm.message.value?.contains("已存在") == true && !vm.busy.value }
        assertUnchanged(renamed, ledger())
        compose.runOnIdle { vm.dismissMessage(); vm.renameMajorCategory("飲食生活", "   ") }
        compose.waitUntil(10_000) { vm.message.value?.contains("請輸入大分類名稱") == true && !vm.busy.value }
        assertUnchanged(renamed, ledger())
    }

    @Test fun accordionSupportsAddingMovingAndArchivingOneMinorWithoutChangingOtherCategories() {
        compose.onNodeWithTag("category-row-meal").assertDoesNotExist()
        compose.onNodeWithTag("category-group-toggle-飲食").performScrollTo().performClick()
        compose.onNodeWithTag("category-row-meal").assertIsDisplayed()
        compose.onNodeWithTag("category-row-snack").assertDoesNotExist()
        compose.onNodeWithText("新增小分類", substring = false).performScrollTo().performClick()
        field("大分類名稱").assertTextContains("飲食")
        field("小分類名稱").performTextInput("晚餐")
        compose.onNodeWithText("儲存", substring = false).performClick()
        compose.waitUntil(10_000) { ledger().categories.size == 4 }
        waitForEditClose()
        val added = ledger().categories.single { it.minor == "晚餐" }
        compose.onNodeWithText("晚餐", substring = false).performScrollTo().performClick()
        compose.onNodeWithContentDescription("沿用大分類").performClick()
        compose.onNode(hasText("交通", substring = false) and hasAnyAncestor(isPopup())).performClick()
        compose.onNodeWithText("儲存", substring = false).performClick()
        compose.waitUntil(10_000) { ledger().categories.single { it.id == added.id }.major == "交通" }
        waitForEditClose()
        compose.onNodeWithContentDescription("小分類選項 晚餐").performScrollTo().performClick()
        compose.onNodeWithText("封存", substring = false).performClick()
        compose.onNodeWithText("確認", substring = false).performClick()
        compose.waitUntil(10_000) { ledger().categories.single { it.id == added.id }.archived }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("封存分類？", substring = false).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("category-row-${added.id}").assertDoesNotExist()
        assertEquals(fixture.categories.toSet(), ledger().categories.filterNot { it.id == added.id }.toSet())
        assertFinancialRowsUnchanged(fixture, ledger())
        compose.onNodeWithText("顯示已封存分類").performScrollTo().performClick()
        compose.onNodeWithTag("category-row-${added.id}").performScrollTo().assertIsDisplayed()
    }

    @Test fun editingAndArchivingPreserveCategoryPositionsThroughEncryptedRestore() {
        val originalOrder = fixture.categories.map { it.id }
        val edited = fixture.categories.first().copy(minor = "正餐")
        compose.runOnIdle { vm.saveCategory(edited) }
        compose.waitUntil(10_000) { ledger().categories.find { it.id == edited.id } == edited && !vm.busy.value }
        assertEquals(originalOrder, ledger().categories.map { it.id })

        val archived = edited.copy(archived = true)
        compose.runOnIdle { vm.saveCategory(archived) }
        compose.waitUntil(10_000) { ledger().categories.find { it.id == archived.id } == archived && !vm.busy.value }
        assertEquals(originalOrder, ledger().categories.map { it.id })

        val newCategory = Category("new-category", "飲食", "飲料")
        compose.runOnIdle { vm.saveCategory(newCategory) }
        compose.waitUntil(10_000) { ledger().categories.any { it.id == newCategory.id } && !vm.busy.value }
        val expected = ledger()
        assertEquals(originalOrder + newCategory.id, expected.categories.map { it.id })
        assertFinancialRowsUnchanged(fixture, expected)

        val password = "category-order-test".toCharArray()
        val plaintext = LedgerJson.format.encodeToString(expected).toByteArray(Charsets.UTF_8)
        try {
            val encrypted = BackupCrypto.encrypt(plaintext, password)
            val decoded = BackupCrypto.decrypt(encrypted, password)
            val restored = try {
                LedgerJson.format.decodeFromString<LedgerSnapshot>(decoded.toString(Charsets.UTF_8))
            } finally { decoded.fill(0) }
            assertEquals(expected.categories, restored.categories)
            runBlocking {
                repository.replace(LedgerSnapshot(), requireEmpty = false)
                repository.replace(restored, requireEmpty = false)
            }
            assertEquals(expected.categories, ledger().categories)
            assertFinancialRowsUnchanged(expected, ledger())
        } finally {
            plaintext.fill(0)
            password.fill('\u0000')
        }
    }

    private fun ledger() = runBlocking { repository.snapshot() }
    private fun screenshot(name: String) {
        compose.waitForIdle()
        val bitmap = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val directory = File(app.cacheDir, "validation-v013").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    private fun field(label: String) = compose.onNode(hasText(label, substring = false) and hasSetTextAction())
    private fun waitForEditClose() = compose.waitUntil(10_000) { compose.onAllNodesWithText("儲存", substring = false).fetchSemanticsNodes().isEmpty() }
    private fun assertUnchanged(expected: LedgerSnapshot, actual: LedgerSnapshot) {
        assertEquals(expected.categories.toSet(), actual.categories.toSet())
        assertFinancialRowsUnchanged(expected, actual)
    }
    private fun assertFinancialRowsUnchanged(expected: LedgerSnapshot, actual: LedgerSnapshot) {
        assertEquals(expected.accounts, actual.accounts)
        assertEquals(expected.transactions.toSet(), actual.transactions.toSet())
        assertEquals(expected.favorites, actual.favorites)
        assertEquals(expected.quickNames, actual.quickNames)
        assertEquals(Ledger.balances(expected), Ledger.balances(actual))
    }
}
