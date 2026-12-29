package com.qbiexyz.mypocketfinance.backup

import android.content.Context
import com.qbiexyz.mypocketfinance.data.FinancePreferences
import androidx.work.*
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.data.LedgerRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class BackupIssue { CONNECTION, RECONNECT, ZIP, EXCEL, OVERDUE, CLEANUP, DELAY }
data class BackupAlert(val issue: BackupIssue, val message: String)

data class BackupHealth(
    val details: String,
    val zipTime: String? = null,
    val excelTime: String? = null,
    val alerts: List<BackupAlert> = emptyList(),
    val excelBehind: Boolean = false,
    val lastCheck: String? = null,
    val excelSource: String? = null,
    val cloudLedger: String? = null,
    val recentTransfers: List<String> = emptyList(),
    val probe: String? = null,
    val probePassed: Boolean = false,
    val directory: String? = null,
    val account: String? = null,
    val clientId: String? = null,
    val nextCheck: String? = null
) {
    val needsAttention get() = alerts.any { it.issue != BackupIssue.DELAY }
    val reconnect get() = alerts.any { it.issue == BackupIssue.RECONNECT }
    val backgroundHelp get() = alerts.any { it.issue == BackupIssue.OVERDUE }
    val excelError get() = alerts.firstOrNull { it.issue == BackupIssue.EXCEL }?.message
    val retryBackup get() = excelBehind || alerts.any { it.issue == BackupIssue.ZIP || it.issue == BackupIssue.EXCEL }
}

class BackupManager(
    context: Context,
    private val clock: Clock = Clock.systemUTC(),
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val apiFactory: ((PCloudSession, String) -> CloudDrive)? = null
) {
    private val context = context.applicationContext
    private val credentials = PCloudCredentials(this.context)
    private val status = this.context.getSharedPreferences("native_backup_status", Context.MODE_PRIVATE)
    private val request = this.context.getSharedPreferences("oauth_request", Context.MODE_PRIVATE)
    private val redirect = "pcloud-oauth://${this.context.packageName}"

    internal fun changes() = status.backupChanges()
    internal fun archiveGeneration() = status.getString("zip_generation", null)

    // Re-evaluate age and overdue status only at the next actual boundary.
    internal fun nextStatusDelay(): Long? {
        if (!dailyEnabled()) return null
        val now = clock.instant()
        val next = DailyBackupSchedule.nextSlot(now, zone(), timeMinutes())
        val stale = staleAt()
        val boundary = if (stale > now && stale < next) stale else next
        return Duration.between(now, boundary).toMillis().coerceAtLeast(1L)
    }

    private fun staleAt(): Instant = Instant.ofEpochMilli(maxOf(status.getLong("last_check", 0),
        status.getLong("last_auto_success", 0), status.getLong("clock_since", 0))).plus(Duration.ofHours(48))

    fun connected(): Boolean = credentials.configured()
    fun dailyEnabled(): Boolean = connected() && status.getBoolean("daily_enabled", false)
    fun timeMinutes(): Int = status.getInt("clock_minute", DailyBackupSchedule.DEFAULT_MINUTE).takeIf { it in 0..1439 } ?: DailyBackupSchedule.DEFAULT_MINUTE

    suspend fun startLogin(clientId: String, directory: String): String = withContext(Dispatchers.IO) {
        operationLock.withLock {
            val id = clientId.trim().ifEmpty { com.qbiexyz.mypocketfinance.BuildConfig.PCLOUD_CLIENT_ID }
            val folder = directory.trim()
            require(id.isNotBlank()) { "請先在進階設定輸入 pCloud Client ID" }
            require(folder.length <= 128 && folder != "." && folder != ".." &&
                folder.none { it == '/' || it == '\\' || it.isISOControl() }) { "請只填寫一層子資料夾名稱" }
            val state = PCloudOAuth.newState()
            val url = PCloudOAuth.authorizeUrl(id, redirect, state)
            check(request.edit().clear().putString("state", state).putLong("created", clock.millis())
                .putString("id", id).putString("folder", folder).commit())
            url
        }
    }

    suspend fun finishLogin(callback: String) = withContext(Dispatchers.IO) {
        withCloud(CloudTask.CONNECT) { trace ->
            val state = request.getString("state", null) ?: throw CloudException("請從設定重新發起 pCloud 連線")
            if (clock.millis() - request.getLong("created", 0) !in 0L..900_000L)
                throw CloudException("授權已過期，請重新連線")
            val session = PCloudOAuth.parseCallback(callback, redirect, state)
            val id = requireNotNull(request.getString("id", null))
            val folder = requireNotNull(request.getString("folder", null))
            check(request.edit().clear().commit())
            val connection = PCloudCredentials.Connection(session, id, folder)
            drive(connection, trace).validate()
            val same = connected() && status.getString("scope", null) == scope(connection)
            val edit = status.edit()
            if (!same) {
                // Fail closed on process death between two durable writes. Never transfer a schedule to a new account.
                check(status.edit().clear().putInt("clock_minute", timeMinutes()).commit())
            }
            credentials.save(connection)
            val label = (if (session.location == 2) "EU" else "US") + " · ••••" + session.userId.toString().takeLast(4)
            check(edit.putString("account", label).putString("directory", folder).putString("client_id", id)
                .putString("scope", scope(connection)).remove("reconnect").remove("connection_error").commit())
        }
        schedule()
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        operationLock.withLock {
            check(request.edit().clear().commit())
            check(status.edit().clear().commit())
            credentials.clear()
            WorkManager.getInstance(context).cancelAllWorkByTag(CLOCK_TAG)
        }
    }

    suspend fun enableDaily() = withContext(Dispatchers.IO) {
        operationLock.withLock {
            check(connected() && !status.getBoolean("reconnect", false)) { "請先連線 pCloud" }
            val edit = status.edit().putBoolean("daily_enabled", true)
            resetClock(edit)
            check(edit.commit()) { "無法保存每日備份設定" }
        }
        schedule()
    }

    suspend fun setDailyTime(hour: Int, minute: Int) = withContext(Dispatchers.IO) {
        require(hour in 0..23 && minute in 0..59)
        operationLock.withLock {
            if (timeMinutes() != hour * 60 + minute) {
                val edit = status.edit().putInt("clock_minute", hour * 60 + minute)
                if (dailyEnabled()) resetClock(edit)
                check(edit.commit()) { "無法保存每日備份時間" }
                WorkManager.getInstance(context).cancelAllWorkByTag(CLOCK_TAG).result.get()
            }
        }
        schedule()
    }

    suspend fun rearmAfterSystemChange() = withContext(Dispatchers.IO) {
        operationLock.withLock {
            if (dailyEnabled()) {
                val edit = status.edit().putString("clock_generation", UUID.randomUUID().toString())
                if (clock.millis() < status.getLong("clock_since",0) ||
                    status.getLong("last_auto_slot",0) > DailyBackupSchedule.latestSlot(clock.instant(),zone(),timeMinutes()).toEpochMilli()) {
                    // A backwards clock/timezone change must not suppress backups until the old date catches up.
                    edit.putLong("clock_since",clock.millis()).remove("last_auto_slot")
                }
                check(edit.commit()) { "無法更新每日排程" }
                WorkManager.getInstance(context).cancelAllWorkByTag(CLOCK_TAG).result.get()
            }
        }
        schedule()
    }

    suspend fun disableDaily() = withContext(Dispatchers.IO) {
        operationLock.withLock {
            check(status.edit().putBoolean("daily_enabled", false).commit()) { "無法停用每日備份" }
            WorkManager.getInstance(context).cancelAllWorkByTag(CLOCK_TAG).result.get()
            cancelLegacy()
        }
    }

    private fun resetClock(edit: android.content.SharedPreferences.Editor) {
        edit.putLong("clock_since", clock.millis()).putString("clock_generation", UUID.randomUUID().toString()).remove("last_auto_slot")
    }
    private fun ensureClockState() = synchronized(clockMigrationLock) {
        // Upgrade keeps credentials and past successes, but starts the new calendar schedule now.
        if (dailyEnabled() && !status.contains("clock_since")) {
            val edit = status.edit()
            resetClock(edit)
            check(edit.commit()) { "無法升級每日備份排程" }
        }
    }
    private fun dueSlot(): Instant? {
        if (!dailyEnabled()) return null
        return DailyBackupSchedule.dueSlot(clock.instant(), zone(), timeMinutes(),
            Instant.ofEpochMilli(status.getLong("clock_since", clock.millis())),
            status.getLong("last_auto_slot", 0).takeIf { it > 0 }?.let(Instant::ofEpochMilli))
    }
    internal fun isDue(): Boolean = dueSlot() != null
    private fun scope(connection: PCloudCredentials.Connection): String = with(connection) {
        CloudArchiveStore.digest("${session.location}:${session.userId}:$clientId:$folder".toByteArray()).replace('/', '_')
    }

    private suspend fun drive(connection: PCloudCredentials.Connection, trace: BackupDiagnostics): CloudDrive {
        val job = currentCoroutineContext()
        return apiFactory?.invoke(connection.session, connection.folder)
            ?: PCloudApi(connection.session, connection.folder, checkActive = { job.ensureActive() }, onEvent = trace::event)
    }

    private suspend fun archive(trace: BackupDiagnostics): CloudArchiveStore {
        val connection = credentials.read()
        val scope = scope(connection)
        if (scope != status.getString("scope", null)) throw CloudException("請重新連線 pCloud", reconnect = true)
        val receipts = context.getSharedPreferences("receipts_$scope", Context.MODE_PRIVATE)
        return CloudArchiveStore(drive(connection, trace), object : ReceiptStore {
            override fun get(key: String) = receipts.getString(key, null)
            override fun put(key: String, value: String?) {
                check(receipts.edit().putString(key, value).commit()) { "無法保存驗證結果" }
            }
        })
    }

    private suspend inline fun <T> withCloud(task: CloudTask, block: (BackupDiagnostics) -> T): T =
        operationLock.withLock {
            val trace = BackupDiagnostics(task)
            var failure: Throwable? = null
            try { block(trace) }
            catch (e: Throwable) {
                if (task != CloudTask.CONNECT && e is CloudException && e.reconnect)
                    status.edit().putBoolean("reconnect", true).apply()
                failure = e
                throw e
            }
            finally {
                // Even a failed diagnostic write must not change the outcome of an upload.
                runCatching { trace.finish(status, clock.instant(), zone(), failure) }
            }
        }

    private fun BackupDiagnostics.describe(error: Exception): String =
        listOf(location(error), friendlyFailure(error)).filter { it.isNotBlank() }.joinToString(" · ")

    suspend fun probeBackup() = withContext(Dispatchers.IO) {
        withCloud(CloudTask.PROBE) { trace -> archive(trace).probe() }
    }

    fun statusText() = health().details

    /** Derive presentation and severity from the same fields. A delayed job is not a failure. */
    fun health(): BackupHealth {
        val connectionError = status.getString("connection_error", null)?.let {
            BackupAlert(BackupIssue.CONNECTION, "連線未完成：$it")
        }
        val transfers = status.getString(BackupDiagnostics.LOG, null).orEmpty().lines().filter { it.isNotBlank() }
        if (!connected()) return BackupHealth(listOfNotNull("尚未連線 pCloud", connectionError?.message).joinToString("\n"),
            alerts = listOfNotNull(connectionError), recentTransfers = transfers)
        fun time(value: Long) = if (value > 0) DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone()).format(Instant.ofEpochMilli(value)) else "尚無"
        val automatic = status.getLong("last_auto_success", 0)
        val manual = status.getLong("last_manual_success", 0)
        val recent = maxOf(automatic, manual)
        val enabled = dailyEnabled()
        val excel = status.getLong("excel_success", 0)
        val cloudLedger = status.getString("cloud_ledger", null)
        val checked = status.getLong("last_check", 0)
        val overdue = enabled && !clock.instant().isBefore(staleAt())
        val checkLabel = if (checked > 0) "最近檢查：${time(checked)}" + status.getString("check_result", "").orEmpty() else null
        val failures = buildList {
            if (status.getBoolean("reconnect", false)) add(BackupAlert(BackupIssue.RECONNECT, "請重新連線 pCloud"))
            status.getString("excel_error", null)?.let { add(BackupAlert(BackupIssue.EXCEL, "Excel 更新未完成：$it")) }
            if (!status.contains("excel_error")) status.getString("workbook_warning", null)?.let {
                add(BackupAlert(BackupIssue.EXCEL, it))
            }
            if (overdue) add(BackupAlert(BackupIssue.OVERDUE, "已超過 48 小時未完成雲端檢查，請確認排程與背景執行"))
            status.getString("last_error", null)?.let { add(BackupAlert(BackupIssue.ZIP, "備份未完成：$it")) }
            connectionError?.let { add(it) }
            status.getString("cleanup_warning", null)?.let { add(BackupAlert(BackupIssue.CLEANUP, it)) }
        }
        val delayed = if (enabled) dueSlot()?.let {
            BackupAlert(BackupIssue.DELAY, "待補傳：原預定 ${time(it.toEpochMilli())}，等待網路／系統允許")
        } else null
        val nextCheck = if (enabled) time(DailyBackupSchedule.nextSlot(clock.instant(), zone(), timeMinutes()).toEpochMilli()) else null
        val details = buildList {
            if (enabled) {
                add("每日 %02d:%02d（手機當地時間）".format(timeMinutes() / 60, timeMinutes() % 60))
                add("下次預定：$nextCheck")
                delayed?.let { add(it.message) }
            } else add("已連線 pCloud · 每日備份未啟用")
            checkLabel?.let { add(it) }
            status.getString("metrics", null)?.let { add(it) }
            add("最近自動備份：" + time(automatic))
            add("最近手動備份：" + time(manual))
            add("保留最新備份日與前一個備份日的 ZIP，Excel 只保留最新一份")
            add("最近 Excel 更新：" + time(excel))
            failures.forEach { add(it.message) }
        }
        return BackupHealth(
            details = details.joinToString("\n"), zipTime = recent.takeIf { it > 0 }?.let(::time),
            excelTime = excel.takeIf { it > 0 }?.let(::time), alerts = failures + listOfNotNull(delayed),
            lastCheck = checkLabel, excelSource = status.getString("excel_content", null),
            cloudLedger = cloudLedger, recentTransfers = transfers,
            excelBehind = cloudLedger != null && cloudLedger != status.getString("excel_ledger", null),
            probe = status.getString(BackupDiagnostics.PROBE, null), probePassed = status.getBoolean(BackupDiagnostics.PROBE_OK, false),
            directory = status.getString("directory", null), account = status.getString("account", null),
            clientId = status.getString("client_id", null), nextCheck = nextCheck
        )
    }

    suspend fun backupNow(): String = checkNotNull(backup(manual = true))
    internal suspend fun backupIfDue(expectedGeneration: String? = null): String? = backup(manual = false, expectedGeneration)

    private suspend fun backup(manual: Boolean, expectedGeneration: String? = null): String? = withContext(Dispatchers.IO) {
        withCloud(if (manual) CloudTask.MANUAL else CloudTask.DAILY) { trace ->
            if (!manual && !dailyEnabled()) return@withCloud null
            check(connected()) { "請先連線 pCloud" }
            if (expectedGeneration != null && expectedGeneration != status.getString("clock_generation", null)) return@withCloud null
            val slot = if (manual) null else (dueSlot() ?: return@withCloud null)
            var excelStep = false
            try {
                trace.begin(BackupStep.CHECK)
                val snapshot = checkedSnapshot()
                val content = BackupContent.of(snapshot)
                val store = archive(trace)
                val now = clock.instant()
                val today = now.atZone(CloudArchiveStore.zone).toLocalDate()
                val name = CloudArchiveStore.name(today)
                val previous = status.getString("last_path", null)
                val priorDay = previous?.let(CloudArchiveStore::date)
                val changed = content.ledger != status.getString("cloud_ledger", null)
                val quotes = content.quotes != status.getString("cloud_quotes", null)
                // Process death between the two commits leaves no error text. Treat a lagging
                // workbook exactly like a failed one; still check day, content and remote ownership.
                val retryExcel = status.contains("excel_error") ||
                    (!changed && content.ledger != status.getString("excel_ledger", null))
                val candidate = previous?.takeIf { !changed && priorDay != null && priorDay <= today &&
                    (!manual || (retryExcel && it == name && !quotes)) &&
                    !(quotes && priorDay.plusDays(7) <= today) }
                val inventory = candidate?.let(store::inventory)
                val reuse = inventory?.archiveIntact == true
                var workbook = inventory?.workbook
                val path = if (reuse) checkNotNull(previous) else name
                if (!reuse) {
                    trace.begin(BackupStep.ZIP)
                    store.publish(path, content.ledger + content.quotes) { LedgerZip.encode(snapshot) }
                    check(status.edit().putString("last_path", path).putString("cloud_ledger", content.ledger)
                        .putString("cloud_quotes", content.quotes).remove("last_error")
                        .putString("zip_generation", UUID.randomUUID().toString())
                        .putLong(if (manual) "last_manual_success" else "last_auto_success", clock.millis()).commit())
                }
                trace.begin(BackupStep.ZIP_VERIFIED)
                if (!reuse || status.contains("cleanup_warning")) {
                    try {
                        workbook = store.prune(path)
                        status.edit().remove("cleanup_warning").apply()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        trace.cleanupFailed = true
                        status.edit().putString("cleanup_warning", "ZIP 已驗證，舊版本待清理").apply()
                    }
                }
                if (manual || retryExcel || content.ledger != status.getString("excel_ledger", null)) {
                    excelStep = true
                    trace.begin(BackupStep.WORKBOOK)
                    val preferences = FinancePreferences(context)
                    val threshold = preferences.threshold
                    val bank = preferences.settlement(snapshot)
                    val key = content.reportKey(today, threshold, bank)
                    store.publish(CloudArchiveStore.WORKBOOK, key) {
                        AnalysisWorkbook.encode(snapshot, today, threshold, bank, now)
                    }
                    check(status.edit().putString("excel_content", key).putString("excel_ledger", content.ledger)
                        .putLong("excel_success", clock.millis()).remove("excel_error").remove("workbook_warning").commit())
                    trace.begin(BackupStep.BOTH_VERIFIED)
                    excelStep = false
                } else if (workbook != null) {
                    val warning = when (workbook) {
                        CloudArchiveStore.WorkbookState.MISSING -> "找不到財務分析.xlsx，點「立即備份」重新產生。ZIP 仍可還原。"
                        CloudArchiveStore.WorkbookState.CHANGED -> "Excel 版本與上次驗證不同，已保留原檔。請先改名再備份。ZIP 仍可還原。"
                        CloudArchiveStore.WorkbookState.VERIFIED -> null
                    }
                    status.edit().putString("workbook_warning", warning).apply()
                }
                val edit = status.edit().remove("last_error")
                if (slot != null) edit.putLong("last_auto_slot", slot.toEpochMilli())
                    .putLong("last_check", clock.millis()).putString("check_result", if (reuse) " · 沿用已驗證 ZIP" else " · 已更新 ZIP")
                check(edit.commit())
                path
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                status.edit().putString(if (excelStep) "excel_error" else "last_error", trace.describe(e)).apply()
                if (excelStep) throw CloudException("ZIP 已驗證，Excel 待重試：" + friendlyFailure(e),
                    retryable = (e as? CloudException)?.retryable ?: (e is IOException),
                    reconnect = (e as? CloudException)?.reconnect == true)
                throw e
            }
        }
    }

    private suspend fun checkedSnapshot(): LedgerSnapshot {
        val snapshot = LedgerRepository.get(context).snapshot()
        if (!snapshot.hasLedger()) throw NoLedgerToBackupException()
        require(Ledger.validate(snapshot).isEmpty()) { "帳本驗證失敗，已停止備份" }
        return snapshot
    }

    suspend fun listBackupDetails(): List<BackupFileInfo> = withContext(Dispatchers.IO) {
        withCloud(CloudTask.LIST) { trace -> archive(trace).versions() }
    }

    suspend fun download(path: String, expected: BackupFileInfo? = null): LedgerSnapshot = withContext(Dispatchers.IO) {
        withCloud(CloudTask.RESTORE) { trace ->
            val bytes = archive(trace).restore(path, expected)
            try { LedgerZip.decode(bytes).also { require(it.hasLedger() && Ledger.validate(it).isEmpty()) } }
            finally { bytes.fill(0) }
        }
    }

    private fun cancelLegacy() {
        WorkManager.getInstance(context).cancelUniqueWork("mypocketfinance-daily-backup")
        WorkManager.getInstance(context).cancelUniqueWork("mypocketfinance-catch-up-backup")
    }
    fun schedule() {
        cancelLegacy()
        if (!dailyEnabled()) { WorkManager.getInstance(context).cancelAllWorkByTag(CLOCK_TAG); return }
        ensureClockState()
        enqueueSlot(DailyBackupSchedule.nextSlot(clock.instant(), zone(), timeMinutes()))
        enqueueCatchUp()
    }
    fun enqueueCatchUp() {
        dueSlot()?.let(::enqueueSlot)
    }
    private fun enqueueSlot(slot: Instant) {
        val generation = status.getString("clock_generation", null) ?: return
        val work = OneTimeWorkRequestBuilder<BackupWorker>()
            .setInputData(workDataOf(GENERATION to generation))
            .setInitialDelay(Duration.between(clock.instant(), slot).toMillis().coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
            .addTag(CLOCK_TAG).build()
        // A unique name per calendar slot lets a running worker schedule tomorrow without cancelling itself.
        WorkManager.getInstance(context).enqueueUniqueWork("$CLOCK_TAG-$generation-${slot.toEpochMilli()}", ExistingWorkPolicy.KEEP, work)
    }

    companion object {
        internal const val CLOCK_TAG = "mypocketfinance-clock-backup-v2"
        internal const val GENERATION = "clock_generation"
        internal const val EXCEL_SOURCE = "excel_source"
        private val operationLock = Mutex()
        private val clockMigrationLock = Any()
        fun friendlyFailure(error: Exception): String = when (error) {
            is CloudException -> error.message ?: "pCloud 備份失敗"
            is InvalidBackupException -> error.message ?: "備份無法解密"
            is NoLedgerToBackupException -> "尚無帳本可備份，請先匯入、還原或建立帳戶"
            is IOException -> "網路連線失敗，恢復連線後會重試"
            else -> "備份未完成，請檢查備份設定後重試"
        }
    }
}

class BackupWorker(appContext: Context, parameters: WorkerParameters) : CoroutineWorker(appContext, parameters) {
    override suspend fun doWork(): Result {
        val manager = BackupManager(applicationContext)
        if (!manager.dailyEnabled() || inputData.getString(BackupManager.EXCEL_SOURCE) != null) return Result.success()
        return try {
            manager.backupIfDue(inputData.getString(BackupManager.GENERATION))
            Result.success()
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            when {
                failure is NoLedgerToBackupException -> Result.success()
                failure is CloudException && !failure.retryable -> Result.failure()
                failure is IOException -> Result.retry()
                else -> Result.failure()
            }
        } finally { manager.schedule() }
    }
}
internal class NoLedgerToBackupException : IllegalStateException("尚無帳本可備份，請先匯入、還原或建立帳戶")
