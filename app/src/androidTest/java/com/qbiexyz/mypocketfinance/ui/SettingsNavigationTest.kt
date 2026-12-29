package com.qbiexyz.mypocketfinance.ui

import android.view.KeyEvent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.qbiexyz.mypocketfinance.AppUpdateUiState
import com.qbiexyz.mypocketfinance.FinanceViewModel
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.backup.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Settings callbacks and synthetic screenshots; no repository, token or cloud requests. */
@RunWith(AndroidJUnit4::class)
class SettingsNavigationTest {
    @get:Rule val compose = createComposeRule()
    private val snapshot = mutableStateOf(LedgerSnapshot())
    private val busy = mutableStateOf(false)
    private val connected = mutableStateOf(true)
    private val dailyEnabled = mutableStateOf(true)
    private val events = mutableListOf<String>()
    private val path = "MyPocketFinance-2026-10-19.zip"
    private val backupFiles = mutableStateOf(listOf(path))
    private val failure = "最近成功備份：2026-10-17 20:00\n網路連線失敗，恢復連線後會重試"
    private val status = mutableStateOf(BackupHealth(failure, zipTime = "2026-10-17 20:00",
        alerts = listOf(BackupAlert(BackupIssue.CONNECTION, "網路連線失敗，恢復連線後會重試"))))
    private val transfer = mutableStateOf<CloudProgress?>(null)
    private val restoreRequest = mutableStateOf(0)

    @Test fun previousSuccessDoesNotMaskANewerFailureOrSignalThatWorkInProgressHasSucceeded() {
        val latest = BackupHealth("未連線", zipTime = "2026-10-20 12:00", excelTime = "2026-10-20 12:01")
        val failed = latest.copy(alerts = listOf(BackupAlert(BackupIssue.ZIP, "未識別的錯誤")))
        assertEquals(CopyState.RETRY, failed.zipStatus(null).state)
        assertEquals("上次 2026-10-20 12:00", failed.zipStatus(null).text)
        assertEquals(CopyState.WORKING, latest.zipStatus(BackupStep.ZIP).state)
        assertEquals(CopyState.WAITING, latest.workbookStatus(BackupStep.ZIP).state)
        assertEquals(CopyState.VERIFIED, latest.zipStatus(BackupStep.WORKBOOK).state)
        assertEquals(CopyState.WORKING, latest.workbookStatus(BackupStep.WORKBOOK).state)
        assertEquals(CopyState.VERIFIED, latest.workbookStatus(BackupStep.BOTH_VERIFIED).state)
        assertEquals(CopyState.RETRY, latest.copy(excelBehind = true).workbookStatus(null).state)
        status.value = failed
        show()
        compose.onNodeWithTag("settings-backup-alerts").assertTextEquals("未識別的錯誤")
        compose.onNodeWithTag("settings-backup-now").assertTextEquals("重試備份")
        assertEquals(emptyList<String>(), events)
    }

    @Test fun partialBackupRetainsVerifiedArchiveShowsRecoveryAndBlocksDoubleSubmission() {
        status.value = BackupHealth("不解析此文字", zipTime = "2026-10-19 23:00", excelTime = "2026-10-18 23:00",
            alerts = listOf(BackupAlert(BackupIssue.EXCEL, "合成錯誤")))
        show()
        compose.onNodeWithTag("settings-backup-summary").assertTextEquals("2026-10-19 23:00")
        compose.onNodeWithTag("settings-workbook-summary").assertTextEquals("待重試")
        compose.onNodeWithTag("settings-backup-alerts").assertTextContains("可供還原", substring = true)
        compose.onNodeWithTag("settings-backup-now").assertTextEquals("重試備份").performClick()
        compose.runOnIdle {
            transfer.value = CloudProgress(CloudTask.MANUAL, CloudStage.LIST, 1, android.os.SystemClock.elapsedRealtime(),
                BackupStep.WORKBOOK)
        }
        compose.onNodeWithTag("settings-backup-summary").assertTextEquals("已驗證")
        compose.onNodeWithTag("settings-workbook-summary").assertTextEquals("更新與驗證中")
        compose.onNodeWithTag("settings-backup-now").assertIsNotEnabled()
        compose.onNodeWithTag("settings-restore").assertIsNotEnabled()
        compose.onNodeWithTag("settings-backup-alerts").assertDoesNotExist()
        compose.runOnIdle {
            transfer.value = null
            status.value = status.value.copy(excelTime = "2026-10-19 23:01", alerts = emptyList())
        }
        compose.onNodeWithTag("settings-workbook-summary").assertTextEquals("上次驗證 2026-10-19 23:01")
        compose.onNodeWithTag("settings-backup-now").assertTextEquals("立即備份").assertIsEnabled()
        assertEquals(listOf("backup"), events)
    }

    @Test fun restoreFromWelcomeIsConsumedOnceAndNeverReplacesOrUploadsWithoutConfirmation() {
        val restoration = StateRestorationTester(compose)
        restoreRequest.value = 1
        show(restoration)
        compose.onNodeWithTag("restore-source-dismiss").performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("restore-source-cloud").assertDoesNotExist()
        compose.runOnIdle { restoreRequest.value++ }
        compose.onNodeWithTag("restore-source-zip").performScrollTo().performClick()
        compose.onNodeWithTag("settings-restore").performClick()
        compose.onNodeWithTag("restore-source-cloud").performScrollTo().performClick()
        compose.onNodeWithTag("settings-cloud-list").assertExists()
        assertEquals(listOf("openZip", "list"), events)
    }

    @Test fun normalBackupDetailsCanExpandAndCollapseWithoutHidingErrorsOrCallingBackup() {
        show()
        compose.onNodeWithTag("settings-backup-status").assertDoesNotExist()
        compose.onNodeWithTag("settings-backup-summary").assertTextEquals("2026-10-17 20:00")
        compose.onNodeWithTag("settings-backup-alerts").assertIsDisplayed().assertTextEquals("網路連線失敗，恢復連線後會重試")
        openCloud()
        listItem("settings-cloud-list", hasTestTag("settings-backup-expand")).performClick()
        listItem("settings-cloud-list", hasTestTag("settings-backup-status")).assertIsDisplayed().assertTextEquals(failure)
        compose.onNodeWithTag("settings-backup-expand").performClick()
        compose.onNodeWithTag("settings-backup-status").assertDoesNotExist()
        listItem("settings-cloud-list", hasTestTag("settings-backup-alerts")).assertIsDisplayed()
        assertEquals(emptyList<String>(), events)
        screenshot("backup-collapsed")
    }

    @Test fun healthyBackupShowsOnlyRecentSuccessAndNewPendingStatusAppearsWhileCollapsed() {
        val normal = "每日 23:00（手機當地時間）\n下次預定：2026-10-21 23:00\n最近自動備份：2026-10-19 23:01\n最近手動備份：2026-10-20 12:00\n保留最近 2 個有備份的日期"
        status.value = BackupHealth(normal, zipTime = "2026-10-20 12:00", excelTime = "2026-10-20 12:01")
        show()
        compose.onNodeWithTag("settings-backup-summary").assertTextEquals("2026-10-20 12:00")
        compose.onNodeWithTag("settings-workbook-summary").assertTextEquals("上次驗證 2026-10-20 12:01")
        compose.onNodeWithTag("settings-backup-alerts").assertDoesNotExist()
        compose.onNodeWithTag("settings-backup-status").assertDoesNotExist()
        screenshot("backup-healthy")
        compose.runOnIdle { status.value = status.value.copy(alerts = listOf(BackupAlert(BackupIssue.DELAY, "待補傳：等待網路"))) }
        compose.onNodeWithTag("settings-backup-alerts").assertTextEquals("待補傳：等待網路").assertIsDisplayed()
        compose.onNodeWithTag("settings-backup-status").assertDoesNotExist()
    }

    @Test fun backupRulesExpandWithoutHidingPendingStateOrStartingBackup() {
        show()
        openCloud()
        listItem("settings-cloud-list", hasTestTag("backup-rules"))
        compose.onNodeWithText("前一個可還原日", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("backup-rules").performClick()
        compose.onNodeWithText("前一個可還原日", substring = true).assertExists()
        compose.onNodeWithTag("backup-rules").performClick()
        compose.onNodeWithText("前一個可還原日", substring = true).assertDoesNotExist()
        listItem("settings-cloud-list", hasTestTag("settings-backup-alerts")).assertTextEquals("網路連線失敗，恢復連線後會重試")
        assertEquals(emptyList<String>(), events)
    }

    @Test fun dailyTimeCanBeEditedWithoutRunningBackup() {
        show()
        openCloud()
        listItem("settings-cloud-list",hasTestTag("settings-backup-time")).performClick()
        screenshot("backup-time")
        compose.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("22")
        compose.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("30")
        compose.onNodeWithTag("save-backup-time").performClick()
        assertEquals(listOf("time:22:30"),events)
    }

    @Test fun cloudVersionShowsReadableTimestampAndSizeWhileKeepingRestoreIdentity() {
        val file = path
        backupFiles.value=listOf(file)
        show()
        openCloud()
        listItem("settings-cloud-list",hasTestTag("settings-restore-$file")).assertExists()
        compose.onNodeWithText("1.50 MiB").assertExists()
        val displayed=java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(java.time.ZoneId.of("Asia/Taipei")).format(java.time.Instant.parse("2026-10-19T12:00:00Z"))
        compose.onNodeWithText(displayed).assertExists()
        screenshot("backup-versions")
        compose.onNodeWithTag("settings-restore-$file").performClick()
        assertEquals(listOf("restore:$file"),events)
    }

    @Test fun homeShowsFailureBackupAndDirectManagementAndUpdate() {
        show()
        compose.onNodeWithTag("settings-backup-summary").assertIsDisplayed().assertTextEquals("2026-10-17 20:00")
        compose.onNodeWithTag("settings-backup-alerts").assertIsDisplayed()
        compose.onNodeWithTag("settings-backup-now").assertIsEnabled().performClick()
        listItem("settings-list", hasText("大小分類", substring = false)).performClick()
        listItem("settings-list", hasText("常用項目", substring = false)).performClick()
        listItem("settings-list", hasText("常用名稱", substring = false)).performClick()
        listItem("settings-list", hasText("垃圾桶", substring = false)).performClick()
        listItem("settings-list", hasTestTag("settings-update")).performClick()
        compose.onNodeWithText("檢查更新").performClick()
        compose.onNodeWithText("目前版本 1.0.0-test").assertExists()
        assertEquals(listOf("backup", "categories", "favorites", "quickNames", "trash", "checkUpdate"), events)
        compose.onNodeWithTag("settings-connect").assertDoesNotExist()
        compose.onNodeWithTag("settings-import").assertDoesNotExist()
    }

    @Test fun twoLevelNavigationSurvivesCallbacksAndStateRestoreAndBothBackControls() {
        val restoration = StateRestorationTester(compose)
        show(restoration)
        openCloud()
        compose.onNodeWithTag("settings-backup-now").performClick()
        assertEquals(listOf("backup"), events)
        compose.runOnIdle { busy.value = true }
        compose.onNodeWithTag("settings-cloud-list").assertExists()
        compose.runOnIdle { busy.value = false }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("settings-cloud-list").assertExists()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("settings-list").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag("settings-list").assertExists()
        openFiles()
        compose.onNodeWithTag("settings-files-list").assertExists()
        compose.onNodeWithContentDescription("返回設定").performClick()
        compose.onNodeWithTag("settings-list").assertExists()
        compose.onNodeWithContentDescription("返回設定").assertDoesNotExist()
    }

    @Test fun cloudRoutesExistingActionsAndBlocksWritesWhileBusy() {
        show()
        openCloud()
        cloud("settings-daily-disable").assertIsOn().performClick()
        compose.runOnIdle { dailyEnabled.value = false }
        cloud("settings-daily-setup").assertIsOff().performClick()
        cloud("settings-list-backups").performClick()
        cloud("settings-restore-$path").performClick()
        assertEquals(listOf("disable", "setup", "list", "restore:$path"), events)
        compose.runOnIdle { busy.value = true }
        listOf("settings-restore-$path", "settings-list-backups", "settings-daily-setup",
            "settings-connect", "settings-disconnect", "settings-backup-now").forEach { cloud(it).assertIsNotEnabled() }
        compose.onNodeWithContentDescription("返回設定").performClick()
        listItem("settings-list", hasTestTag("settings-backup-now")).assertIsNotEnabled()
    }

    @Test fun disconnectRequiresConfirmation() {
        show()
        openCloud()
        cloud("settings-disconnect").performClick()
        compose.onNodeWithText("取消").performClick()
        assertEquals(emptyList<String>(), events)
        cloud("settings-disconnect").performClick()
        compose.onNodeWithTag("confirm-disconnect").performClick()
        assertEquals(listOf("disconnect"), events)
    }

    @Test fun fileImportOnlyAllowsEmptyLedgerAndBusyDisablesFileActions() {
        show()
        openFiles()
        listItem("settings-files-list", hasTestTag("settings-import")).assertIsEnabled().performClick()
        compose.onNodeWithTag("settings-export").assertDoesNotExist()
        compose.onNodeWithTag("settings-local-restore").performClick()
        assertEquals(listOf("import", "localRestore"), events)
        val transaction = Transaction("synthetic", "2026-10-18", TransactionType.EXPENSE, "合成資料", 100, "cash", categoryId = "meal")
        val nonEmptyLedgers = listOf(
            LedgerSnapshot(accounts = listOf(Account("cash", "合成現金", AccountKind.CASH))),
            LedgerSnapshot(categories = listOf(Category("meal", "飲食", "餐飲"))),
            LedgerSnapshot(transactions = listOf(transaction)),
            LedgerSnapshot(trash = listOf(DeletedTransaction(transaction, "2026-10-18T00:00:00Z")))
        )
        nonEmptyLedgers.forEach { ledger ->
            compose.runOnIdle { snapshot.value = ledger }
            compose.onNodeWithTag("settings-import").assertIsNotEnabled()
            compose.onNodeWithTag("settings-local-restore").assertIsEnabled()
        }
        compose.runOnIdle { snapshot.value = LedgerSnapshot(); busy.value = true }
        compose.onNodeWithTag("settings-import").assertIsNotEnabled()
        compose.onNodeWithTag("settings-local-restore").assertIsNotEnabled()
        compose.runOnIdle { busy.value = false }
        compose.onNodeWithTag("settings-import").assertIsEnabled()
    }

    @Test fun manualBackupWorksWithoutDailyAndHasNoSeparateWorkbookAction() {
        connected.value = false
        dailyEnabled.value = false
        show()
        compose.onNodeWithTag("settings-backup-now").assertDoesNotExist()
        openCloud()
        cloud("settings-daily-setup").assertIsNotEnabled()
        cloud("settings-list-backups").assertIsNotEnabled()
        compose.runOnIdle { connected.value = true }
        cloud("settings-daily-setup").assertIsEnabled()
        cloud("settings-restore-$path").assertIsEnabled()
        cloud("settings-backup-now").assertIsEnabled().performClick()
        compose.onNodeWithTag("update-workbook").assertDoesNotExist()
        compose.onNodeWithContentDescription("返回設定").performClick()
        compose.onNodeWithTag("settings-backup-now").assertIsEnabled().performClick()
        assertEquals(listOf("backup", "backup"), events)
    }

    @Test fun verifiedLedgerShowsItsOwnCheckTimeAndDoesNotCountFutureDatesAsPosted() {
        val date = today().minusDays(1)
        val entry = Transaction("posted", date.toString(), TransactionType.INCOME, "退款以外的收入", 6500, toAccountId = "bank")
        snapshot.value = LedgerSnapshot(accounts = listOf(Account("bank", "銀行", AccountKind.BANK)),
            transactions = listOf(entry, entry.copy(id = "future", date = today().plusDays(2).toString())))
        status.value = BackupHealth("已驗證", zipTime = "10-19 20:00", excelTime = "10-19 20:01",
            lastCheck = "最近檢查：10-20 20:00", nextCheck = "10-21 20:00", cloudLedger = BackupContent.of(snapshot.value).ledger)
        show()
        openCloud()
        listItem("settings-cloud-list", hasText("本機最近交易日 · $date")).assertExists()
        listItem("settings-cloud-list", hasText("最近檢查：10-20 20:00")).assertExists()
        listItem("settings-cloud-list", hasText("帳務與上次驗證的 ZIP 相同", substring = true)).assertExists()
        cloud("settings-backup-time").assert(hasText("10-21 20:00", substring = true))
        compose.runOnIdle { snapshot.value = snapshot.value.copy(transactions = listOf(entry)) }
        compose.waitUntil(5000) {
            compose.onAllNodesWithText("帳本有新異動，尚未上傳").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(emptyList<String>(), events)
    }

    @Test fun changingConnectionWarnsBeforeAuthorizationAndRevertingClearsIt() {
        compose.setContent {
            PocketFinanceTheme { PCloudConnectionDialog(false, "public123", "original", {}, { _, _ -> error("No login expected") }) }
        }
        compose.onNodeWithTag("oauth-switch-warning").assertDoesNotExist()
        compose.onNodeWithTag("oauth-folder").performScrollTo().performTextReplacement("elsewhere")
        compose.onNodeWithTag("oauth-switch-warning").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("oauth-folder").performScrollTo().performTextReplacement("original")
        compose.onNodeWithTag("oauth-switch-warning").assertDoesNotExist()
        compose.onNodeWithTag("oauth-client-id").performScrollTo().performTextReplacement("other")
        compose.onNodeWithTag("oauth-switch-warning").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("oauth-authorize").assertIsNotEnabled()
    }

    @Test fun customConnectionRequiresPublicIdValidFolderAndExplicitConsent() {
        connected.value = false
        show()
        openCloud()
        cloud("settings-connect").performClick()
        compose.onNodeWithTag("oauth-consent").assertIsOff().performScrollTo().performClick()
        compose.onNodeWithTag("oauth-authorize").assertIsNotEnabled()
        compose.onNodeWithTag("oauth-client-id").performScrollTo().performTextInput("public123")
        compose.onNodeWithTag("oauth-consent").assertIsOff()
        compose.onNodeWithTag("oauth-folder").performScrollTo().performTextInput("../other")
        compose.onNodeWithTag("oauth-consent").performScrollTo().performClick()
        compose.onNodeWithTag("oauth-authorize").assertIsNotEnabled()
        compose.onNodeWithTag("oauth-folder").performScrollTo().performTextReplacement("999 example")
        compose.onNodeWithTag("oauth-authorize").assertIsNotEnabled()
        compose.onNodeWithTag("oauth-consent").performScrollTo().performClick()
        compose.onNodeWithTag("oauth-authorize").assertIsEnabled().performClick()
        assertEquals(listOf("connect:public123:999 example"), events)
    }

    @Test fun builtInClientNeedsConsentAndDoesNotSendCustomValues() {
        connected.value = false
        show(publicClientConfigured = true)
        compose.onNodeWithTag("settings-connect").performClick()
        compose.onNodeWithTag("oauth-client-id").assertDoesNotExist()
        compose.onNodeWithTag("oauth-authorize").assertIsNotEnabled()
        compose.onNodeWithTag("oauth-consent").performScrollTo().performClick()
        compose.onNodeWithTag("oauth-authorize").assertIsEnabled().performClick()
        assertEquals(listOf("connect::"), events)
    }

    @Test fun localSafetyCopyRemainsAvailableWithoutCloudAndBusyPreventsRestore() {
        connected.value = false
        backupFiles.value = listOf(path, FinanceViewModel.LOCAL_SAFETY)
        show()
        openCloud()
        compose.onNodeWithTag("settings-restore-$path").assertDoesNotExist()
        compose.onNodeWithText(FinanceViewModel.LOCAL_SAFETY, substring = false).assertDoesNotExist()
        compose.onNodeWithContentDescription("返回設定").performClick()
        openFiles()
        listItem("settings-files-list", hasTestTag("settings-read-safety")).assertIsEnabled().performClick()
        listItem("settings-files-list", hasTestTag("settings-restore-safety")).assertIsEnabled().performClick()
        assertEquals(listOf("listLocal", "restore:${FinanceViewModel.LOCAL_SAFETY}"), events)
        compose.onNodeWithTag("settings-restore-$path").assertDoesNotExist()
        compose.runOnIdle { busy.value = true }
        listItem("settings-files-list", hasTestTag("settings-read-safety")).assertIsNotEnabled()
        listItem("settings-files-list", hasTestTag("settings-restore-safety")).assertIsNotEnabled()
        compose.runOnIdle { busy.value = false; backupFiles.value = listOf(path) }
        compose.onNodeWithTag("settings-restore-safety").assertDoesNotExist()
    }

    @Test fun zipLocationIsManualAndCloudProbeNeverInvokesBackupOrRestore() {
        show()
        listItem("settings-list", hasTestTag("pick-zip-folder")).performClick()
        compose.onNodeWithTag("save-zip").assertDoesNotExist()
        compose.runOnIdle { folder.value = com.qbiexyz.mypocketfinance.backup.FolderStatus("專用測試", 1_800_000_000_000L) }
        listItem("settings-list", hasTestTag("save-zip")).performClick()
        compose.onNodeWithText("手機 ZIP · 未加密", substring = true).assertExists()
        screenshot("backup-overview")
        openCloud()
        cloud("settings-probe").performClick()
        compose.runOnIdle { busy.value = true }
        cloud("settings-probe").assertIsNotEnabled()
        compose.onNodeWithContentDescription("返回設定").performClick()
        listItem("settings-list", hasTestTag("save-zip")).assertIsNotEnabled()
        compose.runOnIdle { busy.value = false }
        openFiles()
        listItem("settings-files-list", hasTestTag("restore-latest-zip")).performClick()
        listItem("settings-files-list", hasTestTag("restore-zip")).performClick()
        listItem("settings-files-list", hasTestTag("forget-zip-folder")).performClick()
        compose.onNodeWithText("取消記住", substring = false).performClick()
        assertEquals(listOf("pick", "saveZip", "probe", "latest", "openZip", "forget"), events)
    }

    private val folder = androidx.compose.runtime.mutableStateOf(com.qbiexyz.mypocketfinance.backup.FolderStatus())

    private fun show(restoration: StateRestorationTester? = null, publicClientConfigured: Boolean = false) {
        val content: @androidx.compose.runtime.Composable () -> Unit = {
            PocketFinanceTheme {
                Surface(Modifier.fillMaxSize(), color = Ink) {
                    SettingsScreen(
                        snapshot = snapshot.value, health = status.value, backupFiles = backupFiles.value,
                        transfer = transfer.value, restoreRequest = restoreRequest.value,
                        busy = busy.value, connected = connected.value, dailyEnabled = dailyEnabled.value,
                        onCategories = { events += "categories" }, onFavorites = { events += "favorites" },
                        onQuickNames = { events += "quickNames" }, onTrash = { events += "trash" },
                        appUpdate = AppUpdateUiState("1.0.0-test"), onCheckUpdate = { events += "checkUpdate" },
                        onDownloadUpdate = { events += "download" }, onInstallUpdate = { events += "install" },
                        onImport = { events += "import" }, onConnect = { id, folder -> events += "connect:$id:$folder" },
                        publicClientConfigured = publicClientConfigured,
                        onSetup = { events += "setup" }, onDisable = { events += "disable" },
                        onBackup = { events += "backup" }, onListBackups = { events += "list" },
                        onRemoteRestore = { events += "restore:$it" }, onLocalRestore = { events += "localRestore" },
                        onDisconnect = { events += "disconnect" }, onListLocalSafety = { events += "listLocal" },
                        folder = folder.value, onPickFolder = { events += "pick" }, onSaveZip = { events += "saveZip" },
                        onTestBackup = { events += "probe" }, onLatestZip = { events += "latest" },
                        onPickZip = { events += "openZip" }, onForgetFolder = { events += "forget" },
                        backupDetails = backupFiles.value.associateWith { BackupFileInfo(it, 1572864L, java.time.Instant.parse("2026-10-19T12:00:00Z")) },
                        onBackupTime = { hour,minute -> events += "time:$hour:$minute" }
                    )
                }
            }
        }
        if (restoration == null) compose.setContent(content) else restoration.setContent(content)
    }

    private fun cloud(tag: String) = listItem("settings-cloud-list", hasTestTag(tag))
    private fun openCloud() = listItem("settings-list", hasTestTag("settings-open-cloud")).performClick()
    private fun screenshot(name: String) {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName=="com.qbiexyz.mypocketfinance.debug")
        val target=java.io.File(context.cacheDir,"validation-settings/$name.png")
        target.parentFile!!.mkdirs()
        compose.waitForIdle()
        checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()).let { image ->
            target.outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
        }
    }
    private fun openFiles() = listItem("settings-list", hasTestTag("settings-open-files")).performClick()
    private fun listItem(listTag: String, matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag(listTag).performScrollToNode(matcher)
        return compose.onNode(matcher).performScrollTo()
    }
}
