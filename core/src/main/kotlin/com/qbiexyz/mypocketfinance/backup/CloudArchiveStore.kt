package com.qbiexyz.mypocketfinance.backup

import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Only serialized receipts, never credentials or financial payloads. Scope to account, app and folder. */
interface ReceiptStore {
    fun get(key: String): String?
    fun put(key: String, value: String?)
}

/** Publication is serialized by BackupManager across foreground and background clients. */
class CloudArchiveStore(private val drive: CloudDrive, private val receipts: ReceiptStore) {
    @Serializable
    private data class Pending(val stage: String, val destination: String, val sha: String, val identity: String)

    companion object {
        const val WORKBOOK = "財務分析.xlsx"
        val zone: ZoneId = ZoneId.of("Asia/Taipei")
        fun name(day: LocalDate) = "MyPocketFinance-$day.zip"
        fun date(name: String): LocalDate? {
            if (name.length != 30 || !name.startsWith("MyPocketFinance-") || !name.endsWith(".zip")) return null
            val day = runCatching { LocalDate.parse(name.substringAfter('-').removeSuffix(".zip")) }.getOrNull()
            return day?.takeIf { name(it) == name }
        }
        fun digest(data: ByteArray): String = java.util.Base64.getEncoder()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(data))
        private fun CloudFile.version() = "$id:$size:$modified:$revision"
        private fun limit(name: String) = if (name == WORKBOOK) 32 * 1024 * 1024 else LedgerZip.MAX_BYTES
        private val stageName = Regex("""mpf-upload-[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\.tmp""")
    }

    fun versions(): List<BackupFileInfo> = drive.list().mapNotNull { file ->
        date(file.name)?.let {
            BackupFileInfo(file.name, file.size, Instant.ofEpochSecond(file.modified), file.version())
        }
    }.sortedByDescending { it.name }

    fun restore(name: String, expected: BackupFileInfo? = null): ByteArray {
        require(date(name) != null) { "請選擇有效的 ZIP 版本" }
        val file = find(name) ?: throw CloudException("備份已變動，請重新讀取版本")
        fun checkVersion(current: CloudFile?) {
            if (expected != null && (expected.name != name || current == null || expected.version != current.version()))
                throw CloudException("這份 ZIP 已變動，請重新讀取版本再預覽")
        }
        checkVersion(file)
        val data = drive.download(file, LedgerZip.MAX_BYTES)
        try {
            if (expected != null) checkVersion(find(name))
            return data
        } catch (failure: Exception) {
            data.fill(0)
            throw failure
        }
    }

    private fun find(name: String, files: List<CloudFile> = drive.list()): CloudFile? {
        val matches = files.filter { it.name.equals(name, ignoreCase = true) }
        if (matches.size > 1 || matches.firstOrNull()?.name?.let { it != name } == true) conflict(name)
        return matches.firstOrNull()
    }

    private fun conflict(name: String): Nothing {
        val label = if (name == WORKBOOK || date(name) != null) "「$name」" else "同名暫存檔"
        throw CloudException("無法確認 $label 的來源或版本，已保留原檔。請先將原檔改名，或改用空資料夾")
    }

    private fun owns(file: CloudFile) = file.revision.isNotBlank() &&
        receipts.get("file:" + file.name) == file.version()

    fun intact(name: String) = find(name)?.let(::owns) == true

    enum class WorkbookState { VERIFIED, MISSING, CHANGED }
    data class Inventory(val archiveIntact: Boolean, val workbook: WorkbookState)

    /** One directory listing covers both receipts. An Excel issue never invalidates a good ZIP. */
    fun inventory(archive: String): Inventory {
        val files = drive.list()
        return Inventory(find(archive, files)?.let(::owns) == true, workbookState(files))
    }

    private fun workbookState(files: List<CloudFile>): WorkbookState {
        val workbooks = files.filter { it.name.equals(WORKBOOK, ignoreCase = true) }
        return when {
            workbooks.isEmpty() -> WorkbookState.MISSING
            workbooks.singleOrNull()?.let { it.name == WORKBOOK && owns(it) } == true -> WorkbookState.VERIFIED
            else -> WorkbookState.CHANGED
        }
    }

    private fun verify(file: CloudFile, pending: Pending, onMismatch: () -> Unit = {}) {
        val bytes = drive.download(file, limit(pending.destination))
        try {
            if (digest(bytes) != pending.sha) {
                onMismatch()
                throw CloudException("讀回檔案與原檔不同，未確認備份成功", retryable = true)
            }
        } finally { bytes.fill(0) }
    }

    /**
     * Keep a durable intent before the first write. A timeout may mean the write succeeded.
     * On the next attempt, verify the exact bytes under both names before sending another copy.
     */
    fun publish(destination: String, identity: String, payload: () -> ByteArray) {
        require(destination == WORKBOOK || date(destination) != null)
        val key = if (destination == WORKBOOK) "pending:excel" else "pending:zip"
        // Keep the intent on transport failures. If a recovery read proves the saved intent
        // no longer matches, leave the unknown file untouched and allow the next fresh attempt.
        fun abandon() = receipts.put(key, null)
        fun complete(file: CloudFile, pending: Pending, recovering: Boolean = false) {
            verify(file, pending) { if (recovering) abandon() }
            receipts.put("file:" + file.name, file.version())
            receipts.put(key, null)
        }
        fun promote(stage: CloudFile, pending: Pending, old: CloudFile?, recovering: Boolean = false) {
            verify(stage, pending) { if (recovering) abandon() }
            if (old != null && !owns(old)) conflict(pending.destination)
            val file = drive.rename(stage, pending.destination, old)
            complete(file, pending)
        }
        receipts.get(key)?.let { saved ->
            val pending = try { Json.decodeFromString<Pending>(saved) } catch (_: SerializationException) { null }
            if (pending == null || !stageName.matches(pending.stage) ||
                (destination == WORKBOOK && pending.destination != WORKBOOK) ||
                (destination != WORKBOOK && date(pending.destination) == null)) {
                abandon()
                throw CloudException("待確認的備份紀錄不完整，請重新備份", retryable = true)
            }
            val same = pending.destination == destination && pending.identity == identity
            val stage = find(pending.stage)
            val final = find(pending.destination)
            when {
                stage != null && same -> { promote(stage, pending, final, recovering = true); return }
                stage != null -> { verify(stage, pending, ::abandon); drive.delete(stage) }
                final != null && !owns(final) -> {
                    complete(final, pending, recovering = true)
                    if (same) return
                }
            }
            receipts.put(key, null)
        }
        val current = find(destination)
        if (current != null && !owns(current)) conflict(destination)
        val data = payload()
        try {
            require(data.size in 1..limit(destination)) { "備份超過檔案大小限制" }
            val pending = Pending("mpf-upload-${UUID.randomUUID()}.tmp", destination, digest(data), identity)
            receipts.put(key, Json.encodeToString(pending))
            val stage = drive.upload(pending.stage, data)
            promote(stage, pending, current)
        } finally { data.fill(0) }
    }

    /** Keep today's file and the most recent earlier successful day. Unknown files are never pruned. */
    fun prune(current: String): WorkbookState {
        val today = requireNotNull(date(current))
        val files = drive.list()
        val latest = files.singleOrNull { it.name == current }
        check(latest != null && owns(latest)) { "尚未確認新的備份版本" }
        val previous = files.filter { file -> date(file.name)?.let { it < today } == true && owns(file) }
            .sortedByDescending { it.name }
        for (file in previous.drop(1)) {
            drive.delete(file)
            receipts.put("file:" + file.name, null)
        }
        return workbookState(files)
    }

    fun probe() {
        val bytes = UUID.randomUUID().toString().toByteArray()
        val temp = "mpf-probe-${UUID.randomUUID()}"
        val target = Pending(temp, "$temp.bin", digest(bytes), "")
        val confirmed = try {
            val stage = drive.upload(temp, bytes)
            verify(stage, target)
            drive.rename(stage, target.destination).also { verify(it, target) }
        } catch (failure: CloudException) {
            // A lost reply may have left either name on the server. Only delete the exact
            // nonce after verifying the random payload, and keep the original test failure.
            if (!failure.reconnect && failure.httpCode != 429) {
                try {
                    drive.list().filter { it.name == temp || it.name == target.destination }.forEach {
                        verify(it, target)
                        drive.delete(it)
                    }
                } catch (cleanup: CloudException) { failure.addSuppressed(cleanup) }
            }
            throw failure
        }
        drive.delete(confirmed)
    }
}
