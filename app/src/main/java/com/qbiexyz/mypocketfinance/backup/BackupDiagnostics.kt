package com.qbiexyz.mypocketfinance.backup

import android.content.SharedPreferences
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import java.net.SocketTimeoutException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** WorkManager and the activity may have separate managers in this process. */
internal fun SharedPreferences.backupChanges() = callbackFlow {
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
    registerOnSharedPreferenceChangeListener(listener)
    trySend(Unit)
    awaitClose { unregisterOnSharedPreferenceChangeListener(listener) }
}.conflate()

internal enum class CloudTask(val label: String) {
    CONNECT("測試連線"), SETUP("啟用每日備份"), MANUAL("手動備份"), DAILY("每日檢查"),
    PROBE("測試備份"), LIST("讀取版本"), RESTORE("下載備份")
}

// A file can require many requests, e.g. list, upload, verify, move and verify again.
// Never infer the user's progress from the latest HTTP operation.
internal enum class BackupStep { CHECK, ZIP, ZIP_VERIFIED, WORKBOOK, BOTH_VERIFIED }

internal data class CloudProgress(
    val task: CloudTask, val stage: CloudStage?, val attempt: Int, val started: Long,
    val step: BackupStep? = null
)

/**
 * One trace per serialized operation. Only fixed labels, timings and HTTP status
 * codes are recorded. No server response, URL, exception text or ledger data.
 */
internal class BackupDiagnostics(private val task: CloudTask) {
    private val started = SystemClock.elapsedRealtime()
    private val stages = ArrayDeque<String>()
    private var latest: CloudEvent? = null
    private var step: BackupStep? = null
    var cleanupFailed = false

    fun begin(next: BackupStep) {
        step = next
        active.value = CloudProgress(task, null, 1, started, step)
    }

    fun event(event: CloudEvent) {
        latest = event
        if (event.running) {
            active.value = CloudProgress(task, event.stage, event.attempt, started, step)
        } else {
            if (stages.size == 10) stages.removeFirst()
            val code = event.httpCode?.let { " · HTTP $it" } ?: ""
            stages.addLast("${event.stage.label} ${event.elapsedMs} ms$code")
        }
    }

    fun location(error: Exception): String {
        val code = (error as? CloudException)?.httpCode ?: latest?.httpCode?.takeIf { it >= 400 }
        return listOfNotNull(latest?.stage?.label, code?.let { "HTTP $it" }).joinToString(" · ")
    }

    fun finish(prefs: SharedPreferences, now: Instant, zone: ZoneId, failure: Throwable?) {
        active.value = null
        if (latest == null && task != CloudTask.PROBE) return
        val stamp = formatter.withZone(zone).format(now)
        val result = when {
            failure is CancellationException -> "已中斷"
            failure is SocketTimeoutException -> "逾時"
            failure != null -> "未完成"
            cleanupFailed -> "已備份，清理未完成"
            else -> "完成"
        }
        val elapsed = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0)
        val phase = if (failure != null) " · ${latest?.stage?.label ?: "尚未連線"}" else ""
        val summary = "$stamp  ${task.label}$result$phase · $elapsed ms"
        val detail = stages.joinToString(" → ")
        val existing = prefs.getString(LOG, null).orEmpty().lineSequence().filter { it.isNotBlank() }.take(4)
        val edit = prefs.edit().putString(LOG, (sequenceOf("$summary｜$detail") + existing).joinToString("\n"))
        if (task == CloudTask.PROBE) {
            edit.putString(PROBE, summary).putBoolean(PROBE_OK, failure == null)
        }
        edit.apply()
    }

    companion object {
        const val LOG = "dav_log_v1"
        const val PROBE = "dav_probe"
        const val PROBE_OK = "dav_probe_ok"
        private val formatter = DateTimeFormatter.ofPattern("MM/dd HH:mm:ss")
        private val active = MutableStateFlow<CloudProgress?>(null)
        val progress = active.asStateFlow()
    }
}
