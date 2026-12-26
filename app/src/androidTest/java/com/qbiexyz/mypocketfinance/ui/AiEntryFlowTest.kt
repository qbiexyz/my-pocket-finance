package com.qbiexyz.mypocketfinance.ui

import android.app.Application
import android.content.Context
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.ai.*
import com.qbiexyz.mypocketfinance.backup.BackupManager
import com.qbiexyz.mypocketfinance.core.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Real editor + ViewModel + client validation; every HTTP call is intercepted locally. */
@RunWith(AndroidJUnit4::class)
class AiEntryFlowTest {
    @get:Rule val defaults = EntryDefaultRule()
    @get:Rule val compose = createComposeRule()
    private lateinit var context: Context
    private lateinit var credentials: AiCredentials
    private lateinit var ai: AiViewModel
    private var visible by mutableStateOf(true)
    private val saved = mutableListOf<Transaction>()
    private val calls = AtomicInteger()
    private var responseCode = 200
    private var proposal = AiEntryProposal("EXPENSE", "120.50", "午餐", "2026-11-05", "MATCHED", "card", "meal", "")
    private val fixture = LedgerSnapshot(
        accounts = listOf(Account("cash", "現金", AccountKind.CASH), Account("card", "玉山信用卡", AccountKind.CREDIT)),
        categories = listOf(Category("meal", "飲食", "餐飲"), Category("drink", "飲食", "飲料"), Category("ride", "交通", "車資")),
        transactions = listOf(
            Transaction("ride", "2026-11-05", TransactionType.EXPENSE, "公車", 30_00, "cash", categoryId = "ride", updatedAt = "2026-11-05T00:00:00Z"),
            Transaction("meal", "2026-11-04", TransactionType.EXPENSE, "早餐", 50_00, "cash", categoryId = "meal", updatedAt = "2026-11-04T00:00:00Z"),
            Transaction("drink", "2026-11-01", TransactionType.EXPENSE, "飲料", 40_00, "cash", categoryId = "drink", updatedAt = "2026-11-01T00:00:00Z")))

    @Before fun prepareSyntheticClientAndIsolatedCredentials() {
        context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("com.qbiexyz.mypocketfinance.debug", context.packageName)
        check(!BackupManager(context).connected())
        credentials = AiCredentials(context)
        check(!credentials.configured())
        credentials.save("sk-synthetic_entry_test_not_a_real_openai_key", OpenAiClient.DEFAULT_MODEL)
        ai = AiViewModel(context as Application, client())
    }

    @After fun cleanSyntheticCredentials() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { if (::ai.isInitialized) ai.reset() }
        if (::credentials.isInitialized) credentials.clear()
    }

    private fun client(beforeResponse: (() -> Unit)? = null) = OpenAiClient(OkHttpClient.Builder().addInterceptor { chain ->
        calls.incrementAndGet(); beforeResponse?.invoke()
        val payload = buildJsonObject {
            put("status", "completed")
            putJsonArray("output") { addJsonObject {
                put("type", "message")
                putJsonArray("content") { addJsonObject { put("type", "output_text"); put("text", Json.encodeToString(proposal)) } }
            } }
        }.toString()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(responseCode).message("Synthetic")
            .body(payload.toResponseBody()).build()
    }.build())

    @Test fun blankEntryFillsDirectlyWithoutWritingUntilNormalSaveClosesEntry() {
        render()
        generate()
        compose.onNodeWithTag("ai-entry-description").assertDoesNotExist()
        compose.onNodeWithTag("undo-ai-entry").assertExists()
        compose.onNodeWithTag("entry-title").performScrollTo().assertTextContains("午餐")
        compose.onNodeWithTag("entry-amount").assertTextContains("120.50")
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().assertTextContains("玉山信用卡", substring = true)
        assertTrue(saved.isEmpty())
        compose.captureValidation("ai-entry-applied")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle {
            assertEquals(1, saved.size); assertFalse(visible)
            val tx = saved.single()
            assertEquals(12050L, tx.amountMinor); assertEquals("meal", tx.categoryId); assertEquals("card", tx.fromAccountId)
            assertEquals("2026-11-05", tx.date); assertEquals(TransactionType.EXPENSE, tx.type)
        }
    }

    @Test fun replacingSplitDraftRequiresConfirmationAndCancellingKeepsAllOriginalFields() {
        val seed = Transaction("seed", "2026-10-01", TransactionType.EXPENSE, "原草稿", 100_00, "cash", note = "保留備註",
            splits = listOf(TransactionSplit("a", "meal", 60_00, "餐點"), TransactionSplit("b", "drink", 40_00, "飲料")))
        render(seed)
        generate()
        compose.onNodeWithTag("cancel-apply-ai").performClick()
        compose.onNodeWithTag("entry-title").performScrollTo().assertTextContains("原草稿")
        compose.onNodeWithTag("entry-amount").assertTextContains("100")
        compose.onNodeWithTag("split-category").assertIsSelected()
        compose.onNodeWithTag("entry-note").performScrollTo().assertTextContains("保留備註")
        compose.onNodeWithTag("entry-date").performScrollTo().assert(hasAnyDescendant(hasText("2026-10-01")))
        assertTrue(saved.isEmpty())
        generate()
        compose.captureValidation("ai-entry-overwrite")
        compose.onNodeWithTag("confirm-apply-ai").performClick()
        compose.onNodeWithTag("split-category").performScrollTo().assertIsNotSelected()
        compose.onNodeWithTag("entry-note").assertDoesNotExist()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle {
            assertEquals("午餐", saved.single().title); assertTrue(saved.single().splits.isEmpty())
            assertEquals("", saved.single().note); assertEquals("2026-11-05", saved.single().date)
        }
    }

    @Test fun ambiguousAccountStaysUnselectedUntilManuallyChosen() {
        proposal = proposal.copy(accountStatus = "UNRESOLVED", accountId = "")
        render(); generate()
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().assertTextContains("請選擇")
        compose.onNodeWithTag("save-transaction").performClick()
        compose.onNodeWithText("請選擇付款帳戶，也可在此新增。").performScrollTo().assertIsDisplayed()
        assertTrue(saved.isEmpty())
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().performClick()
        compose.onNodeWithTag("account-option-cash").performClick()
        compose.onNodeWithTag("save-transaction").performClick()
        compose.runOnIdle { assertEquals("cash", saved.single().fromAccountId) }
    }

    @Test fun omittedFieldsAreLabelledAndOneTapUndoRestoresBlankEntry() {
        proposal = proposal.copy(date = "", accountStatus = "UNSPECIFIED", accountId = "", categoryId = "")
        render(); generate()
        compose.onNodeWithText("已填入 · 預設今天、預設付款帳戶").assertExists()
        compose.onNodeWithTag("undo-ai-entry").performClick()
        compose.onNodeWithTag("entry-title").performScrollTo().assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
        assertEquals(1, calls.get()); assertTrue(saved.isEmpty())
    }

    @Test fun failedRequestDoesNotOverwriteExistingFormOrRetryAutomatically() {
        responseCode = 429
        render(); compose.onNodeWithTag("entry-amount").performTextInput("88")
        openAi(); compose.onNodeWithTag("ai-entry-description").performTextInput("昨天午餐 120，玉山信用卡")
        compose.onNodeWithTag("ai-entry-generate").performScrollTo().performClick()
        compose.waitUntil(10_000) { ai.state.value.message != null }
        compose.onNodeWithTag("ai-entry-message").performScrollTo().assertTextContains("OpenAI 額度不足", substring = true)
        compose.onNodeWithTag("ai-entry-apply").assertDoesNotExist()
        compose.onAllNodesWithContentDescription("關閉").onLast().performClick()
        compose.onNodeWithTag("entry-amount").performScrollTo().assertTextContains("88")
        assertEquals(1, calls.get()); assertTrue(saved.isEmpty())
    }

    @Test fun sameTitleShortcutMovesFirstButNameChipDoesNotChangeAccountOrCategory() {
        render()
        compose.onNodeWithContentDescription("填入常用名稱 飲料").performScrollTo().performClick()
        compose.onNodeWithTag("entry-title").assertTextContains("飲料")
        compose.onNodeWithContentDescription("付款帳戶").performScrollTo().assertTextContains("玉山信用卡", substring = true)
        compose.onNodeWithContentDescription("分類").performScrollTo().assertTextContains("選擇大小分類").performClick()
        compose.onNodeWithTag("recent-category-drink").assertIsDisplayed()
        compose.onNodeWithTag("recent-categories").performScrollToIndex(0)
        val first = compose.onNodeWithTag("recent-category-drink").fetchSemanticsNode().boundsInRoot
        assertTrue(first.left >= 0)
        compose.captureValidation("title-category-shortcuts")
        compose.onNodeWithTag("recent-category-drink").performClick()
        compose.onNodeWithContentDescription("分類").assertTextContains("飲食 / 飲料")
        assertEquals(0, calls.get()); assertTrue(saved.isEmpty())
    }

    @Test fun explicitlyRememberedTitleAppliesOfflineAndCanBeForgotten() {
        val rules = context.getSharedPreferences("entry_title_categories", Context.MODE_PRIVATE)
        val before = rules.getString("指定午餐", null)
        try {
            rules.edit().remove("指定午餐").commit()
            render()
            compose.onNodeWithTag("entry-amount").performTextInput("85")
            // Finish text input before targeting the picker. Its position changes with IME insets.
            compose.onNodeWithTag("entry-title").performTextInput("指定午餐")
            compose.onNodeWithTag("entry-title").performImeAction()
            compose.onNodeWithTag("entry-title").assertIsNotFocused()
            if (android.os.Build.VERSION.SDK_INT >= 30) compose.waitUntil(10_000) {
                var shown = false
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    shown = android.view.inspector.WindowInspector.getGlobalWindowViews().any {
                        it.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true
                    }
                }
                !shown
            }
            compose.onNodeWithContentDescription("分類").performScrollTo().assertIsDisplayed().performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("recent-categories").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("recent-categories").performScrollToNode(hasTestTag("recent-category-meal"))
            compose.onNodeWithTag("recent-category-meal").performClick()
            compose.onNodeWithTag("remember-title-category").performScrollTo().performClick()
            compose.runOnIdle { assertNull(rules.getString("指定午餐", null)) }
            compose.onNodeWithTag("save-transaction").performClick()
            compose.runOnIdle {
                assertFalse(visible)
                assertEquals("meal", rules.getString("指定午餐", null))
                visible = true
            }
            compose.onNodeWithTag("entry-amount").performTextInput("90")
            compose.onNodeWithTag("entry-title").performScrollTo().performTextInput("指定午餐")
            compose.onNodeWithContentDescription("分類").performScrollTo().assertTextContains("飲食 / 餐飲")
            compose.onNodeWithTag("remember-title-category").performScrollTo().performClick()
            compose.runOnIdle { assertEquals("meal", rules.getString("指定午餐", null)) }
            compose.onNodeWithTag("save-transaction").performClick()
            compose.runOnIdle {
                assertNull(rules.getString("指定午餐", null))
                assertEquals(listOf(8_500L, 9_000L), saved.map { it.amountMinor })
            }
            assertEquals(0, calls.get())
        } finally { rules.edit().putString("指定午餐", before).commit() }
    }

    @Test fun withoutKeyOffersSettingsAndKeepsDescriptionWhenReturning() {
        credentials.clear(); ai.reset()
        render(); openAi()
        compose.onNodeWithTag("ai-entry-description").performTextInput("昨天午餐 120")
        compose.onNodeWithTag("ai-entry-generate").assertDoesNotExist()
        compose.onNodeWithTag("ai-entry-settings").performScrollTo().performClick()
        compose.onNodeWithTag("ai-key").assertExists()
        compose.onAllNodesWithContentDescription("關閉").onLast().performClick()
        compose.onNodeWithTag("ai-entry-description").assertTextContains("昨天午餐 120")
        assertEquals(0, calls.get()); assertTrue(saved.isEmpty())
    }

    @Test fun cancelledOldRequestCannotOverwriteNewRequestWithItsLateFailure() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        ai = AiViewModel(context as Application, client {
            if (calls.get() == 1) { entered.countDown(); check(release.await(10, TimeUnit.SECONDS)); throw IOException("Synthetic old failure") }
        })
        try {
            compose.runOnIdle { ai.draft(fixture, "舊描述", today()) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            compose.runOnIdle { ai.reset(); ai.draft(fixture, "新描述", today()) }
            compose.waitUntil(10_000) { ai.state.value.entryDraft != null }
            release.countDown()
            Thread.sleep(300)
            compose.waitForIdle()
            assertEquals("午餐", ai.state.value.entryDraft?.title); assertNull(ai.state.value.message)
        } finally { release.countDown() }
    }

    @Test fun simpleEntryNeedsNoApiKeyOrNetworkAndStillNeedsSave() {
        credentials.clear(); ai.reset()
        render(); openAi()
        compose.onNodeWithTag("ai-entry-description").performTextInput("午餐 120")
        compose.onNodeWithTag("ai-entry-generate").performScrollTo().performClick()
        compose.onNodeWithTag("entry-title").performScrollTo().assertTextContains("午餐")
        compose.onNodeWithTag("entry-amount").assertTextContains("120")
        assertEquals(0, calls.get()); assertTrue(saved.isEmpty())
    }

    @Test fun inlineShortcutUsesExplicitCategoryAndKeepsPaymentAccount() {
        val rules = context.getSharedPreferences("entry_title_categories", Context.MODE_PRIVATE)
        rules.edit().putString("早餐店", "meal").commit()
        try {
            render()
            compose.onNodeWithTag("entry-title").performScrollTo().performTextInput("早餐店 85")
            compose.tapAfterScroll(compose.onNodeWithTag("quick-expense-fill"))
            compose.onNodeWithTag("entry-amount").assertTextContains("85")
            compose.onNodeWithTag("entry-title").assertTextContains("早餐店")
            assertTrue(saved.isEmpty())
            compose.onNodeWithTag("save-transaction").performClick()
            compose.runOnIdle {
                assertEquals(8500L, saved.single().amountMinor)
                assertEquals("meal", saved.single().categoryId)
                assertEquals("card", saved.single().fromAccountId)
                assertEquals(0, calls.get())
            }
        } finally { rules.edit().remove("早餐店").commit() }
    }

    @Test fun keyboardNextAndDoneFillOnceWithoutMovingFocusBackOrSaving() {
        render(autoKeyboard = true)
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("entry-amount") and isFocused()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("entry-amount").performImeAction()
        compose.onNodeWithTag("entry-title").assertIsFocused().performTextInput("晚餐 125")
        compose.onNodeWithTag("entry-title").performImeAction()
        compose.onNodeWithTag("entry-amount").assertTextContains("125").assertIsNotFocused()
        compose.onNodeWithTag("entry-title").assertTextContains("晚餐").assertIsNotFocused()
        compose.onNodeWithTag("quick-expense-fill").assertDoesNotExist()
        assertTrue(saved.isEmpty())
        assertEquals(0, calls.get())
    }

    private fun render(seed: Transaction? = null, autoKeyboard: Boolean = false) {
        compose.setContent { PocketFinanceTheme { Surface {
            if (visible) TransactionEditor(fixture, null, null, false, autoKeyboard, false, null, { visible = false },
                { tx, _ -> saved += tx; visible = false }, {}, {}, seed = seed, ai = ai,
                onCommitEntry = { tx, _, _, afterSave ->
                    saved += tx
                    afterSave()
                    visible = false
                })
        } } }
    }
    private fun openAi() {
        compose.onNodeWithTag("entry-ai").performClick()
    }
    private fun generate() {
        openAi(); compose.onNodeWithTag("ai-entry-description").performTextInput("昨天午餐 120.50，玉山信用卡")
        compose.onNodeWithTag("ai-entry-generate").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("ai-entry-description").fetchSemanticsNodes().isEmpty() }
    }
}
