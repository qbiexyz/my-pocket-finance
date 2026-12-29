package com.qbiexyz.mypocketfinance.ui

import android.os.SystemClock
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.qbiexyz.mypocketfinance.backup.*
import kotlinx.coroutines.delay

internal enum class CopyState { NOT_YET, WORKING, VERIFIED, RETRY, WAITING }
internal data class CopyStatus(val state: CopyState, val text: String)

internal fun BackupHealth.zipStatus(step: BackupStep?): CopyStatus = when (step) {
    BackupStep.CHECK -> CopyStatus(CopyState.WORKING, "檢查帳本")
    BackupStep.ZIP -> CopyStatus(CopyState.WORKING, "上傳與驗證中")
    BackupStep.ZIP_VERIFIED, BackupStep.WORKBOOK, BackupStep.BOTH_VERIFIED -> CopyStatus(CopyState.VERIFIED, "已驗證")
    null -> when {
        alerts.any { it.issue == BackupIssue.ZIP } -> CopyStatus(CopyState.RETRY, zipTime?.let { "上次 $it" } ?: "備份未完成")
        zipTime != null -> CopyStatus(CopyState.VERIFIED, zipTime)
        else -> CopyStatus(CopyState.NOT_YET, "尚未備份")
    }
}

internal fun BackupHealth.workbookStatus(step: BackupStep?): CopyStatus = when (step) {
    BackupStep.CHECK, BackupStep.ZIP, BackupStep.ZIP_VERIFIED -> CopyStatus(CopyState.WAITING, "等待帳本確認")
    BackupStep.WORKBOOK -> CopyStatus(CopyState.WORKING, "更新與驗證中")
    BackupStep.BOTH_VERIFIED -> CopyStatus(CopyState.VERIFIED, "已驗證")
    null -> when {
        excelError != null -> CopyStatus(CopyState.RETRY, "待重試")
        excelBehind -> CopyStatus(CopyState.RETRY, "待更新")
        excelTime != null -> CopyStatus(CopyState.VERIFIED, "上次驗證 $excelTime")
        else -> CopyStatus(CopyState.NOT_YET, "尚未更新")
    }
}

@Composable
internal fun CloudSummary(
    health: BackupHealth, linked: Boolean, pending: Boolean?, transfer: CloudProgress?, job: String?,
    detailed: Boolean = false
) {
    val step = transfer?.step
    Column(Modifier.fillMaxWidth().animateContentSize(tween(160)), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (linked) {
            CopyRow("帳本 ZIP", health.zipStatus(step), "settings-backup-summary")
            CopyRow("財務分析.xlsx", health.workbookStatus(step), "settings-workbook-summary")
        }
        if (step == null) {
            if (pending == true) Text("帳本有新異動，尚未上傳", color = Caution, style = MaterialTheme.typography.bodySmall)
            if (linked && detailed && health.cloudLedger != null && health.zipStatus(null).state == CopyState.VERIFIED) {
                if (pending == false) SettingsHint("帳務與上次驗證的 ZIP 相同，不含自動行情變化")
                if (pending == null) SettingsHint("正在比對本機帳務…")
            }
            if (health.alerts.isNotEmpty()) {
                val partial = linked && health.excelError != null && pending != true &&
                    health.zipStatus(null).state == CopyState.VERIFIED
                val messages = health.alerts.joinToString("\n") {
                    if (!detailed && partial && it.issue == BackupIssue.EXCEL) "帳本 ZIP 已驗證，可供還原。Excel 尚未更新。"
                    else it.message
                }
                Text(messages, color = if (health.needsAttention && !partial) Coral else Caution,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("settings-backup-alerts").semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        if (transfer != null || job != null) TransferProgress(transfer, job)
    }
}

@Composable
private fun CopyRow(label: String, status: CopyStatus, tag: String) {
    val tone = when (status.state) {
        CopyState.WORKING -> Accent
        CopyState.RETRY -> Caution
        CopyState.VERIFIED -> Mint
        else -> Muted
    }
    AdaptivePair(first = { slot ->
        Row(slot, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (status.state) {
                CopyState.WORKING -> CircularProgressIndicator(Modifier.size(18.dp), color = tone, strokeWidth = 2.dp)
                CopyState.RETRY -> Icon(Icons.Default.ErrorOutline, null, Modifier.size(18.dp), tint = tone)
                CopyState.VERIFIED -> Icon(Icons.Default.CheckCircle, "驗證成功", Modifier.size(18.dp), tint = tone)
                else -> Icon(Icons.Default.Schedule, null, Modifier.size(18.dp), tint = tone)
            }
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
    }, second = { slot ->
        Text(status.text, modifier = slot.testTag(tag), color = tone,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"))
    })
}

@Composable
private fun TransferProgress(transfer: CloudProgress?, job: String?) {
    val started = transfer?.started
    val seconds by produceState(0L, started) {
        if (started != null) while (true) {
            value = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0) / 1000
            delay(1000)
        }
    }
    val message = if (transfer == null) job.orEmpty() else {
        val attempt = if (transfer.attempt > 1) "（第 ${transfer.attempt} 次）" else ""
        val stage = transfer.stage?.takeIf { transfer.step == null }?.let { " · ${it.label}" }.orEmpty()
        "${transfer.task.label}$stage$attempt · $seconds 秒"
    }
    Text(message, color = Accent, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("cloud-progress"))
    if (transfer?.step == null) LinearProgressIndicator(Modifier.fillMaxWidth())
}
