package com.qbiexyz.mypocketfinance.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.backup.*
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val taipeiTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.TAIWAN).withZone(ZoneId.of("Asia/Taipei"))

internal fun backupSize(bytes: Long?): String = when {
    bytes == null -> "大小尚未提供"
    bytes >= 1024 * 1024 -> String.format(Locale.TAIWAN, "%.2f MiB", bytes / (1024.0 * 1024))
    bytes >= 1024 -> String.format(Locale.TAIWAN, "%.1f KiB", bytes / 1024.0)
    else -> "$bytes bytes"
}

@Composable
internal fun BackupActions(
    linked: Boolean, busy: Boolean, reconnect: Boolean, onBackup: () -> Unit, onConnect: () -> Unit,
    folder: FolderStatus, zipBusy: Boolean, onPick: () -> Unit, onSaveZip: () -> Unit
) {
    val selected = folder.folder != null
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = if (linked) onBackup else onConnect, enabled = !busy,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(if (linked) "settings-backup-now" else "settings-connect")) {
            Text(if (linked) "立即備份" else if (reconnect) "重新連線" else "連線 pCloud")
        }
        OutlinedButton(onClick = if (selected) onSaveZip else onPick, enabled = !zipBusy,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(if (selected) "save-zip" else "pick-zip-folder")) {
            Text(if (selected) "另存到手機" else "選擇資料夾")
        }
    }
    if (selected) SettingsHint("手機 ZIP · 未加密 · ${lastZip(folder)}")
    else SettingsHint("手機另存為未加密 ZIP，請選擇私人資料夾。")
}

private fun lastZip(folder: FolderStatus): String = folder.savedAt?.let {
    val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.TAIWAN).withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(it))
    "上次另存 $stamp"
} ?: "尚未另存"

@Composable
internal fun PhoneZipPanel(
    folder: FolderStatus, busy: Boolean, onPick: () -> Unit, onSave: () -> Unit, onLatest: () -> Unit,
    onPickZip: () -> Unit, onForget: () -> Unit
) {
    val selected = folder.folder != null
    SettingsGroup("手機資料夾 · ZIP") {
        Text("未加密，含完整帳本與私人備註。", color = Caution, style = MaterialTheme.typography.bodyMedium)
        if (selected) {
            Text("${folder.folder} / MyPocketFinance.zip", style = MaterialTheme.typography.bodyMedium)
            SettingsHint("${lastZip(folder)} · 僅保留最新一份")
            Button(onClick = onSave, enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("save-zip")) {
                Text("另存到手機")
            }
            SettingsRow(Icons.Default.Restore, "預覽上次另存的 ZIP", null, onLatest, !busy, Modifier.testTag("restore-latest-zip"))
        } else SettingsHint("選擇私人資料夾後即可一鍵另存。每次手動另存僅保留最新一份。")
        folder.warning?.let { Text(it, color = Caution, style = MaterialTheme.typography.bodySmall) }
        SettingsRow(Icons.Default.FolderOpen, if (selected) "更換資料夾" else "選擇資料夾",
            null, onPick, !busy, Modifier.testTag("pick-zip-folder"))
        if (selected) SettingsRow(Icons.Default.FolderOff, "取消記住資料夾", "已另存的 ZIP 會保留",
            onForget, !busy, Modifier.testTag("forget-zip-folder"))
        SettingsRow(Icons.Default.Unarchive, "選擇 ZIP 還原", "免密碼，選擇後先預覽帳本", onPickZip, !busy, Modifier.testTag("restore-zip"))
    }
}

@Composable
internal fun CloudSummary(summary: BackupStatusSummary, pending: Boolean, transfer: CloudProgress?, job: String?) {
    Text(summary.summary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("settings-backup-summary"))
    if (summary.alerts.isNotEmpty()) Text(summary.alerts.joinToString("\n"), color = Coral,
        style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("settings-backup-alerts"))
    if (pending) Text("帳本有新異動，尚未上傳", color = Caution, style = MaterialTheme.typography.bodySmall)
    if (transfer == null && job == null) return
    val started = transfer?.started
    val seconds by produceState(0L, started) {
        if (started != null) while (true) {
            value = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0) / 1000
            delay(1000)
        }
    }
    val message = if (transfer == null) job.orEmpty() else {
        val attempt = if (transfer.attempt > 1) "（第 ${transfer.attempt} 次）" else ""
        "${transfer.task.label} · ${transfer.stage.label}$attempt · $seconds 秒"
    }
    Text(message, color = Accent, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("cloud-progress"))
    LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
internal fun CloudConnection(
    health: BackupHealth?, linked: Boolean, busy: Boolean, onBackup: () -> Unit,
    onConnect: () -> Unit, onDisconnect: () -> Unit
) {
    val reconnect = health?.reconnect == true
    if (linked || reconnect) {
        Text(health?.account?.takeIf { it.isNotBlank() } ?: "pCloud", fontWeight = FontWeight.SemiBold)
        SettingsHint("備份位置 · 專屬資料夾" + health?.directory?.takeIf { it.isNotBlank() }?.let { " / $it" }.orEmpty())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onConnect, enabled = !busy, modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                .testTag("settings-connect"), contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text("重新連線")
            }
            TextButton(onClick = onDisconnect, enabled = !busy, modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                .testTag("settings-disconnect")) { Text("中斷連線", color = if (busy) Muted else Coral) }
        }
    } else {
        Text("連線後即可從 pCloud 還原，不必先啟用每日備份。")
        Button(onClick = onConnect, enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings-connect")) {
            Text("連線 pCloud")
        }
    }
    if (linked) {
        Button(onClick = onBackup, enabled = !busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings-backup-now")) {
            Text("立即備份")
        }
        SettingsHint("一併更新帳本 ZIP 和財務分析.xlsx，兩者均未加密。")
    }
    HorizontalDivider()
}

@Composable
internal fun BackupRules() {
    ExpandableDetails("排程與保留規則", "backup-rules") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsHint("依台北日期保留當天最後一份 ZIP 和前一個可還原日的版本。中間沒異動就沿用前次版本。")
            SettingsHint("Excel 只保留最新一份。僅日期或行情改變時不自動更新 Excel，行情最多合併 7 天再備份至 ZIP。")
            SettingsHint("省電或離線可能延後自動備份。立即備份不會改變每日排程。")
        }
    }
}

@Composable
internal fun CloudVersion(path: String, info: BackupFileInfo?, enabled: Boolean, onPreview: () -> Unit) {
    OutlinedCard(onClick = onPreview, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("settings-restore-$path")) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.History, null, tint = Accent)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(info?.createdAt?.let(taipeiTime::format) ?: "日期不明的備份", fontWeight = FontWeight.SemiBold)
                SettingsHint(backupSize(info?.bytes))
                SettingsHint(path.substringAfterLast('/'))
            }
            Icon(Icons.Default.ChevronRight, null, tint = Muted)
        }
    }
}

@Composable
internal fun CloudDiagnostics(health: BackupHealth?, details: String, linked: Boolean, busy: Boolean, onTest: () -> Unit) {
    SettingsGroup("連線診斷") {
        if (linked) {
            OutlinedButton(onClick = onTest, enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings-probe")) { Text("測試備份") }
            SettingsHint("只使用測試檔檢查讀寫，不上傳帳本或更動排程。")
            health?.probe?.let { message ->
                Text(message, color = if (health.probePassed) Mint else Caution, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("probe-result"))
            }
        }
        if (health?.backgroundHelp == true) Text("若只有鎖屏後延遲，請檢查背景數據與省電限制。", color = Caution,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("backup-power-help"))
        ExpandableDetails("備份詳情", "settings-backup-expand") {
            Text(details, color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("settings-backup-status"))
        }
        val entries = health?.recentTransfers.orEmpty()
        if (entries.isNotEmpty()) ExpandableDetails("最近傳輸紀錄", "cloud-history") {
            entries.forEach { record ->
                Text(record.substringBefore("｜"), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                SettingsHint(record.substringAfter("｜", ""))
            }
        }
    }
}
