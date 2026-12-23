package com.qbiexyz.mypocketfinance.ui

import android.app.Application
import android.content.Context
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.FinanceViewModel
import com.qbiexyz.mypocketfinance.ai.*
import com.qbiexyz.mypocketfinance.backup.BackupManager
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.data.LedgerRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.atomic.AtomicInteger

/** All data and credentials are synthetic. No test invokes an OpenAI network operation. */
@RunWith(AndroidJUnit4::class)
class AiAndFavoritesIntegrationTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var context: Context
    private lateinit var repository: LedgerRepository
    private lateinit var credentials: AiCredentials
    private val modelStore = ViewModelStore()
    private lateinit var finance: FinanceViewModel
    private lateinit var ai: AiViewModel
    private val period = MonthRange(YearMonth.of(2026, 10), YearMonth.of(2026, 10))
    private val fixture = LedgerSnapshot(
        accounts = listOf(Account("cash", "測試現金", AccountKind.CASH, 100_000), Account("bank", "測試銀行", AccountKind.BANK), Account("card", "測試信用卡", AccountKind.CREDIT)),
        categories = listOf(Category("meal", "飲食", "餐點"), Category("drink", "飲食", "飲料")),
        transactions = listOf(
            Transaction("income", "2026-10-01", TransactionType.INCOME, "合成薪資", 200_000, toAccountId = "bank"),
            Transaction("charge", "2026-10-12", TransactionType.EXPENSE, "合成餐點", 10_000, fromAccountId = "card", categoryId = "meal"),
            Transaction("split", "2026-10-13", TransactionType.EXPENSE, "合成拆分", 5_000, fromAccountId = "cash",
                splits = listOf(TransactionSplit("meal-part", "meal", 3_000), TransactionSplit("drink-part", "drink", 2_000))),
            Transaction("refund", "2026-10-14", TransactionType.REFUND, "合成退款", 1_000, toAccountId = "card", categoryId = "meal", refundedTransactionId = "charge")
        ),
        favorites = listOf(Favorite("z", "範本甲", amountMinor = 5_000, fromAccountId = "cash", categoryId = "meal"),
            Favorite("a", "範本乙", amountMinor = 6_000, fromAccountId = "card", categoryId = "drink"),
            Favorite("m", "範本丙", fromAccountId = "cash", categoryId = "meal"))
    )

    @Before fun seedOnlyIsolatedDebugInstallation() {
        context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        check(!BackupManager(context).connected())
        credentials = AiCredentials(context)
        check(!credentials.configured()) { "Refusing to replace an existing test-device AI credential" }
        repository = LedgerRepository.get(context)
        runBlocking { repository.replace(fixture, false) }
        context.getSharedPreferences("display_preferences", Context.MODE_PRIVATE).edit().putBoolean("overview_hide_amounts", false).commit()
        context.getSharedPreferences("entry_preferences", Context.MODE_PRIVATE).edit().putBoolean("auto_number_keyboard", false).commit()
        val provider = ViewModelProvider(modelStore, ViewModelProvider.AndroidViewModelFactory.getInstance(context as Application))
        finance = provider[FinanceViewModel::class.java]
        ai = provider[AiViewModel::class.java]
    }

    @After fun cleanOnlySyntheticState() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { modelStore.clear() }
        if (::repository.isInitialized) {
            check(!BackupManager(context).connected())
            credentials.clear()
            context.getSharedPreferences("native_backup_status", Context.MODE_PRIVATE).edit().remove("connection_error").commit()
            runBlocking { repository.replace(LedgerSnapshot(), false) }
            context.getSharedPreferences("entry_preferences", Context.MODE_PRIVATE).edit().remove("auto_number_keyboard").commit()
            context.getSharedPreferences("display_preferences", Context.MODE_PRIVATE).edit().putBoolean("overview_hide_amounts", false).commit()
        }
    }

    @Test fun keyIsEncryptedAndNeverPrefilledAfterReopeningAndCanBeRemoved() {
        val fakeKey = "sk-mpf_synthetic_test_key_not_valid_for_openai"
        var open by mutableStateOf(true)
        compose.setContent {
            val state by ai.state.collectAsState()
            PocketFinanceTheme {
                Surface {
                    if (open) AiSettingsSheet(state, { open = false }, ai::save,
                        { error("Network tests are prohibited in this synthetic UI test") }, ai::clear)
                }
            }
        }
        compose.onNodeWithTag("ai-test").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("ai-key").performScrollTo().performTextInput(fakeKey)
        compose.onNodeWithTag("ai-save").performScrollTo().performClick()
        compose.waitUntil(10_000) { ai.state.value.configured }
        val values = context.getSharedPreferences("ai_credentials", Context.MODE_PRIVATE).all
        assertEquals(setOf("sealed", "model"), values.keys)
        assertTrue(values["sealed"] is String)
        assertFalse(values.values.any { it.toString().contains(fakeKey) })
        assertEquals(fakeKey, credentials.read())
        assertFalse(LedgerJson.format.encodeToString(runBlocking { repository.snapshot() }).contains(fakeKey))
        compose.onNodeWithContentDescription("關閉").performClick()
        compose.runOnIdle { open = true }
        compose.onNodeWithTag("ai-key").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNodeWithTag("ai-delete").performScrollTo().performClick()
        compose.onNodeWithText("移除", substring = false).performClick()
        compose.waitUntil(10_000) { !ai.state.value.configured }
        assertTrue(context.getSharedPreferences("ai_credentials", Context.MODE_PRIVATE).all.isEmpty())
        compose.onNodeWithTag("ai-test").performScrollTo().assertIsNotEnabled()
    }

    @Test fun overviewAiEntryWithoutKeyOpensConfigurationWithoutSendingData() {
        renderApp()
        compose.onNodeWithTag("overview-ai").performScrollTo().performClick()
        compose.onNodeWithTag("ai-send").assertDoesNotExist()
        compose.onNodeWithTag("ai-open-settings").performClick()
        compose.onNodeWithTag("ai-key").assertExists()
        compose.captureValidation("ai-settings")
        compose.onNodeWithTag("ai-test").performScrollTo().assertIsNotEnabled()
        assertFalse(credentials.configured())
        assertEquals(fixture.transactions.associateBy { it.id }, runBlocking { repository.snapshot() }.transactions.associateBy { it.id })
    }

    @Test fun analysisShowsLocalSourcesAndHidesBothExplanationAndFiguresWithPrivacy() {
        val summary = AiLedger.summary(fixture, period, LocalDate.of(2026, 11, 6))
        val explanation = "此期間淨支出 140 元，已計入退款。"
        val state = AiUiState(configured = true, summary = summary, analysis = AiAnalysis(listOf(AiPoint(explanation, listOf("totals", "categories")))))
        renderAssistant(state)
        compose.onNodeWithText("本機計算 · 4 筆").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(explanation).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("依據：收支加總、分類彙總").assertExists()
        compose.captureValidation("ai-summary")
        compose.onNodeWithTag("ai-sources").performScrollTo().performClick()
        compose.onAllNodesWithText("原支出：150.00").fetchSemanticsNodes().also { assertTrue(it.isNotEmpty()) }
        compose.onAllNodesWithText("退款：10.00").fetchSemanticsNodes().also { assertTrue(it.isNotEmpty()) }
        compose.onNodeWithText("分類淨支出").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("餐點 · 120.00").assertExists()
        compose.onNodeWithText("飲料 · 20.00").assertExists()
        compose.onNodeWithText("id：meal").assertDoesNotExist()
        compose.onNodeWithText("上期比較").performScrollTo().assertIsDisplayed()
        compose.captureValidation("ai-readable-sources")
        compose.onNodeWithTag("ai-money-visibility").performClick()
        compose.onNodeWithText("已隱藏 AI 解讀與金額").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(explanation).assertDoesNotExist()
        compose.onAllNodesWithText("原支出：150.00", useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithTag("ai-sources").assertDoesNotExist()
        assertTrue(context.getSharedPreferences("display_preferences", Context.MODE_PRIVATE).getBoolean("overview_hide_amounts", false))
    }

    @Test fun appEntryOpensAiFillingWithoutSendingUntilKeyAndDescriptionAreProvided() {
        renderApp()
        compose.onNodeWithTag("entry-fab").performClick()
        compose.onNodeWithTag("entry-ai").performClick()
        compose.onNodeWithTag("ai-entry-description").assertExists()
        compose.onNodeWithTag("ai-entry-settings").performScrollTo().performClick()
        compose.onNodeWithTag("ai-key").assertExists()
        assertFalse(credentials.configured())
        assertEquals(fixture.transactions.associateBy { it.id }, runBlocking { repository.snapshot() }.transactions.associateBy { it.id })
    }

    @Test fun comparisonSourcesShowReadablePeriodsAndExactChangesWithoutInternalKeys() {
        val prior = fixture.transactions[1].copy(id = "prior", date = "2026-09-12", amountMinor = 20_000)
        val summary = AiLedger.summary(fixture.copy(transactions = fixture.transactions + prior), period, LocalDate.of(2026, 11, 6))
        renderAssistant(AiUiState(configured = true, summary = summary, analysis = AiAnalysis(listOf(AiPoint("淨支出較上月減少。", listOf("comparison"))))))
        compose.onNodeWithTag("ai-sources").performScrollTo().performClick()
        compose.onNodeWithText("完整月份").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("淨支出增減：-60.00").performScrollTo().assertIsDisplayed()
        compose.onAllNodes(hasText("currentNetExpense", substring = true), useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText("飲食 · 140.00（上期 200.00，增減 -60.00）").assertExists()
        compose.captureValidation("ai-readable-comparison")
    }

    @Test fun queryShowsExactSplitAndRefundTotalsAndHidesAmountsInLinkedRows() {
        val query = AiQuery("2026-10-01", "2026-10-31", "EXPENSE", categoryIds = listOf("meal"))
        val result = AiLedger.query(fixture, query)
        assertEquals(12_000L, result.totals.expenseMinor)
        var opened: Transaction? = null
        renderAssistant(AiUiState(configured = true, query = result)) { opened = it }
        compose.onNodeWithTag("ai-query-mode").performClick()
        compose.onNodeWithTag("ai-result-count").performScrollTo().assertTextContains("支出 · 3 筆")
        compose.onNodeWithTag("ai-result-total").assertTextContains("淨支出 120（原支出 130 · 退款 10）")
        compose.captureValidation("ai-query")
        compose.onNodeWithTag("ai-show-transactions").performScrollTo().performClick()
        compose.onNodeWithTag("ai-transaction-refund").performScrollTo().assertTextContains("· 退款 ·", substring = true)
        compose.onNodeWithTag("ai-transaction-split").performScrollTo().assertTextContains("本次分類 30 · 整筆 50").performClick()
        compose.runOnIdle { assertEquals("split", opened?.id) }
        compose.onNodeWithTag("ai-money-visibility").performClick()
        compose.onNodeWithTag("ai-result-total").performScrollTo().assertTextContains("淨支出 ••••（原支出 •••• · 退款 ••••）")
        compose.onNodeWithTag("ai-transaction-split").performScrollTo().assertTextContains("••••", substring = true)
        compose.onAllNodes(hasText("淨支出 120", substring = true), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun returningFromAnAiFilterRestoresRowsWithoutAskingAgainAndLedgerChangesInvalidateThem() {
        val calls = AtomicInteger()
        val q = AiQuery("2026-10-01", "2026-10-31", "EXPENSE", categoryIds = listOf("meal"))
        val json = Json { encodeDefaults = true }
        val client = OpenAiClient(OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            val payload = buildJsonObject {
                put("status", "completed")
                putJsonArray("output") { addJsonObject {
                    put("type", "message")
                    putJsonArray("content") { addJsonObject { put("type", "output_text"); put("text", json.encodeToString(q)) } }
                } }
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("Synthetic").body(payload.toString().toResponseBody()).build()
        }.build())
        credentials.save("sk-mpf_synthetic_test_key_not_valid_for_openai", OpenAiClient.DEFAULT_MODEL)
        val owner = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        val factory = object : ViewModelProvider.Factory {
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                modelClass.cast(AiViewModel(context as Application, client))!!
        }
        val mock = ViewModelProvider(owner, factory)[AiViewModel::class.java]
        try {
            compose.setContent {
                CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { PocketFinanceApp(finance) }
            }
            compose.waitUntil(10_000) { finance.snapshot.value.transactions.size == fixture.transactions.size }
            compose.onNodeWithTag("overview-ai").performClick()
            compose.onNodeWithTag("ai-query-mode").performClick()
            compose.onNodeWithTag("ai-question").performTextInput("餐點花多少")
            // Invoke only our intercepted client, even if the host's provider were ever changed.
            compose.runOnIdle { mock.ask(finance.snapshot.value, "餐點花多少", period, today()) }
            compose.waitUntil(10_000) { mock.state.value.query != null }
            compose.onNodeWithTag("ai-show-transactions").performScrollTo().performClick()
            compose.onNodeWithTag("ai-apply-filters").performScrollTo().performClick()
            compose.onNodeWithTag("transactions-back").assertContentDescriptionEquals("返回問帳本").performClick()
            compose.onNodeWithTag("ai-question").assertTextContains("餐點花多少")
            compose.onNodeWithTag("ai-transaction-split").performScrollTo().assertTextContains("本次分類 30 · 整筆 50")
            compose.onNodeWithTag("ai-transaction-charge").performScrollTo().performClick()
            compose.onNodeWithTag("entry-amount").performTextReplacement("110")
            compose.onNodeWithTag("save-transaction").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("save-transaction").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("ai-result-total").assertDoesNotExist()
            compose.onNodeWithTag("ai-message").assertTextContains("帳本已更新，請重新送出。")
            compose.onNodeWithTag("ai-question").assertTextContains("餐點花多少")
            assertEquals(1, calls.get())
        } finally { compose.runOnIdle { owner.viewModelStore.clear() } }
    }

    @Test fun favoriteSortingPersistsAndEditingKeepsOrderIncludingBackupRoundTrip() {
        renderApp()
        compose.onNodeWithText("設定", substring = false).performClick()
        compose.onNodeWithText("常用項目", substring = false).performScrollTo().performClick()
        compose.onNodeWithTag("favorite-sort").performClick()
        compose.onNodeWithTag("favorite-up-z").assertIsNotEnabled()
        compose.onNodeWithTag("favorite-down-z").performClick()
        awaitFavoriteOrder(listOf("a", "z", "m"))
        compose.onNodeWithTag("favorite-up-m").performScrollTo().performClick()
        awaitFavoriteOrder(listOf("a", "m", "z"))
        compose.captureValidation("favorites-order")
        compose.runOnIdle { finance.saveFavorite(fixture.favorites.first().copy(title = "修改過的範本甲")) }
        compose.waitUntil(10_000) { !finance.busy.value && finance.snapshot.value.favorites.any { it.id == "z" && it.title == "修改過的範本甲" } }
        val snapshot = runBlocking { repository.snapshot() }
        assertEquals(listOf("a", "m", "z"), snapshot.favorites.map { it.id })
        val restored = LedgerJson.format.decodeFromString<LedgerSnapshot>(LedgerJson.format.encodeToString(snapshot))
        assertEquals(snapshot.favorites, restored.favorites)
        assertEquals(fixture.transactions.associateBy { it.id }, snapshot.transactions.associateBy { it.id })
    }

    @Test fun backupBadgeDistinguishesTransientWaitingFromFailuresAndClearsOnRecovery() {
        val normal = "每日 23:00（依手機當地時間）\n最近自動備份：2026-11-06 23:00\n下次預定：2026-11-07 23:00"
        assertFalse(backupNeedsAttention(normal))
        assertFalse(backupNeedsAttention("每日備份尚未啟用"))
        assertFalse(backupNeedsAttention("尚未連線 pCloud"))
        assertFalse(backupNeedsAttention("$normal\n待補傳：原預定 2026-11-06 23:00，等待網路／系統允許"))
        assertTrue(backupNeedsAttention("$normal\n已超過 48 小時沒有成功自動備份，請確認排程與背景執行"))
        assertTrue(backupNeedsAttention("$normal\n連線未完成：請確認設定"))
        assertTrue(backupNeedsAttention("$normal\n備份未完成：請重試"))
        assertTrue(backupNeedsAttention("$normal\n備份已成功，舊檔清理未完成；下次成功備份後重試"))
        assertFalse(backupNeedsAttention(normal))
        assertEquals("最近成功備份：2026-11-06 23:00", backupStatusSummary(normal, true).summary)
        val status = context.getSharedPreferences("native_backup_status", Context.MODE_PRIVATE)
        status.edit().putString("connection_error", "合成連線失敗，請重試").commit()
        renderApp()
        compose.waitUntil(10_000) { finance.backupStatus.value.contains("合成連線失敗") }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("backup-attention-badge", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("設定", substring = false).performClick()
        compose.onNodeWithTag("settings-open-cloud").assertIsDisplayed()
        compose.onNodeWithText("連線未完成：合成連線失敗，請重試", substring = true).assertExists()
        compose.captureValidation("backup-attention")
        status.edit().remove("connection_error").commit()
        compose.waitUntil(10_000) { !finance.backupStatus.value.contains("合成連線失敗") }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("backup-attention-badge", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
    }

    private fun renderApp() {
        compose.setContent { PocketFinanceApp(finance) }
        compose.waitUntil(15_000) { finance.snapshot.value.favorites.size == fixture.favorites.size && compose.onAllNodesWithTag("overview-ai").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun renderAssistant(state: AiUiState, onTransaction: (Transaction) -> Unit = {}) {
        compose.setContent {
            PocketFinanceTheme { AmountPrivacy {
                AiAssistantSheet(fixture, period, state, {}, {},
                    { error("Network tests are prohibited in this synthetic UI test") },
                    { error("Network tests are prohibited in this synthetic UI test") }, onTransaction)
            } }
        }
    }

    private fun awaitFavoriteOrder(ids: List<String>) {
        compose.waitUntil(10_000) { !finance.busy.value && finance.snapshot.value.favorites.map { it.id } == ids }
        assertEquals(ids, runBlocking { repository.snapshot() }.favorites.map { it.id })
    }
}
