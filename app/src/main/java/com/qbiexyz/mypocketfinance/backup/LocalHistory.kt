package com.qbiexyz.mypocketfinance.backup

import android.content.Context
import androidx.work.*
import com.qbiexyz.mypocketfinance.core.*
import com.qbiexyz.mypocketfinance.data.LedgerRepository
import com.qbiexyz.mypocketfinance.data.SafetyStore
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.TimeUnit

data class LocalVersion(val name: String, val createdAt: Long, val bytes: Long) {
    val label: String get() = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(createdAt))
}

data class LocalStatus(val files: List<LocalVersion> = emptyList(), val error: String? = null)

/** Independent of cloud credentials, its mutex and its network-constrained jobs. */
internal class LocalHistory(private val context: Context) {
    private val root = File(context.noBackupFilesDir, "ledger-history-v1")
    private val prefs = context.getSharedPreferences("local_history_v1", Context.MODE_PRIVATE)
    private val pattern = Regex("""([0-9]{13})-[a-f0-9-]{36}\.enc""")

    fun changes() = prefs.backupChanges()

    fun status(): LocalStatus {
        val files = prefs.getString("verified", "").orEmpty().split(',').mapNotNull { name ->
            val stamp = pattern.matchEntire(name)?.groupValues?.get(1)?.toLongOrNull() ?: return@mapNotNull null
            val file = File(root, name)
            if (file.isFile) LocalVersion(name, stamp, file.length()) else null
        }
        return LocalStatus(files, prefs.getString("error", null))
    }

    suspend fun read(name: String): LedgerSnapshot = withContext(Dispatchers.IO) {
        lock.withLock {
            require(status().files.any { it.name == name }) { "本機版本已變動，請重新選取" }
            try {
                SafetyStore(File(root, name)).read().also { require(Ledger.validate(it).isEmpty()) }
            } catch (_: Exception) { error("本機備份無法通過驗證，請選其他版本。現有帳本未更動。") }
        }
    }

    suspend fun capture(now: Instant = Instant.now()): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                val data = LedgerRepository.get(context).snapshot()
                if (!data.hasLedger()) return@withLock false
                require(Ledger.validate(data).isEmpty())
                val indexed = status().files
                // A power loss can leave a complete file before the verified index was committed.
                // Recover authenticated orphans and never prune files based solely on a missing index.
                val known = indexed.mapTo(hashSetOf()) { it.name }
                val recovered = root.listFiles().orEmpty().mapNotNull { file ->
                    if (file.name in known || !file.isFile) return@mapNotNull null
                    val stamp = pattern.matchEntire(file.name)?.groupValues?.get(1)?.toLongOrNull() ?: return@mapNotNull null
                    if (runCatching { Ledger.validate(SafetyStore(file).read()).isEmpty() }.getOrDefault(false))
                        LocalVersion(file.name, stamp, file.length()) else null
                }
                val files = if (recovered.isEmpty()) indexed else (indexed + recovered).sortedByDescending { it.createdAt }
                var previous: LedgerSnapshot? = null
                val versions = files.dropWhile { item ->
                    previous = runCatching { SafetyStore(File(root, item.name)).read() }.getOrNull()
                    previous == null
                }
                val last = versions.firstOrNull()
                if (recovered.isEmpty() && files.size == versions.size && previous?.copy(exportedAt = data.exportedAt) == data) {
                    if (prefs.contains("error")) prefs.edit().remove("error").apply()
                    return@withLock false
                }
                check(root.isDirectory || root.mkdirs())
                val name = "${now.toEpochMilli()}-${UUID.randomUUID()}.enc"
                val file = File(root, name)
                val store = SafetyStore(file)
                store.save(data)
                check(store.read() == data)
                // Keep the immediately previous version plus the newest version of seven distinct days.
                val keep = linkedSetOf(name)
                last?.let { keep.add(it.name) }
                val days = mutableSetOf(now.atZone(zone).toLocalDate())
                for (version in versions) {
                    val day = Instant.ofEpochMilli(version.createdAt).atZone(zone).toLocalDate()
                    if (days.size < 7 && days.add(day)) keep.add(version.name)
                }
                check(prefs.edit().putString("verified", keep.joinToString(",")).remove("error").commit())
                files.filter { it.name !in keep }.forEach { File(root, it.name).delete() }
                true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                prefs.edit().putString("error", "本機備份未完成，請檢查手機空間並重試").commit()
                throw failure
            }
        }
    }

    companion object {
        private val zone get() = ZoneId.of("Asia/Taipei")
        private val lock = Mutex()
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("mpf-local-periodic",
                ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<LocalHistoryWorker>(12, TimeUnit.HOURS).build())
        }
        fun onChange(context: Context) {
            // Coalesce a burst of entries without making a live network connection a prerequisite.
            val work = OneTimeWorkRequestBuilder<LocalHistoryWorker>().setInitialDelay(12, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork("mpf-local-change", ExistingWorkPolicy.REPLACE, work)
        }
    }
}

class LocalHistoryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        LocalHistory(applicationContext).capture()
        Result.success()
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { if (runAttemptCount < 3) Result.retry() else Result.failure() }
}
