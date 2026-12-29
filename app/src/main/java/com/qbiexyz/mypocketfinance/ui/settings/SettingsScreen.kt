package com.qbiexyz.mypocketfinance.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShortText
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.AppUpdateUiState
import com.qbiexyz.mypocketfinance.FinanceViewModel
import com.qbiexyz.mypocketfinance.backup.BackupHealth
import com.qbiexyz.mypocketfinance.backup.BackupContent
import com.qbiexyz.mypocketfinance.backup.LocalStatus
import com.qbiexyz.mypocketfinance.backup.FolderStatus
import com.qbiexyz.mypocketfinance.backup.CloudProgress
import com.qbiexyz.mypocketfinance.backup.CloudTask
import com.qbiexyz.mypocketfinance.backup.hasLedger
import com.qbiexyz.mypocketfinance.backup.BackupCrypto
import com.qbiexyz.mypocketfinance.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import com.qbiexyz.mypocketfinance.backup.BackupFileInfo
import com.qbiexyz.mypocketfinance.backup.DailyBackupSchedule
import java.util.Locale

// Keep GITHUB solely to deserialize the previous release's saved navigation state.
private enum class SettingsPage(val title: String) {
    HOME("設定"), CLOUD("pCloud 備份與還原"), FILES("檔案匯入與匯出"),
    PRIVACY("隱私與帳本資訊"), UPDATE("關於與版本更新"), GITHUB("pCloud 備份與還原")
}

@Composable
internal fun SettingsScreen(
    snapshot: LedgerSnapshot, health: BackupHealth, backupFiles: List<String>, busy: Boolean,
    connected: Boolean, dailyEnabled: Boolean,
    onCategories: () -> Unit, onFavorites: () -> Unit, onQuickNames: () -> Unit, onTrash: () -> Unit,
    appUpdate: AppUpdateUiState, onCheckUpdate: () -> Unit, onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit, onImport: () -> Unit, onConnect: (String, String) -> Unit, onSetup: () -> Unit,
    onDisable: () -> Unit, onBackup: () -> Unit, onListBackups: () -> Unit,
    onRemoteRestore: (String) -> Unit, onLocalRestore: () -> Unit, onDisconnect: () -> Unit,
    onListLocalSafety: () -> Unit,
    backupDetails: Map<String, BackupFileInfo> = emptyMap(),
    backupTimeMinutes: Int = DailyBackupSchedule.DEFAULT_MINUTE,
    onBackupTime: (Int, Int) -> Unit = { _, _ -> },
    autoEntryKeyboard: Boolean = true,
    onAutoEntryKeyboard: (Boolean) -> Unit = {},
    onAiSettings: () -> Unit = {}, backupAttentionRequest: Int = 0,
    thresholdMinor: Long = CashForecast.DEFAULT_THRESHOLD_MINOR,
    onThreshold: (Long) -> Unit = {},
    localStatus: LocalStatus = LocalStatus(), localSaving: Boolean = false, onSaveLocal: () -> Unit = {},
    onLocalVersion: (String) -> Unit = {}, cloudJob: String? = null, publicClientConfigured: Boolean = false,
    folder: FolderStatus = FolderStatus(), savingZip: Boolean = false, transfer: CloudProgress? = null,
    onPickFolder: () -> Unit = {}, onSaveZip: () -> Unit = {}, onLatestZip: () -> Unit = {},
    onPickZip: () -> Unit = {}, onForgetFolder: () -> Unit = {}, onTestBackup: () -> Unit = {},
    restoreRequest: Int = 0
) {
    val cloudBusy = busy || cloudJob != null || transfer != null
    val linked = connected && !health.reconnect
    val cloudLedger = health.cloudLedger
    val pending = if (!linked || cloudLedger == null) null else key(snapshot, cloudLedger) {
        produceState<Boolean?>(null) {
            value = withContext(Dispatchers.Default) { BackupContent.ledgerDigest(snapshot) != cloudLedger }
        }.value
    }
    val dailyTime = "%02d:%02d".format(Locale.ROOT, backupTimeMinutes / 60, backupTimeMinutes % 60)
    val cloudInfo = when {
        health.reconnect -> "授權失效，請重新連線"
        !connected -> "尚未連線"
        dailyEnabled -> "ZIP 與 Excel · 未加密 · 每日 $dailyTime"
        else -> "ZIP 與 Excel · 未加密 · 僅手動備份"
    }
    val homeScroll = rememberLazyListState()
    val cloudScroll = rememberLazyListState()
    val filesScroll = rememberLazyListState()
    var page by rememberSaveable { mutableStateOf(SettingsPage.HOME) }
    var consumedAttention by rememberSaveable { mutableIntStateOf(0) }
    var consumedRestore by rememberSaveable { mutableIntStateOf(0) }
    var chooseRestore by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(restoreRequest) {
        if (restoreRequest > 0 && consumedRestore != restoreRequest) {
            consumedRestore = restoreRequest
            page = SettingsPage.HOME
            chooseRestore = true
            homeScroll.scrollToItem(0)
        }
    }
    LaunchedEffect(backupAttentionRequest) {
        if (backupAttentionRequest > 0 && consumedAttention != backupAttentionRequest) {
            consumedAttention = backupAttentionRequest
            page = SettingsPage.HOME
            homeScroll.scrollToItem(0)
        }
    }
    BackHandler(enabled = page != SettingsPage.HOME) { page = SettingsPage.HOME }
    var defaults by rememberSaveable { mutableStateOf(false) }
    var timeDialog by rememberSaveable { mutableStateOf(false) }
    var authorize by rememberSaveable { mutableStateOf(false) }
    var forget by rememberSaveable { mutableStateOf(false) }
    var disconnect by rememberSaveable { mutableStateOf(false) }
    if (defaults) AccountDefaultsSheet(snapshot, thresholdMinor, { defaults = false }, onThreshold)
    if (timeDialog) BackupTimeDialog(backupTimeMinutes, { timeDialog = false }) { hour, minute ->
        timeDialog = false
        onBackupTime(hour, minute)
    }
    if (chooseRestore) RestoreSourceDialog(
        linked, cloudBusy, busy || savingZip, busy || localSaving, folder.folder != null,
        close = { chooseRestore = false },
        cloud = {
            chooseRestore = false
            page = SettingsPage.CLOUD
            if (linked) {
                cloudScroll.requestScrollToItem(2)
                onListBackups()
            } else {
                cloudScroll.requestScrollToItem(0)
                authorize = true
            }
        },
        pick = { chooseRestore = false; onPickZip() },
        latest = { chooseRestore = false; onLatestZip() },
        local = {
            chooseRestore = false
            page = SettingsPage.FILES
            filesScroll.requestScrollToItem(1)
        }
    )
    if (authorize) PCloudConnectionDialog(publicClientConfigured, health.clientId, health.directory, { authorize = false }) { id, folderName ->
        authorize = false
        onConnect(id, folderName)
    }
    if (forget) AlertDialog(onDismissRequest = { forget = false },
        title = { Text("取消記住資料夾？") },
        text = { Text("已另存的 ZIP 仍留在手機上。下次另存時需重新選擇資料夾。") },
        confirmButton = { TextButton(enabled = !savingZip && !busy, onClick = { forget = false; onForgetFolder() }) { Text("取消記住") } },
        dismissButton = { TextButton(onClick = { forget = false }) { Text("返回") } })
    if (disconnect) AlertDialog(onDismissRequest = { disconnect = false },
        title = { Text("中斷 pCloud 連線？") },
        text = { Text("將清除本機連線資訊並停用每日雲端備份。pCloud 上的檔案與手機內的帳本都會保留。") },
        confirmButton = { TextButton(enabled = !cloudBusy, onClick = { disconnect = false; onDisconnect() },
            modifier = Modifier.testTag("confirm-disconnect")) { Text("中斷連線", color = Coral) } },
        dismissButton = { TextButton(onClick = { disconnect = false }) { Text("取消") } })

    Column(Modifier.fillMaxSize().financePageMotion(page.ordinal)) {
        if (page != SettingsPage.HOME) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { page = SettingsPage.HOME }, modifier = Modifier.testTag("settings-back")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回設定")
                }
                Text(page.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        }
        val padding = PaddingValues(18.dp, 16.dp, 18.dp, 96.dp)
        val spacing = Arrangement.spacedBy(16.dp)
        when (page) {
            SettingsPage.HOME -> LazyColumn(
                state = homeScroll, modifier = Modifier.weight(1f).testTag("settings-list"),
                contentPadding = padding, verticalArrangement = spacing
            ) {
                item { PageHeading("設定") }
                item {
                    SettingsPanel {
                        SettingsRow(Icons.Default.CloudQueue, "pCloud 備份與還原", cloudInfo,
                            { page = SettingsPage.CLOUD }, modifier = Modifier.testTag("settings-open-cloud"))
                        CloudSummary(health, linked, pending, transfer, cloudJob)
                        if (linked && transfer == null) health.lastCheck?.let { SettingsHint(it) }
                        BackupActions(linked, cloudBusy, health, transfer?.step != null, onBackup,
                            { authorize = true }, { chooseRestore = true }, folder, busy, savingZip, onPickFolder, onSaveZip)
                        SettingsRow(Icons.Default.FolderOpen, "檔案匯入與匯出",
                            localStatus.files.firstOrNull()?.let { "App 內自動備份 · ${it.label}" } ?: "手機 ZIP、本機版本與舊版還原",
                            { page = SettingsPage.FILES }, modifier = Modifier.testTag("settings-open-files"))
                        localStatus.error?.let { Text(it, color = Coral, style = MaterialTheme.typography.bodySmall) }
                        folder.warning?.let { Text(it, color = Caution, style = MaterialTheme.typography.bodySmall) }
                    }
                }
                item {
                    SettingsGroup("帳本管理") {
                        SettingsRow(Icons.Default.Bookmarks, "常用項目", "帶入帳戶、分類與金額", onFavorites, !busy)
                        SettingsRow(Icons.AutoMirrored.Filled.ShortText, "常用名稱", "帶入名稱與記住的分類、付款帳戶", onQuickNames, !busy)
                        SettingsRow(Icons.Default.Category, "大小分類", null, onCategories, !busy)
                        SettingsRow(Icons.Default.DeleteOutline, "垃圾桶", "${snapshot.trash.size} 筆交易 · 保留 30 天", onTrash, !busy)
                    }
                }
                item {
                    SettingsGroup("記帳偏好") {
                        SettingsRow(Icons.Default.AccountBalanceWallet, "預設帳戶與交割提醒",
                            "安全餘額 NT$ ${moneyFormatter()(thresholdMinor)}", { defaults = true },
                            modifier = Modifier.testTag("settings-account-defaults"))
                        SettingsSwitch(Icons.Default.Keyboard, "自動開啟數字鍵盤", "適用新記帳和桌面小工具",
                            autoEntryKeyboard, true, "settings-auto-keyboard", onAutoEntryKeyboard)
                    }
                }
                item {
                    SettingsGroup("資料與應用程式") {
                        SettingsRow(Icons.Default.AutoAwesome, "AI 設定", "OpenAI 金鑰、模型與連線測試",
                            onAiSettings, modifier = Modifier.testTag("settings-ai"))
                        SettingsRow(Icons.Default.PrivacyTip, "隱私與帳本資訊", null, { page = SettingsPage.PRIVACY },
                            modifier = Modifier.testTag("settings-privacy"))
                        SettingsRow(Icons.Default.SystemUpdate, "關於與版本更新",
                            appUpdate.release?.let { "可更新至 ${it.version}" } ?: "目前版本 ${appUpdate.currentVersion}",
                            { page = SettingsPage.UPDATE }, modifier = Modifier.testTag("settings-update"))
                    }
                }
            }
            SettingsPage.CLOUD, SettingsPage.GITHUB -> LazyColumn(
                state = cloudScroll, modifier = Modifier.weight(1f).testTag("settings-cloud-list"),
                contentPadding = padding, verticalArrangement = spacing
            ) {
                item {
                    SettingsPanel {
                        CloudConnection(health, linked, cloudBusy, transfer?.step != null,
                            onBackup, { authorize = true }, { disconnect = true })
                        CloudSummary(health, linked, pending, transfer, cloudJob, detailed = true)
                        if (linked) {
                            val today = rememberLedgerToday().toString()
                            val latest = remember(snapshot.transactions, today) {
                                snapshot.transactions.asSequence().map { it.date }.filter { it <= today }.maxOrNull()
                            }
                            SettingsHint("本機最近交易日 · " + (latest?.toString() ?: "尚無已入帳交易"))
                            health.lastCheck?.let { SettingsHint(it) }
                        }
                    }
                }
                item {
                    SettingsGroup("自動備份") {
                        SettingsSwitch(Icons.Default.CloudSync, "每日檢查", if (linked) "帳本異動時更新 ZIP 和 Excel" else "請先連線 pCloud",
                            dailyEnabled && linked, linked && !cloudBusy,
                            if (dailyEnabled && linked) "settings-daily-disable" else "settings-daily-setup",
                            { if (it) onSetup() else onDisable() })
                        val next = health.nextCheck?.takeIf { linked && dailyEnabled }
                        SettingsRow(Icons.Default.Schedule, "每日備份時間 · $dailyTime",
                            if (next != null) "下次預計 $next（手機當地時間）" else "依手機當地時間",
                            { timeDialog = true }, !cloudBusy, Modifier.testTag("settings-backup-time"))
                        BackupRules()
                    }
                }
                item {
                    SettingsPanel {
                        SectionTitle("還原 pCloud 版本")
                        SettingsHint("依台北時間排列。選取 ZIP 後先驗證並預覽，確認後才會替換帳本。")
                        OutlinedButton(onClick = onListBackups, enabled = !cloudBusy && linked,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings-list-backups")) {
                            Text(when (transfer?.task) {
                                CloudTask.LIST -> "正在讀取版本…"
                                CloudTask.RESTORE -> "正在下載並驗證帳本…"
                                else -> "讀取版本"
                            })
                        }
                    }
                }
                if (linked) items(backupFiles.filterNot { it == FinanceViewModel.LOCAL_SAFETY }, key = { it }) { path ->
                    CloudVersion(path, backupDetails[path], !cloudBusy) { onRemoteRestore(path) }
                }
                item { CloudDiagnostics(health, linked, cloudBusy, onTestBackup) }
            }
            SettingsPage.FILES -> LazyColumn(
                state = filesScroll, modifier = Modifier.weight(1f).testTag("settings-files-list"),
                contentPadding = padding, verticalArrangement = spacing
            ) {
                item {
                    PhoneZipPanel(folder, busy || savingZip, onPickFolder, onSaveZip, onLatestZip, onPickZip, { forget = true })
                }
                item {
                    SettingsGroup("App 內自動備份") {
                        SettingsHint("帳本異動後加密保存。移除 App 或清除資料時會一併刪除，換機前請先另存 ZIP。")
                        localStatus.error?.let { Text(it, color = Coral) }
                        if (localStatus.files.isEmpty()) SettingsHint("尚無本機版本")
                        OutlinedButton(onClick = onSaveLocal, enabled = !busy && !localSaving,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("save-local")) {
                            Text(if (localSaving) "保存中…" else "立即保存")
                        }
                        localStatus.files.forEach { version ->
                            SettingsRow(Icons.Default.History, version.label, backupSize(version.bytes),
                                { onLocalVersion(version.name) }, !busy && !localSaving, Modifier.testTag("local-version-${version.name}"))
                        }
                    }
                }
                item {
                    SettingsGroup("匯入與相容性") {
                        val empty = !snapshot.hasLedger()
                        SettingsRow(Icons.Default.FileUpload, "首次匯入帳本",
                            if (empty) "開啟已核對的 JSON 帳本" else "僅供空白帳本匯入 JSON", onImport,
                            !busy && empty, Modifier.testTag("settings-import"))
                        SettingsRow(Icons.Default.Restore, "還原舊版 .mpf", "選取加密檔案並輸入復原密碼",
                            onLocalRestore, !busy, Modifier.testTag("settings-local-restore"))
                    }
                }
                item {
                    SettingsGroup("本機安全副本") {
                        SettingsHint("匯入或還原前保存的帳本，可先預覽再決定是否回復。")
                        OutlinedButton(onClick = onListLocalSafety, enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings-read-safety")) {
                            Text("讀取本機安全副本")
                        }
                        if (FinanceViewModel.LOCAL_SAFETY in backupFiles) {
                            SettingsRow(Icons.Default.History, FinanceViewModel.LOCAL_SAFETY, "預覽副本",
                                { onRemoteRestore(FinanceViewModel.LOCAL_SAFETY) }, !busy, Modifier.testTag("settings-restore-safety"))
                        }
                    }
                }
            }
            SettingsPage.UPDATE -> LazyColumn(contentPadding = padding, verticalArrangement = spacing,
                modifier = Modifier.weight(1f).testTag("settings-update-list")) {
                item { AppUpdatePanel(appUpdate, busy, onCheckUpdate, onDownloadUpdate, onInstallUpdate) }
            }
            SettingsPage.PRIVACY -> LazyColumn(contentPadding = padding, verticalArrangement = spacing,
                modifier = Modifier.weight(1f).testTag("settings-privacy-list")) {
                item {
                    SettingsGroup("這台手機") {
                        Text("${snapshot.transactions.size} 筆交易 · ${snapshot.accounts.size} 個帳戶 · ${snapshot.categories.size} 個分類")
                        LedgerCapacity(snapshot)
                        SettingsHint("帳本與自動保存的加密副本位於 App 內。手動另存的 ZIP 內含完整帳本與私人備註，請妥善保管。")
                    }
                }
                item {
                    SettingsGroup("連網功能") {
                        Text("pCloud 備份")
                        SettingsHint("授權後可上傳帳本 ZIP 與財務分析.xlsx，兩者均未加密。中斷連線後，已上傳的檔案仍會保留。")
                        Text("AI 功能")
                        SettingsHint("主動使用 AI 功能時，會將必要的輸入或帳務資料傳送至 OpenAI。")
                        Text("行情與版本更新")
                        SettingsHint("更新行情時會向報價服務查詢代號或匯率。檢查版本和下載更新時會連線至 GitHub。")
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsPanel(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(title)
        SettingsPanel(content)
    }
}

@Composable
internal fun SettingsHint(text: String) {
    Text(text, color = Muted, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun SettingsRow(
    icon: ImageVector, title: String, description: String?, onClick: () -> Unit,
    enabled: Boolean = true, modifier: Modifier = Modifier
) {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsLabel(icon, title, description, enabled)
        Icon(Icons.Default.ChevronRight, null, tint = Muted)
    }
}

@Composable
private fun SettingsSwitch(
    icon: ImageVector, title: String, description: String, checked: Boolean, enabled: Boolean,
    tag: String, onChange: (Boolean) -> Unit
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsLabel(icon, title, description, enabled)
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}

@Composable
private fun RowScope.SettingsLabel(icon: ImageVector, title: String, description: String?, enabled: Boolean) {
    Icon(icon, null, tint = if (enabled) Accent else Muted)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, fontWeight = FontWeight.Medium, color = if (enabled) MaterialTheme.colorScheme.onSurface else Muted)
        description?.let { SettingsHint(it) }
    }
}

@Composable
private fun AppUpdatePanel(
    state: AppUpdateUiState, busy: Boolean, onCheck: () -> Unit, onDownload: () -> Unit, onInstall: () -> Unit
) {
    val enabled = !busy && !state.checking && !state.downloading
    SettingsPanel {
        Text("口袋帳本", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text("目前版本 ${state.currentVersion}")
        SettingsHint("MyPocketFinance · MIT 授權 · 從 GitHub 更新")
        OutlinedButton(onClick = onCheck, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(if (state.checking) "檢查中…" else "檢查更新")
        }
        state.message?.let { SettingsHint(it) }
        state.release?.let { release ->
            HorizontalDivider()
            Text("新版本 ${release.version}", fontWeight = FontWeight.SemiBold)
            if (state.downloading) {
                LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
                SettingsHint("下載中 ${state.progress}%")
            }
            Button(onClick = if (state.ready) onInstall else onDownload, enabled = enabled,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(if (state.ready) "安裝更新" else "下載更新")
            }
            if (release.notes.isNotBlank()) Text(release.notes, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun LedgerCapacity(snapshot: LedgerSnapshot) {
    val size by produceState<Int?>(null, snapshot) {
        value = withContext(Dispatchers.Default) { LedgerJson.format.encodeToString(snapshot).toByteArray().size }
    }
    size?.let { bytes ->
        val ratio = bytes.toFloat() / BackupCrypto.MAX_PLAINTEXT_BYTES
        val warning = ratio >= .8f
        Text("帳本容量 %.2f / 8 MiB".format(Locale.ROOT, bytes / 1048576.0) +
            if (warning) " · 接近備份上限，請先確認可還原的備份" else "",
            modifier = Modifier.testTag("ledger-capacity"), color = if (warning) Caution else Muted, style = MaterialTheme.typography.bodySmall)
    }
}
